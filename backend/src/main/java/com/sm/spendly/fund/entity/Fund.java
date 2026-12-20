package com.sm.spendly.fund.entity;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import com.sm.spendly.common.persistence.ClientIdEntity;

import lombok.Getter;

/**
 * One row of {@code funds}. The id comes from the app (see ClientIdEntity). Totals
 * (collected, spent, balance) are never stored here: they are summed from the entries on
 * every read, so there is no cached number that could drift.
 */
@Entity
@Table(name = "funds")
@Getter
public class Fund extends ClientIdEntity {

	@Column(name = "user_id", nullable = false, updatable = false)
	private UUID userId;

	@Column(name = "name", nullable = false)
	private String name;

	@Column(name = "target", precision = 19, scale = 4)
	private BigDecimal target;

	@Column(name = "note")
	private String note;

	@Enumerated(EnumType.STRING)
	@Column(name = "status", nullable = false)
	private FundStatus status;

	@Column(name = "deleted_at")
	private Instant deletedAt;

	protected Fund() {
	}

	public Fund(UUID id, UUID userId, String name, BigDecimal target, String note) {
		super(id);
		this.userId = userId;
		this.name = name;
		this.target = target;
		this.note = note;
		this.status = FundStatus.OPEN;
	}

	public void rename(String name) {
		this.name = name;
	}

	public void changeTarget(BigDecimal target) {
		this.target = target;
	}

	public void changeNote(String note) {
		this.note = note;
	}

	public void close() {
		this.status = FundStatus.CLOSED;
	}

	public void reopen() {
		this.status = FundStatus.OPEN;
	}

	public boolean isClosed() {
		return status == FundStatus.CLOSED;
	}

	public void markDeleted(Instant now) {
		this.deletedAt = now;
	}

	public void restore() {
		this.deletedAt = null;
	}

	public boolean isDeleted() {
		return deletedAt != null;
	}

}
