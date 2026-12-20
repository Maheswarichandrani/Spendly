package com.sm.spendly.fund.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;

public record SpendResponse(
		UUID id,
		UUID fundId,
		@Schema(example = "800.00") BigDecimal amount,
		@Schema(example = "Lamps") String reason,
		Instant occurredAt,
		@Schema(nullable = true) String note,
		Instant createdAt,
		Instant updatedAt) {
}
