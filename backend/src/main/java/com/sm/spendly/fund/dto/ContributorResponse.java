package com.sm.spendly.fund.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;

public record ContributorResponse(
		UUID id,
		UUID fundId,
		@Schema(example = "+919876543210") String phone,
		@Schema(nullable = true) String name,
		@Schema(description = "Sum of this person's live contributions.") BigDecimal total,
		long contributionCount,
		@Schema(nullable = true) Instant lastContributionAt,
		Instant createdAt,
		Instant updatedAt) {
}
