package com.sm.spendly.fund.dto;

import java.math.BigDecimal;
import java.time.Instant;

import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.media.Schema;

/** PATCH body. Missing or null = unchanged; note "" clears it. */
@Schema(description = "Send only the fields you want to change.")
public record UpdateSpendRequest(
		@Schema(nullable = true) BigDecimal amount,

		@Size(min = 1, max = 60, message = "Reason must be 1 to 60 characters.")
		@Schema(nullable = true)
		String reason,

		@Schema(nullable = true) Instant occurredAt,

		@Size(max = 500, message = "Note must be at most 500 characters.")
		@Schema(description = "\"\" removes the note.", nullable = true)
		String note) {

	public UpdateSpendRequest {
		reason = FundText.stripKeepEmpty(reason);
		note = FundText.stripKeepEmpty(note);
	}

}
