package com.sm.spendly.fund.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;

import com.sm.spendly.fund.entity.FundStatus;

/** One fund with its live totals, all computed by the server. */
public record FundResponse(
		UUID id,
		@Schema(example = "Diwali collection") String name,
		@Schema(nullable = true, example = "10000.00") BigDecimal target,
		@Schema(nullable = true) String note,
		FundStatus status,
		@Schema(description = "Sum of live contributions.", example = "2500.00") BigDecimal collected,
		@Schema(description = "Sum of live spends.", example = "800.00") BigDecimal spent,
		@Schema(description = "collected - spent. Can be negative.", example = "1700.00") BigDecimal balance,
		long contributorCount,
		@Schema(description = "Latest occurredAt of a live contribution or spend.", nullable = true)
		Instant lastActivityAt,
		Instant createdAt,
		Instant updatedAt) {
}
