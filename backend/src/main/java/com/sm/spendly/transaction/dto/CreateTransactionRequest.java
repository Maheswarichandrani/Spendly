package com.sm.spendly.transaction.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.media.Schema;

import com.sm.spendly.transaction.entity.TransactionKind;

/**
 * Body of POST /api/v1/transactions. Which of destinationAccountId and categoryId are
 * required depends on the kind; TransactionService checks that (422), annotations can't.
 */
public record CreateTransactionRequest(
		@NotNull(message = "Kind is required.")
		@Schema(description = "Can't be changed later.")
		TransactionKind kind,

		@NotNull(message = "Amount is required.")
		@DecimalMin(value = "0", inclusive = false, message = "Amount must be more than 0.")
		@Digits(integer = 15, fraction = 4, message = "Amount must have at most 15 digits and 4 decimals.")
		@Schema(description = "Always positive; the kind decides the direction.", example = "250.00")
		BigDecimal amount,

		@NotNull(message = "Account is required.")
		@Schema(description = "Where the money comes from (expense, transfer) or goes to (income).")
		UUID accountId,

		@Schema(description = "TRANSFER only: where the money goes.", nullable = true)
		UUID destinationAccountId,

		@Schema(description = "INCOME and EXPENSE only, and of the same kind.", nullable = true)
		UUID categoryId,

		@Schema(description = "When it happened (ISO-8601). Default: now. From 2000 up to 1 day ahead.",
				example = "2026-12-15T07:30:00Z", nullable = true)
		Instant occurredAt,

		@Size(max = 500, message = "Note must be at most 500 characters.")
		@Schema(example = "Lunch with team", nullable = true)
		String note) {

	public CreateTransactionRequest {
		if (note != null) {
			note = note.strip();
			if (note.isEmpty()) {
				note = null;
			}
		}
	}

}
