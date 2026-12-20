package com.sm.spendly.fund.controller;

import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.sm.spendly.common.security.CurrentUser;
import com.sm.spendly.common.web.ApiProblem;
import com.sm.spendly.common.web.CursorPage;
import com.sm.spendly.common.web.IdempotencyKeys;
import com.sm.spendly.fund.dto.ContributorResponse;
import com.sm.spendly.fund.dto.CreateContributorRequest;
import com.sm.spendly.fund.dto.UpdateContributorRequest;
import com.sm.spendly.fund.service.FundContributorService;

/** People who give to a fund, identified by phone. */
@RestController
@RequestMapping("/api/v1/funds/{fundId}/contributors")
@Tag(name = "Fund contributors", description = "People who give to a fund. One phone once per fund.")
public class FundContributorController {

	private final FundContributorService contributorService;

	private final CurrentUser currentUser;

	public FundContributorController(FundContributorService contributorService, CurrentUser currentUser) {
		this.contributorService = contributorService;
		this.currentUser = currentUser;
	}

	@GetMapping
	@Operation(summary = "List a fund's contributors",
			description = "In the order they were added, each with total, contributionCount and lastContributionAt.")
	@ApiResponse(responseCode = "200", description = "One page")
	@ApiResponse(responseCode = "404", description = "`FUND_NOT_FOUND`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	public CursorPage<ContributorResponse> list(@PathVariable UUID fundId,
			@RequestParam(defaultValue = "50") @Min(value = 1, message = "limit must be at least 1.")
			@Max(value = 100, message = "limit must be at most 100.") int limit,
			@RequestParam(required = false) @Size(max = 200, message = "cursor is invalid.") String cursor) {
		return contributorService.list(currentUser.id(), fundId, limit, cursor);
	}

	@PostMapping
	@Operation(summary = "Add a contributor",
			description = "Spaces, dashes and brackets in the phone are removed. Same id and body again → 200.")
	@ApiResponse(responseCode = "201", description = "Added")
	@ApiResponse(responseCode = "200", description = "Replay of an earlier identical add")
	@ApiResponse(responseCode = "400", description = "`INVALID_PHONE`, `VALIDATION_FAILED`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "404", description = "`FUND_NOT_FOUND`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "409", description = "`CONTRIBUTOR_PHONE_TAKEN`, `ID_CONFLICT`, "
			+ "`IDEMPOTENCY_REQUEST_IN_PROGRESS`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "422", description = "`FUND_CLOSED`, `CONTRIBUTOR_LIMIT_REACHED`, "
			+ "`IDEMPOTENCY_KEY_REUSED`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	public ResponseEntity<ContributorResponse> add(
			@RequestHeader(IdempotencyKeys.HEADER)
			@Pattern(regexp = IdempotencyKeys.PATTERN, message = IdempotencyKeys.MESSAGE) String idempotencyKey,
			@PathVariable UUID fundId, @Valid @RequestBody CreateContributorRequest request) {
		return FundController.respond(contributorService.add(currentUser.id(), fundId, request));
	}

	@PatchMapping("/{id}")
	@Operation(summary = "Rename a contributor", description = "The phone can't change. name \"\" removes the name.")
	@ApiResponse(responseCode = "200", description = "The contributor")
	@ApiResponse(responseCode = "404", description = "`FUND_NOT_FOUND`, `CONTRIBUTOR_NOT_FOUND`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "422", description = "`FUND_CLOSED`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	public ContributorResponse rename(
			@RequestHeader(IdempotencyKeys.HEADER)
			@Pattern(regexp = IdempotencyKeys.PATTERN, message = IdempotencyKeys.MESSAGE) String idempotencyKey,
			@PathVariable UUID fundId, @PathVariable UUID id, @Valid @RequestBody UpdateContributorRequest request) {
		return contributorService.rename(currentUser.id(), fundId, id, request);
	}

	@DeleteMapping("/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	@Operation(summary = "Remove a contributor", description = "Only when they have no live contributions.")
	@ApiResponse(responseCode = "204", description = "Removed")
	@ApiResponse(responseCode = "404", description = "`FUND_NOT_FOUND`, `CONTRIBUTOR_NOT_FOUND`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "409", description = "`CONTRIBUTOR_HAS_CONTRIBUTIONS`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "422", description = "`FUND_CLOSED`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	public void remove(
			@RequestHeader(IdempotencyKeys.HEADER)
			@Pattern(regexp = IdempotencyKeys.PATTERN, message = IdempotencyKeys.MESSAGE) String idempotencyKey,
			@PathVariable UUID fundId, @PathVariable UUID id) {
		contributorService.remove(currentUser.id(), fundId, id);
	}

}
