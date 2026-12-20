package com.sm.spendly.fund.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;

public record ContributionResponse(
		UUID id,
		UUID fundId,
		UUID contributorId,
		@Schema(example = "2500.00") BigDecimal amount,
		Instant occurredAt,
		@Schema(nullable = true) String note,
		Instant createdAt,
		Instant updatedAt) {
}
