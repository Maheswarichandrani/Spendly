package com.sm.spendly.fund.dto;

import java.math.BigDecimal;
import java.util.UUID;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.media.Schema;

/** Body of POST /api/v1/funds. The app chooses the id (a UUID); a retry sends the same one. */
public record CreateFundRequest(
		@NotNull(message = "id is required.")
		@Schema(example = "0193f000-0000-7000-8000-000000000001")
		UUID id,

		@NotNull(message = "Name is required.")
		@Size(min = 1, max = 60, message = "Name must be 1 to 60 characters.")
		@Schema(example = "Diwali collection")
		String name,

		@DecimalMin(value = "0", inclusive = false, message = "Target must be more than 0.")
		@Digits(integer = 15, fraction = 4, message = "Target must have at most 15 digits and 4 decimals.")
		@Schema(example = "10000.00", nullable = true)
		BigDecimal target,

		@Size(max = 500, message = "Note must be at most 500 characters.")
		@Schema(nullable = true)
		String note) {

	public CreateFundRequest {
		name = name == null ? null : name.strip();
		note = FundText.blankToNull(note);
	}

}
