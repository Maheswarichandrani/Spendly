package com.sm.spendly.transaction.controller;

import java.time.LocalDate;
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

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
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
import com.sm.spendly.transaction.dto.CreateTransactionRequest;
import com.sm.spendly.transaction.dto.TransactionFilter;
import com.sm.spendly.transaction.dto.TransactionResponse;
import com.sm.spendly.transaction.dto.UpdateTransactionRequest;
import com.sm.spendly.transaction.entity.TransactionKind;
import com.sm.spendly.transaction.service.TransactionService;

/**
 * Income, expenses and transfers. The constraint annotations on plain parameters
 * (@Pattern on the header, @Min/@Max on limit...) are checked by Spring MVC's built-in
 * method validation; a failure is a 400 VALIDATION_FAILED like a bad body.
 */
@RestController
@RequestMapping("/api/v1/transactions")
@Tag(name = "Transactions", description = "Income, expenses and transfers. Every one moves account balances.")
public class TransactionController {

	static final String IDEMPOTENCY_KEY = "Idempotency-Key";

	private final TransactionService transactionService;

	private final CurrentUser currentUser;

	public TransactionController(TransactionService transactionService, CurrentUser currentUser) {
		this.transactionService = transactionService;
		this.currentUser = currentUser;
	}

	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	@Operation(summary = "Record a transaction",
			description = "INCOME/EXPENSE need categoryId (same kind); TRANSFER needs destinationAccountId. "
					+ "Send a new Idempotency-Key per save and the SAME key when retrying it: a retry returns the "
					+ "first result instead of posting twice.")
	@ApiResponse(responseCode = "201", description = "Created (or the stored result of an earlier identical request)")
	@ApiResponse(responseCode = "400", description = "`VALIDATION_FAILED`, `INVALID_PARAMETER` (missing Idempotency-Key)",
			content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "404", description = "`ACCOUNT_NOT_FOUND`, `CATEGORY_NOT_FOUND`",
			content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "409", description = "`IDEMPOTENCY_REQUEST_IN_PROGRESS`: retry shortly",
			content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "422", description = "`CATEGORY_REQUIRED`, `TRANSFER_FIELDS_INVALID`, "
			+ "`TRANSFER_SAME_ACCOUNT`, `CATEGORY_KIND_MISMATCH`, `ACCOUNT_ARCHIVED`, `CATEGORY_ARCHIVED`, "
			+ "`IDEMPOTENCY_KEY_REUSED`",
			content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	public TransactionResponse create(
			@Parameter(description = "Unique per save, reused on retry. 8-64 of A-Z a-z 0-9 _ -. A UUID works.",
					example = "3f2c9a1e-7b44-4c1d-9a0e-1f2b3c4d5e6f")
			@RequestHeader(IDEMPOTENCY_KEY)
			@Pattern(regexp = "^[A-Za-z0-9_-]{8,64}$", message = "Idempotency-Key must be 8-64 letters, digits, _ or -.")
			String idempotencyKey,
			@Valid @RequestBody CreateTransactionRequest request) {
		return transactionService.create(currentUser.id(), idempotencyKey, request);
	}

	@GetMapping
	@Operation(summary = "List my transactions",
			description = "Newest first. Every filter is optional and they combine (AND). "
					+ "Dates are days in my timezone, both inclusive. For the next page pass nextCursor as cursor.")
	@ApiResponse(responseCode = "200", description = "One page")
	@ApiResponse(responseCode = "400", description = "`INVALID_PARAMETER`, `VALIDATION_FAILED`",
			content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	public CursorPage<TransactionResponse> list(
			@Parameter(description = "First day, inclusive.", example = "2026-12-01")
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
			@Parameter(description = "Last day, inclusive.", example = "2026-12-31")
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
			@Parameter(description = "Money out of or into this account.")
			@RequestParam(required = false) UUID accountId,
			@RequestParam(required = false) UUID categoryId,
			@RequestParam(required = false) TransactionKind kind,
			@Parameter(description = "Text the note contains, any case.")
			@RequestParam(required = false) @Size(max = 100, message = "q must be at most 100 characters.") String q,
			@RequestParam(defaultValue = "50") @Min(value = 1, message = "limit must be at least 1.")
			@Max(value = 100, message = "limit must be at most 100.") int limit,
			@Parameter(description = "nextCursor from the previous page.")
			@RequestParam(required = false) @Size(max = 200, message = "cursor is invalid.") String cursor) {
		return transactionService.list(currentUser.id(),
				new TransactionFilter(from, to, accountId, categoryId, kind, q, limit, cursor));
	}

	@GetMapping("/{id}")
	@Operation(summary = "Get one transaction")
	@ApiResponse(responseCode = "200", description = "The transaction")
	@ApiResponse(responseCode = "404", description = "`TRANSACTION_NOT_FOUND` (also when deleted)",
			content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	public TransactionResponse get(@PathVariable UUID id) {
		return transactionService.get(currentUser.id(), id);
	}

	@PatchMapping("/{id}")
	@Operation(summary = "Edit a transaction",
			description = "Send only what changes. The kind can't change. Balances move by the difference.")
	@ApiResponse(responseCode = "200", description = "The updated transaction")
	@ApiResponse(responseCode = "400", description = "`VALIDATION_FAILED`",
			content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "404", description = "`TRANSACTION_NOT_FOUND`, `ACCOUNT_NOT_FOUND`, `CATEGORY_NOT_FOUND`",
			content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "422", description = "`TRANSFER_FIELDS_INVALID`, `TRANSFER_SAME_ACCOUNT`, "
			+ "`CATEGORY_KIND_MISMATCH`, `ACCOUNT_ARCHIVED`, `CATEGORY_ARCHIVED`",
			content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	public TransactionResponse update(@PathVariable UUID id, @Valid @RequestBody UpdateTransactionRequest request) {
		return transactionService.update(currentUser.id(), id, request);
	}

	@DeleteMapping("/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	@Operation(summary = "Delete a transaction",
			description = "Its effect on balances is reversed. Can be undone with POST /{id}/restore.")
	@ApiResponse(responseCode = "204", description = "Deleted (or was already)")
	@ApiResponse(responseCode = "404", description = "`TRANSACTION_NOT_FOUND`",
			content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	public void delete(@PathVariable UUID id) {
		transactionService.delete(currentUser.id(), id);
	}

	@PostMapping("/{id}/restore")
	@Operation(summary = "Undo a delete", description = "Balances move back.")
	@ApiResponse(responseCode = "200", description = "The restored transaction")
	@ApiResponse(responseCode = "404", description = "`TRANSACTION_NOT_FOUND`",
			content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ApiProblem.class)))
	public TransactionResponse restore(@PathVariable UUID id) {
		return transactionService.restore(currentUser.id(), id);
	}

}
