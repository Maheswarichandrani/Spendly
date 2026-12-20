package com.sm.spendly.fund.dto;

import java.math.BigDecimal;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Body of PATCH /api/v1/funds/{id}. Missing or null = unchanged. JSON null can't mean
 * "remove the target" (it already means "unchanged"), so removing it is an explicit flag.
 */
@Schema(description = "Send only the fields you want to change.")
public record UpdateFundRequest(
		@Size(min = 1, max = 60, message = "Name must be 1 to 60 characters.")
		@Schema(nullable = true)
		String name,

		@DecimalMin(value = "0", inclusive = false, message = "Target must be more than 0.")
		@Digits(integer = 15, fraction = 4, message = "Target must have at most 15 digits and 4 decimals.")
		@Schema(nullable = true)
		BigDecimal target,

		@Schema(description = "true removes the target. Don't send it together with target.", nullable = true)
		Boolean clearTarget,

		@Size(max = 500, message = "Note must be at most 500 characters.")
		@Schema(description = "\"\" removes the note.", nullable = true)
		String note) {

	public UpdateFundRequest {
		name = FundText.stripKeepEmpty(name);
		note = FundText.stripKeepEmpty(note);
	}

}
