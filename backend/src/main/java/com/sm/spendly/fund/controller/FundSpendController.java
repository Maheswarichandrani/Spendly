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
import com.sm.spendly.fund.dto.SpendResponse;
import com.sm.spendly.fund.dto.CreateSpendRequest;
import com.sm.spendly.fund.dto.UpdateSpendRequest;
import com.sm.spendly.fund.service.FundEntryService;

/** Money paid out of a fund. */
@RestController
@RequestMapping("/api/v1/funds/{fundId}/spends")
@Tag(name = "Fund spends", description = "Money paid out of a fund, with a reason.")
public class FundSpendController {

	private final FundEntryService entryService;

	private final CurrentUser currentUser;

	public FundSpendController(FundEntryService entryService, CurrentUser currentUser) {
		this.entryService = entryService;
		this.currentUser = currentUser;
	}

	@GetMapping
	@Operation(summary = "List spends", description = "Newest first.")
	@ApiResponse(responseCode = "200", description = "One page")
	@ApiResponse(responseCode = "404", description = "`FUND_NOT_FOUND`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	public CursorPage<SpendResponse> list(@PathVariable UUID fundId,
			@RequestParam(defaultValue = "50") @Min(value = 1, message = "limit must be at least 1.")
			@Max(value = 100, message = "limit must be at most 100.") int limit,
			@RequestParam(required = false) @Size(max = 200, message = "cursor is invalid.") String cursor) {
		return entryService.listSpends(currentUser.id(), fundId, limit, cursor);
	}

	@PostMapping
	@Operation(summary = "Add a spend", description = "Same id and body again → 200 with the stored one.")
	@ApiResponse(responseCode = "201", description = "Added")
	@ApiResponse(responseCode = "200", description = "Replay of an earlier identical add")
	@ApiResponse(responseCode = "400", description = "`AMOUNT_INVALID`, `VALIDATION_FAILED`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "404", description = "`FUND_NOT_FOUND`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "409", description = "`ID_CONFLICT`, `IDEMPOTENCY_REQUEST_IN_PROGRESS`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "422", description = "`FUND_CLOSED`, `ENTRY_LIMIT_REACHED`, "
			+ "`IDEMPOTENCY_KEY_REUSED`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	public ResponseEntity<SpendResponse> add(
			@RequestHeader(IdempotencyKeys.HEADER)
			@Pattern(regexp = IdempotencyKeys.PATTERN, message = IdempotencyKeys.MESSAGE) String idempotencyKey,
			@PathVariable UUID fundId, @Valid @RequestBody CreateSpendRequest request) {
		return FundController.respond(entryService.addSpend(currentUser.id(), fundId, request));
	}

	@PatchMapping("/{id}")
	@Operation(summary = "Edit a spend", description = "Send only what changes.")
	@ApiResponse(responseCode = "200", description = "The spend")
	@ApiResponse(responseCode = "400", description = "`AMOUNT_INVALID`, `VALIDATION_FAILED`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "404", description = "`FUND_NOT_FOUND`, `SPEND_NOT_FOUND`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "422", description = "`FUND_CLOSED`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	public SpendResponse update(
			@RequestHeader(IdempotencyKeys.HEADER)
			@Pattern(regexp = IdempotencyKeys.PATTERN, message = IdempotencyKeys.MESSAGE) String idempotencyKey,
			@PathVariable UUID fundId, @PathVariable UUID id, @Valid @RequestBody UpdateSpendRequest request) {
		return entryService.updateSpend(currentUser.id(), fundId, id, request);
	}

	@DeleteMapping("/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	@Operation(summary = "Delete a spend", description = "Stops counting. Undo with POST /{id}/restore.")
	@ApiResponse(responseCode = "204", description = "Deleted (or was already)")
	@ApiResponse(responseCode = "404", description = "`FUND_NOT_FOUND`, `SPEND_NOT_FOUND`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "422", description = "`FUND_CLOSED`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	public void delete(
			@RequestHeader(IdempotencyKeys.HEADER)
			@Pattern(regexp = IdempotencyKeys.PATTERN, message = IdempotencyKeys.MESSAGE) String idempotencyKey,
			@PathVariable UUID fundId, @PathVariable UUID id) {
		entryService.deleteSpend(currentUser.id(), fundId, id);
	}

	@PostMapping("/{id}/restore")
	@Operation(summary = "Undo a delete")
	@ApiResponse(responseCode = "200", description = "The restored spend")
	@ApiResponse(responseCode = "404", description = "`FUND_NOT_FOUND`, `SPEND_NOT_FOUND`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "422", description = "`FUND_CLOSED`", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	public SpendResponse restore(
			@RequestHeader(IdempotencyKeys.HEADER)
			@Pattern(regexp = IdempotencyKeys.PATTERN, message = IdempotencyKeys.MESSAGE) String idempotencyKey,
			@PathVariable UUID fundId, @PathVariable UUID id) {
		return entryService.restoreSpend(currentUser.id(), fundId, id);
	}

}
