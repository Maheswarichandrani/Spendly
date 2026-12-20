package com.sm.spendly.fund.entity;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.sm.spendly.common.persistence.ClientIdEntity;

import lombok.Getter;

/** Money paid out of a fund, with a short reason ("Lamps", "Sound system"). Soft-deleted. */
@Entity
@Table(name = "fund_spends")
@Getter
public class FundSpend extends ClientIdEntity {

	@Column(name = "user_id", nullable = false, updatable = false)
	private UUID userId;

	@Column(name = "fund_id", nullable = false, updatable = false)
	private UUID fundId;

	@Column(name = "amount", nullable = false, precision = 19, scale = 4)
	private BigDecimal amount;

	@Column(name = "reason", nullable = false)
	private String reason;

	@Column(name = "occurred_at", nullable = false)
	private Instant occurredAt;

	@Column(name = "note")
	private String note;

	@Column(name = "deleted_at")
	private Instant deletedAt;

	protected FundSpend() {
	}

	public FundSpend(UUID id, UUID userId, UUID fundId, BigDecimal amount, String reason, Instant occurredAt,
			String note) {
		super(id);
		this.userId = userId;
		this.fundId = fundId;
		this.amount = amount;
		this.reason = reason;
		this.occurredAt = occurredAt;
		this.note = note;
	}

	public void changeAmount(BigDecimal amount) {
		this.amount = amount;
	}

	public void changeReason(String reason) {
		this.reason = reason;
	}

	public void changeOccurredAt(Instant occurredAt) {
		this.occurredAt = occurredAt;
	}

	public void changeNote(String note) {
		this.note = note;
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
