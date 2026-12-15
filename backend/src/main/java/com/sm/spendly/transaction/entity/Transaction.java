package com.sm.spendly.transaction.entity;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import com.sm.spendly.common.persistence.BaseEntity;

import lombok.Getter;

/**
 * One row of {@code transactions}: one money movement.
 *
 * <p>Accounts and the category are plain UUID columns, not {@code @ManyToOne}. Nothing is
 * lazy-loaded, so there's no N+1 query and the entity is safe to read after its
 * persistence context was cleared (AccountRepository.adjustBalance clears it).
 *
 * <p>Changing amount, accounts, or deleting/restoring changes balances. Those methods only
 * change this row; TransactionService applies the matching balance deltas in the same
 * database transaction.
 */
@Entity
@Table(name = "transactions")
@Getter
public class Transaction extends BaseEntity {

	@Column(name = "user_id", nullable = false, updatable = false)
	private UUID userId;

	// Fixed: turning an expense into income would rewrite every report it's in.
	@Enumerated(EnumType.STRING)
	@Column(name = "kind", nullable = false, updatable = false)
	private TransactionKind kind;

	@Column(name = "amount", nullable = false, precision = 19, scale = 4)
	private BigDecimal amount;

	@Column(name = "account_id", nullable = false)
	private UUID accountId;

	@Column(name = "destination_account_id")
	private UUID destinationAccountId;

	@Column(name = "category_id")
	private UUID categoryId;

	@Column(name = "occurred_at", nullable = false)
	private Instant occurredAt;

	@Column(name = "note")
	private String note;

	@Column(name = "idempotency_key", nullable = false, updatable = false)
	private String idempotencyKey;

	@Column(name = "request_hash", nullable = false, updatable = false)
	private String requestHash;

	@Column(name = "deleted_at")
	private Instant deletedAt;

	protected Transaction() {
	}

	public Transaction(UUID userId, TransactionKind kind, BigDecimal amount, UUID accountId,
			UUID destinationAccountId, UUID categoryId, Instant occurredAt, String note, String idempotencyKey,
			String requestHash) {
		this.userId = userId;
		this.kind = kind;
		this.amount = amount;
		this.accountId = accountId;
		this.destinationAccountId = destinationAccountId;
		this.categoryId = categoryId;
		this.occurredAt = occurredAt;
		this.note = note;
		this.idempotencyKey = idempotencyKey;
		this.requestHash = requestHash;
	}

	public void changeAmount(BigDecimal amount) {
		this.amount = amount;
	}

	public void moveToAccount(UUID accountId) {
		this.accountId = accountId;
	}

	public void moveToDestination(UUID destinationAccountId) {
		this.destinationAccountId = destinationAccountId;
	}

	public void changeCategory(UUID categoryId) {
		this.categoryId = categoryId;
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
