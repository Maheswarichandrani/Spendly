package com.sm.spendly.transaction.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Body of PATCH /api/v1/transactions/{id}. Missing or null = unchanged. The kind can't
 * change. {@code note: ""} clears the note.
 */
@Schema(description = "Send only the fields you want to change.")
public record UpdateTransactionRequest(
		@DecimalMin(value = "0", inclusive = false, message = "Amount must be more than 0.")
		@Digits(integer = 15, fraction = 4, message = "Amount must have at most 15 digits and 4 decimals.")
		@Schema(example = "300.00", nullable = true)
		BigDecimal amount,

		@Schema(nullable = true)
		UUID accountId,

		@Schema(description = "TRANSFER only.", nullable = true)
		UUID destinationAccountId,

		@Schema(description = "INCOME and EXPENSE only.", nullable = true)
		UUID categoryId,

		@Schema(example = "2026-12-15T07:30:00Z", nullable = true)
		Instant occurredAt,

		@Size(max = 500, message = "Note must be at most 500 characters.")
		@Schema(description = "\"\" removes the note.", nullable = true)
		String note) {

	public UpdateTransactionRequest {
		// Keep "" (meaning "clear it") distinct from null (meaning "leave it").
		note = note == null ? null : note.strip();
	}

}
