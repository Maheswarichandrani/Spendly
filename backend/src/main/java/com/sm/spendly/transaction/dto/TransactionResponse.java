package com.sm.spendly.transaction.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;

import com.sm.spendly.transaction.entity.TransactionKind;

/**
 * One transaction as the app sees it. Accounts and category are ids: the app already has
 * those lists (GET /accounts, GET /categories) to show names, icons and colors.
 */
public record TransactionResponse(
		UUID id,
		TransactionKind kind,
		@Schema(example = "250.00") BigDecimal amount,
		UUID accountId,
		@Schema(nullable = true) UUID destinationAccountId,
		@Schema(nullable = true) UUID categoryId,
		@Schema(example = "2026-12-15T07:30:00Z") Instant occurredAt,
		@Schema(nullable = true, example = "Lunch with team") String note,
		Instant createdAt,
		Instant updatedAt) {
}
