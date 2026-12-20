package com.sm.spendly.fund.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.media.Schema;

/** Body of POST /api/v1/funds/{fundId}/spends. Amount checked by the service (AMOUNT_INVALID). */
public record CreateSpendRequest(
		@NotNull(message = "id is required.")
		UUID id,

		@Schema(description = "More than 0, at most 4 decimals.", example = "800.00")
		BigDecimal amount,

		@NotNull(message = "Reason is required.")
		@Size(min = 1, max = 60, message = "Reason must be 1 to 60 characters.")
		@Schema(example = "Lamps")
		String reason,

		@NotNull(message = "occurredAt is required.")
		Instant occurredAt,

		@Size(max = 500, message = "Note must be at most 500 characters.")
		@Schema(nullable = true)
		String note) {

	public CreateSpendRequest {
		reason = reason == null ? null : reason.strip();
		note = FundText.blankToNull(note);
	}

}
