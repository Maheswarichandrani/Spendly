package com.sm.spendly.fund.dto;

import java.util.UUID;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Body of POST /api/v1/funds/{fundId}/contributors. The phone's format is checked by the
 * service (400 INVALID_PHONE), after spaces and dashes are removed.
 */
public record CreateContributorRequest(
		@NotNull(message = "id is required.")
		UUID id,

		@NotNull(message = "Phone is required.")
		@Size(max = 30, message = "Phone must be at most 30 characters.")
		@Schema(example = "+91 98765-43210")
		String phone,

		@Size(max = 60, message = "Name must be at most 60 characters.")
		@Schema(nullable = true, example = "Ravi")
		String name) {

	public CreateContributorRequest {
		name = FundText.blankToNull(name);
	}

}
