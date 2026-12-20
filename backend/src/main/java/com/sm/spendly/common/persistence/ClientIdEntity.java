package com.sm.spendly.common.persistence;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Id;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Transient;

import org.hibernate.Hibernate;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;
import org.springframework.data.domain.Persistable;

/**
 * Like {@link BaseEntity}, but the <b>client</b> chooses the id. Used where the app creates
 * rows offline and syncs them later: it needs to know the id before the server has seen the
 * row, so later edits in its outbox can point at it, and a retried create can be recognised.
 *
 * <p>The trap this class avoids: Spring Data's {@code save()} asks "is this entity new?". By
 * default the answer is "yes if the id is null". With an assigned id the id is never null, so
 * {@code save()} thinks every entity already exists and calls {@code merge()} instead of
 * {@code persist()}. merge first SELECTs the row; if one with that id exists, it
 * <b>overwrites it</b> with our values, without any error. A client sending an id that
 * already exists (a bug, or someone guessing ids) could silently replace another row.
 *
 * <p>Implementing {@link Persistable} lets us answer "is it new?" ourselves: true for an
 * object built with {@code new}, false once JPA has stored it ({@code @PostPersist}) or
 * loaded it ({@code @PostLoad}). Now {@code save()} calls {@code persist()}: a duplicate id
 * hits the primary key and fails loudly.
 */
@MappedSuperclass
public abstract class ClientIdEntity implements Persistable<UUID> {

	@Id
	@Column(name = "id", nullable = false, updatable = false)
	private UUID id;

	@CreationTimestamp
	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	@UpdateTimestamp
	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	// @Transient: not a column. Only lives in this Java object.
	@Transient
	private boolean newEntity = true;

	/** For JPA, which builds loaded entities with this and then fires @PostLoad. */
	protected ClientIdEntity() {
	}

	protected ClientIdEntity(UUID id) {
		this.id = Objects.requireNonNull(id, "id");
	}

	@Override
	public UUID getId() {
		return id;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public Instant getUpdatedAt() {
		return updatedAt;
	}

	@Override
	public boolean isNew() {
		return newEntity;
	}

	// JPA lifecycle callbacks: Hibernate calls these right after it inserts or loads the row.
	@PostPersist
	@PostLoad
	void markStored() {
		this.newEntity = false;
	}

	/** Same rules as BaseEntity: equal when same class and same id. */
	@Override
	public boolean equals(Object other) {
		if (this == other) {
			return true;
		}
		if (!(other instanceof ClientIdEntity that)) {
			return false;
		}
		if (Hibernate.getClass(this) != Hibernate.getClass(that)) {
			return false;
		}
		return getId() != null && getId().equals(that.getId());
	}

	@Override
	public int hashCode() {
		return Hibernate.getClass(this).hashCode();
	}

}
