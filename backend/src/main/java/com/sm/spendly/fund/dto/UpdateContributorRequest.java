package com.sm.spendly.fund.dto;

import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.media.Schema;

/** Body of PATCH /api/v1/funds/{fundId}/contributors/{id}. The phone can't change. */
public record UpdateContributorRequest(
		@Size(max = 60, message = "Name must be at most 60 characters.")
		@Schema(description = "\"\" removes the name. null = unchanged.", nullable = true)
		String name) {

	public UpdateContributorRequest {
		name = FundText.stripKeepEmpty(name);
	}

}
