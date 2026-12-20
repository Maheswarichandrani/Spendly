package com.sm.spendly.fund.entity;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.sm.spendly.common.persistence.ClientIdEntity;

import lombok.Getter;

/** Money a contributor gave to a fund. Soft-deleted so it can be restored. */
@Entity
@Table(name = "fund_contributions")
@Getter
public class FundContribution extends ClientIdEntity {

	@Column(name = "user_id", nullable = false, updatable = false)
	private UUID userId;

	@Column(name = "fund_id", nullable = false, updatable = false)
	private UUID fundId;

	@Column(name = "contributor_id", nullable = false, updatable = false)
	private UUID contributorId;

	@Column(name = "amount", nullable = false, precision = 19, scale = 4)
	private BigDecimal amount;

	@Column(name = "occurred_at", nullable = false)
	private Instant occurredAt;

	@Column(name = "note")
	private String note;

	@Column(name = "deleted_at")
	private Instant deletedAt;

	protected FundContribution() {
	}

	public FundContribution(UUID id, UUID userId, UUID fundId, UUID contributorId, BigDecimal amount,
			Instant occurredAt, String note) {
		super(id);
		this.userId = userId;
		this.fundId = fundId;
		this.contributorId = contributorId;
		this.amount = amount;
		this.occurredAt = occurredAt;
		this.note = note;
	}

	public void changeAmount(BigDecimal amount) {
		this.amount = amount;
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
