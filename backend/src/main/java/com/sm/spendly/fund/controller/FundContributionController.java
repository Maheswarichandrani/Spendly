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
import com.sm.spendly.fund.dto.ContributionResponse;
import com.sm.spendly.fund.dto.CreateContributionRequest;
import com.sm.spendly.fund.dto.UpdateContributionRequest;
import com.sm.spendly.fund.service.FundEntryService;

/** Money given to a fund. */
@RestController
@RequestMapping("/api/v1/funds/{fundId}/contributions")
@Tag(name = "Fund contributions", description = "Money a contributor gave to a fund.")
public class FundContributionController {

	private final FundEntryService entryService;

	private final CurrentUser currentUser;

	public FundContributionController(FundEntryService entryService, CurrentUser currentUser) {
		this.entryService = entryService;
		this.currentUser = currentUser;
	}

	@GetMapping
	@Operation(summary = "List contributions", description = "Newest first. Optional contributorId filter.")
	@ApiResponse(responseCode = "200", description = "One page")
	@ApiResponse(responseCode = "404", description = "`FUND_NOT_FOUND`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	public CursorPage<ContributionResponse> list(@PathVariable UUID fundId,
			@RequestParam(required = false) UUID contributorId,
			@RequestParam(defaultValue = "50") @Min(value = 1, message = "limit must be at least 1.")
			@Max(value = 100, message = "limit must be at most 100.") int limit,
			@RequestParam(required = false) @Size(max = 200, message = "cursor is invalid.") String cursor) {
		return entryService.listContributions(currentUser.id(), fundId, contributorId, limit, cursor);
	}

	@PostMapping
	@Operation(summary = "Add a contribution", description = "Same id and body again → 200 with the stored one.")
	@ApiResponse(responseCode = "201", description = "Added")
	@ApiResponse(responseCode = "200", description = "Replay of an earlier identical add")
	@ApiResponse(responseCode = "400", description = "`AMOUNT_INVALID`, `VALIDATION_FAILED`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "404", description = "`FUND_NOT_FOUND`, `CONTRIBUTOR_NOT_FOUND`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "409", description = "`ID_CONFLICT`, `IDEMPOTENCY_REQUEST_IN_PROGRESS`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "422", description = "`FUND_CLOSED`, `ENTRY_LIMIT_REACHED`, "
			+ "`IDEMPOTENCY_KEY_REUSED`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	public ResponseEntity<ContributionResponse> add(
			@RequestHeader(IdempotencyKeys.HEADER)
			@Pattern(regexp = IdempotencyKeys.PATTERN, message = IdempotencyKeys.MESSAGE) String idempotencyKey,
			@PathVariable UUID fundId, @Valid @RequestBody CreateContributionRequest request) {
		return FundController.respond(entryService.addContribution(currentUser.id(), fundId, request));
	}

	@PatchMapping("/{id}")
	@Operation(summary = "Edit a contribution", description = "Send only what changes. The contributor can't change.")
	@ApiResponse(responseCode = "200", description = "The contribution")
	@ApiResponse(responseCode = "400", description = "`AMOUNT_INVALID`, `VALIDATION_FAILED`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "404", description = "`FUND_NOT_FOUND`, `CONTRIBUTION_NOT_FOUND`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "422", description = "`FUND_CLOSED`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	public ContributionResponse update(
			@RequestHeader(IdempotencyKeys.HEADER)
			@Pattern(regexp = IdempotencyKeys.PATTERN, message = IdempotencyKeys.MESSAGE) String idempotencyKey,
			@PathVariable UUID fundId, @PathVariable UUID id, @Valid @RequestBody UpdateContributionRequest request) {
		return entryService.updateContribution(currentUser.id(), fundId, id, request);
	}

	@DeleteMapping("/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	@Operation(summary = "Delete a contribution", description = "Stops counting. Undo with POST /{id}/restore.")
	@ApiResponse(responseCode = "204", description = "Deleted (or was already)")
	@ApiResponse(responseCode = "404", description = "`FUND_NOT_FOUND`, `CONTRIBUTION_NOT_FOUND`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "422", description = "`FUND_CLOSED`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	public void delete(
			@RequestHeader(IdempotencyKeys.HEADER)
			@Pattern(regexp = IdempotencyKeys.PATTERN, message = IdempotencyKeys.MESSAGE) String idempotencyKey,
			@PathVariable UUID fundId, @PathVariable UUID id) {
		entryService.deleteContribution(currentUser.id(), fundId, id);
	}

	@PostMapping("/{id}/restore")
	@Operation(summary = "Undo a delete")
	@ApiResponse(responseCode = "200", description = "The restored contribution")
	@ApiResponse(responseCode = "404", description = "`FUND_NOT_FOUND`, `CONTRIBUTION_NOT_FOUND`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "422", description = "`FUND_CLOSED`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	public ContributionResponse restore(
			@RequestHeader(IdempotencyKeys.HEADER)
			@Pattern(regexp = IdempotencyKeys.PATTERN, message = IdempotencyKeys.MESSAGE) String idempotencyKey,
			@PathVariable UUID fundId, @PathVariable UUID id) {
		return entryService.restoreContribution(currentUser.id(), fundId, id);
	}

}
