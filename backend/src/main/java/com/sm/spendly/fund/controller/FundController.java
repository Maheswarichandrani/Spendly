package com.sm.spendly.fund.controller;

import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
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
import com.sm.spendly.fund.dto.CreateFundRequest;
import com.sm.spendly.fund.dto.FundResponse;
import com.sm.spendly.fund.dto.FundSummaryResponse;
import com.sm.spendly.fund.dto.UpdateFundRequest;
import com.sm.spendly.fund.entity.FundStatus;
import com.sm.spendly.fund.service.CreateResult;
import com.sm.spendly.fund.service.FundService;

/**
 * Funds. Every write requires an Idempotency-Key header (validated, not stored: the ids in
 * the bodies make creates idempotent, and the other writes are idempotent by nature).
 */
@RestController
@RequestMapping("/api/v1/funds")
@Tag(name = "Funds", description = "Pots of money collected from contributors and spent with a reason. "
		+ "Separate from accounts: nothing here moves a balance or counts in reports.")
public class FundController {

	private final FundService fundService;

	private final CurrentUser currentUser;

	public FundController(FundService fundService, CurrentUser currentUser) {
		this.fundService = fundService;
		this.currentUser = currentUser;
	}

	@GetMapping
	@Operation(summary = "List my funds", description = "Newest created first. Deleted funds never appear.")
	@ApiResponse(responseCode = "200", description = "One page")
	@ApiResponse(responseCode = "400", description = "`INVALID_PARAMETER`, `VALIDATION_FAILED`",
			content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	public CursorPage<FundResponse> list(
			@RequestParam(required = false) FundStatus status,
			@RequestParam(defaultValue = "50") @Min(value = 1, message = "limit must be at least 1.")
			@Max(value = 100, message = "limit must be at most 100.") int limit,
			@Parameter(description = "nextCursor from the previous page.")
			@RequestParam(required = false) @Size(max = 200, message = "cursor is invalid.") String cursor) {
		return fundService.list(currentUser.id(), status, limit, cursor);
	}

	@PostMapping
	@Operation(summary = "Create a fund",
			description = "The app chooses the id. Sending the same id and body again returns 200 with the stored fund.")
	@ApiResponse(responseCode = "201", description = "Created")
	@ApiResponse(responseCode = "200", description = "Replay of an earlier identical create")
	@ApiResponse(responseCode = "400", description = "`VALIDATION_FAILED`, `INVALID_PARAMETER`",
			content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "409", description = "`ID_CONFLICT`, `IDEMPOTENCY_REQUEST_IN_PROGRESS`",
			content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "422", description = "`FUND_LIMIT_REACHED`, `IDEMPOTENCY_KEY_REUSED`",
			content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	public ResponseEntity<FundResponse> create(
			@RequestHeader(IdempotencyKeys.HEADER)
			@Pattern(regexp = IdempotencyKeys.PATTERN, message = IdempotencyKeys.MESSAGE) String idempotencyKey,
			@Valid @RequestBody CreateFundRequest request) {
		return respond(fundService.create(currentUser.id(), request));
	}

	@GetMapping("/{id}")
	@Operation(summary = "Get one fund with its totals")
	@ApiResponse(responseCode = "200", description = "The fund")
	@ApiResponse(responseCode = "404", description = "`FUND_NOT_FOUND` (also when deleted)",
			content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	public FundResponse get(@PathVariable UUID id) {
		return fundService.get(currentUser.id(), id);
	}

	@PatchMapping("/{id}")
	@Operation(summary = "Edit a fund", description = "Send only what changes. clearTarget: true removes the target.")
	@ApiResponse(responseCode = "200", description = "The updated fund")
	@ApiResponse(responseCode = "404", description = "`FUND_NOT_FOUND`",
			content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "422", description = "`FUND_CLOSED`, `BUSINESS_RULE_VIOLATION` (target with clearTarget)",
			content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	public FundResponse update(
			@RequestHeader(IdempotencyKeys.HEADER)
			@Pattern(regexp = IdempotencyKeys.PATTERN, message = IdempotencyKeys.MESSAGE) String idempotencyKey,
			@PathVariable UUID id, @Valid @RequestBody UpdateFundRequest request) {
		return fundService.update(currentUser.id(), id, request);
	}

	@PostMapping("/{id}/close")
	@Operation(summary = "Close a fund", description = "A closed fund is read-only. Closing twice is fine.")
	@ApiResponse(responseCode = "200", description = "The closed fund")
	@ApiResponse(responseCode = "404", description = "`FUND_NOT_FOUND`",
			content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	public FundResponse close(
			@RequestHeader(IdempotencyKeys.HEADER)
			@Pattern(regexp = IdempotencyKeys.PATTERN, message = IdempotencyKeys.MESSAGE) String idempotencyKey,
			@PathVariable UUID id) {
		return fundService.close(currentUser.id(), id);
	}

	@PostMapping("/{id}/reopen")
	@Operation(summary = "Reopen a closed fund")
	@ApiResponse(responseCode = "200", description = "The open fund")
	@ApiResponse(responseCode = "404", description = "`FUND_NOT_FOUND`",
			content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	public FundResponse reopen(
			@RequestHeader(IdempotencyKeys.HEADER)
			@Pattern(regexp = IdempotencyKeys.PATTERN, message = IdempotencyKeys.MESSAGE) String idempotencyKey,
			@PathVariable UUID id) {
		return fundService.reopen(currentUser.id(), id);
	}

	@DeleteMapping("/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	@Operation(summary = "Delete a fund", description = "Can be undone with POST /{id}/restore.")
	@ApiResponse(responseCode = "204", description = "Deleted (or was already)")
	@ApiResponse(responseCode = "404", description = "`FUND_NOT_FOUND`",
			content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	public void delete(
			@RequestHeader(IdempotencyKeys.HEADER)
			@Pattern(regexp = IdempotencyKeys.PATTERN, message = IdempotencyKeys.MESSAGE) String idempotencyKey,
			@PathVariable UUID id) {
		fundService.delete(currentUser.id(), id);
	}

	@PostMapping("/{id}/restore")
	@Operation(summary = "Undo a delete")
	@ApiResponse(responseCode = "200", description = "The restored fund")
	@ApiResponse(responseCode = "404", description = "`FUND_NOT_FOUND`",
			content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "422", description = "`FUND_LIMIT_REACHED`",
			content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	public FundResponse restore(
			@RequestHeader(IdempotencyKeys.HEADER)
			@Pattern(regexp = IdempotencyKeys.PATTERN, message = IdempotencyKeys.MESSAGE) String idempotencyKey,
			@PathVariable UUID id) {
		return fundService.restore(currentUser.id(), id);
	}

	@GetMapping("/{id}/summary")
	@Operation(summary = "Fund overview numbers",
			description = "Totals, target progress, top 5 contributors and spend by reason.")
	@ApiResponse(responseCode = "200", description = "The summary")
	@ApiResponse(responseCode = "404", description = "`FUND_NOT_FOUND`",
			content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	public FundSummaryResponse summary(@PathVariable UUID id) {
		return fundService.summary(currentUser.id(), id);
	}

	/** 201 for a fresh create, 200 for a replay. ResponseEntity lets us pick per call. */
	static <T> ResponseEntity<T> respond(CreateResult<T> result) {
		return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(result.body());
	}

}
