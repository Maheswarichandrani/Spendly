package com.sm.spendly.fund.dto;

import java.math.BigDecimal;
import java.time.Instant;

import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.media.Schema;

/** PATCH body. Missing or null = unchanged; note "" clears it. The contributor can't change. */
@Schema(description = "Send only the fields you want to change.")
public record UpdateContributionRequest(
		@Schema(nullable = true) BigDecimal amount,
		@Schema(nullable = true) Instant occurredAt,
		@Size(max = 500, message = "Note must be at most 500 characters.")
		@Schema(description = "\"\" removes the note.", nullable = true)
		String note) {

	public UpdateContributionRequest {
		note = FundText.stripKeepEmpty(note);
	}

}
