#!/usr/bin/env bash
# Deploys a new backend image on the EC2 server, and rolls back by itself if it doesn't become healthy.
# Runs in /opt/spendly, next to docker-compose.yml, Caddyfile and .env.
#
#   bash deploy.sh <tag>        load spendly-backend.tar.gz (image spendly-backend:<tag>) and switch to it
#   bash deploy.sh --rollback   switch back to spendly-backend:previous
#
# GitHub Actions calls the first form with the commit SHA as <tag> (.github/workflows/deploy.yml).
# "Healthy" is Docker's own health status, driven by the HEALTHCHECK in backend/Dockerfile.
set -euo pipefail

cd "$(dirname "$0")"

IMAGE=spendly-backend
HEALTH_TIMEOUT=300   # seconds; a 1 GB server plus a sleeping Neon can need ~2 minutes
KEEP_SHA_TAGS=2      # commit-tagged images kept on disk (the current one and the one before)

log() { echo "[deploy] $*"; }

# Prints healthy | unhealthy | starting | none (no container / no healthcheck yet).
app_health() {
  local id
  id=$(docker compose ps -q app)
  if [ -z "$id" ]; then echo none; return; fi
  docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}' "$id"
}

# Waits until the app container is healthy. Returns 1 on unhealthy or timeout.
wait_healthy() {
  local waited=0 status=none
  while [ "$waited" -lt "$HEALTH_TIMEOUT" ]; do
    status=$(app_health)
    case "$status" in
      healthy)   log "healthy after ${waited} s"; return 0 ;;
      unhealthy) log "app reported unhealthy after ${waited} s"; return 1 ;;
    esac
    sleep 5
    waited=$((waited + 5))
  done
  log "not healthy after ${HEALTH_TIMEOUT} s (last status: ${status})"
  return 1
}

# Points :latest at :previous and restarts. Returns 1 if even that is not healthy.
rollback() {
  if ! docker image inspect "$IMAGE:previous" >/dev/null 2>&1; then
    log "no previous image to roll back to (first deploy?). Fix the problem and deploy again."
    return 1
  fi
  log "rolling back to previous"
  docker tag "$IMAGE:previous" "$IMAGE:latest"
  docker compose up -d --remove-orphans
  if wait_healthy; then
    log "rollback healthy: the previous version is serving again"
    return 0
  fi
  log "rollback is ALSO unhealthy: the problem is probably .env or Neon, not the code"
  return 1
}

# Deletes commit-tagged images except the newest $KEEP_SHA_TAGS, then dangling layers.
cleanup_images() {
  docker images "$IMAGE" --format '{{.CreatedAt}}|{{.Tag}}' \
    | sort -r \
    | cut -d'|' -f2 \
    | grep -Ev '^(latest|previous|<none>)$' \
    | tail -n +$((KEEP_SHA_TAGS + 1)) \
    | while read -r tag; do docker rmi "$IMAGE:$tag" >/dev/null || true; done
  docker image prune -f >/dev/null
}

if [ ! -f .env ]; then
  log "/opt/spendly/.env is missing (docs/DEPLOYMENT.md step 6)"
  exit 1
fi

if [ "${1:-}" = "--rollback" ]; then
  rollback
  exit $?
fi

TAG="${1:?usage: deploy.sh <tag> | --rollback}"

if [ ! -f "$IMAGE.tar.gz" ]; then
  log "$IMAGE.tar.gz not found next to deploy.sh"
  exit 1
fi

# Remember what is running now, so there is something to go back to.
if docker image inspect "$IMAGE:latest" >/dev/null 2>&1; then
  docker tag "$IMAGE:latest" "$IMAGE:previous"
fi

log "loading image $IMAGE:$TAG"
gunzip -c "$IMAGE.tar.gz" | docker load
rm "$IMAGE.tar.gz"

docker tag "$IMAGE:$TAG" "$IMAGE:latest"
log "starting $IMAGE:$TAG"
docker compose up -d --remove-orphans

if wait_healthy; then
  echo "$TAG" > .deployed-sha
  cleanup_images
  log "deployed $TAG"
  exit 0
fi

log "last app logs:"
docker compose logs --tail=100 app || true
rollback || true
# Always red when the new version failed, even if the rollback worked, so GitHub emails you.
exit 1
