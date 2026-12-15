# Spendly backend image. Two stages: build with a JDK, run with a smaller JRE.
#   docker build -t spendly-backend:latest backend/
# Tests are not run here: CI runs ./mvnw verify before building the image.

# ---------------------------------------------------------------- build
FROM eclipse-temurin:17-jdk AS build
WORKDIR /workspace

# Copy the Maven wrapper and pom first: this layer (and the downloaded dependencies)
# is reused as long as pom.xml doesn't change, so code-only changes build fast.
COPY mvnw pom.xml ./
COPY .mvn .mvn
RUN chmod +x mvnw && ./mvnw -B -q dependency:go-offline

COPY src src
RUN ./mvnw -B -q -DskipTests package \
 && cp target/spendly-*.jar app.jar \
 # Split the fat jar into layers (dependencies change rarely, application code often).
 && java -Djarmode=tools -jar app.jar extract --layers --launcher --destination extracted

# ---------------------------------------------------------------- run
FROM eclipse-temurin:17-jre
WORKDIR /app

# Never run as root inside the container.
RUN groupadd --system spendly && useradd --system --gid spendly --no-create-home spendly

# Least-changing layer first, so a code change only replaces the last, small layer.
COPY --from=build /workspace/extracted/dependencies/ ./
COPY --from=build /workspace/extracted/spring-boot-loader/ ./
COPY --from=build /workspace/extracted/snapshot-dependencies/ ./
COPY --from=build /workspace/extracted/application/ ./

USER spendly
EXPOSE 8080

# Sized for a 1 GB server: heap up to 60% of the container's memory limit, the simple
# Serial GC (least overhead on 1-2 CPUs), and a faster start. Override in .env if needed.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=60 -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Xss512k" \
    SPRING_PROFILES_ACTIVE=prod

# Docker marks the container unhealthy if the app stops answering. The JRE image has no
# curl, so a tiny bash /dev/tcp request is used instead.
HEALTHCHECK --interval=30s --timeout=5s --start-period=120s --retries=3 \
  CMD bash -c 'exec 3<>/dev/tcp/127.0.0.1/8080 && printf "GET /actuator/health HTTP/1.0\r\n\r\n" >&3 && grep -q "\"status\":\"UP\"" <&3'

ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
