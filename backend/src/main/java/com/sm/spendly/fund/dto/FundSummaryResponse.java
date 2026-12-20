package com.sm.spendly.fund.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;

/** Ready-to-show numbers for a fund's overview screen. */
public record FundSummaryResponse(
		UUID fundId,
		BigDecimal collected,
		BigDecimal spent,
		BigDecimal balance,
		@Schema(nullable = true) BigDecimal target,
		@Schema(description = "collected / target, 0 to 1 and beyond. null without a target.", nullable = true,
				example = "0.25")
		BigDecimal targetProgress,
		long contributorCount,
		long contributionCount,
		@Schema(nullable = true) BigDecimal largestContribution,
		@Schema(description = "At most 5, biggest total first.") List<TopContributor> topContributors,
		@Schema(description = "Biggest total first. Reasons differing only in case are one.")
		List<ReasonTotal> spendByReason) {

	public record TopContributor(UUID contributorId, @Schema(nullable = true) String name, String phone,
			BigDecimal total) {
	}

	public record ReasonTotal(String reason, BigDecimal total,
			@Schema(description = "total / spent, 0 to 1.", example = "0.40") BigDecimal share) {
	}

}
