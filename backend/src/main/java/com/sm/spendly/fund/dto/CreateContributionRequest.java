package com.sm.spendly.fund.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Body of POST /api/v1/funds/{fundId}/contributions. The amount has no annotation on
 * purpose: the contract wants its own code, 400 AMOUNT_INVALID, which the service raises.
 */
public record CreateContributionRequest(
		@NotNull(message = "id is required.")
		UUID id,

		@NotNull(message = "contributorId is required.")
		UUID contributorId,

		@Schema(description = "More than 0, at most 4 decimals.", example = "2500.00")
		BigDecimal amount,

		@NotNull(message = "occurredAt is required.")
		@Schema(example = "2026-12-20T07:30:00Z")
		Instant occurredAt,

		@Size(max = 500, message = "Note must be at most 500 characters.")
		@Schema(nullable = true)
		String note) {

	public CreateContributionRequest {
		note = FundText.blankToNull(note);
	}

}
