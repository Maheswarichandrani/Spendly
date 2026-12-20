package com.sm.spendly.common.exception;

import org.springframework.http.HttpStatus;

/**
 * Stable, machine-readable error codes. The mobile app switches on {@link #name()},
 * so a code is never renamed or removed once shipped; add a new one instead.
 */
public enum ErrorCode {

	// Generic request problems
	VALIDATION_FAILED(HttpStatus.BAD_REQUEST, "Validation failed"),
	MALFORMED_REQUEST(HttpStatus.BAD_REQUEST, "Malformed request"),
	INVALID_PARAMETER(HttpStatus.BAD_REQUEST, "Invalid parameter"),
	BAD_REQUEST(HttpStatus.BAD_REQUEST, "Bad request"),
	NOT_FOUND(HttpStatus.NOT_FOUND, "Not found"),
	METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED, "Method not allowed"),
	NOT_ACCEPTABLE(HttpStatus.NOT_ACCEPTABLE, "Not acceptable"),
	UNSUPPORTED_MEDIA_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Unsupported media type"),
	PAYLOAD_TOO_LARGE(HttpStatus.PAYLOAD_TOO_LARGE, "Payload too large"),

	// Business outcomes
	CONFLICT(HttpStatus.CONFLICT, "Conflict"),
	BUSINESS_RULE_VIOLATION(HttpStatus.UNPROCESSABLE_CONTENT, "Business rule violated"),

	// Registration
	EMAIL_ALREADY_REGISTERED(HttpStatus.CONFLICT, "Email already registered"),
	PASSWORD_TOO_LONG(HttpStatus.BAD_REQUEST, "Password too long"),

	// Authentication
	INVALID_CREDENTIALS(HttpStatus.UNAUTHORIZED, "Invalid credentials"),
	UNAUTHENTICATED(HttpStatus.UNAUTHORIZED, "Unauthenticated"),
	INVALID_REFRESH_TOKEN(HttpStatus.UNAUTHORIZED, "Invalid refresh token"),

	// Not 401: the app treats every 401 as "token expired, refresh". A wrong current
	// password must not trigger that.
	CURRENT_PASSWORD_INCORRECT(HttpStatus.BAD_REQUEST, "Current password incorrect"),

	// Users
	USER_NOT_FOUND(HttpStatus.NOT_FOUND, "User not found"),
	CURRENCY_REQUIRED(HttpStatus.UNPROCESSABLE_CONTENT, "Currency required"),

	// Accounts
	ACCOUNT_NOT_FOUND(HttpStatus.NOT_FOUND, "Account not found"),
	ACCOUNT_NAME_TAKEN(HttpStatus.CONFLICT, "Account name taken"),
	ACCOUNT_LIMIT_REACHED(HttpStatus.UNPROCESSABLE_CONTENT, "Account limit reached"),
	ACCOUNT_ARCHIVED(HttpStatus.UNPROCESSABLE_CONTENT, "Account archived"),
	CREDIT_CARD_FIELDS_ONLY(HttpStatus.UNPROCESSABLE_CONTENT, "Credit card fields only"),
	ACCOUNT_HAS_TRANSACTIONS(HttpStatus.CONFLICT, "Account has transactions"),

	// Categories
	CATEGORY_NOT_FOUND(HttpStatus.NOT_FOUND, "Category not found"),
	CATEGORY_NAME_TAKEN(HttpStatus.CONFLICT, "Category name taken"),
	CATEGORY_IN_USE(HttpStatus.CONFLICT, "Category in use"),
	CATEGORY_LIMIT_REACHED(HttpStatus.UNPROCESSABLE_CONTENT, "Category limit reached"),
	CATEGORY_ARCHIVED(HttpStatus.UNPROCESSABLE_CONTENT, "Category archived"),
	CATEGORY_KIND_MISMATCH(HttpStatus.UNPROCESSABLE_CONTENT, "Category kind mismatch"),
	INVALID_REPLACEMENT_CATEGORY(HttpStatus.UNPROCESSABLE_CONTENT, "Invalid replacement category"),

	// Transactions
	TRANSACTION_NOT_FOUND(HttpStatus.NOT_FOUND, "Transaction not found"),
	CATEGORY_REQUIRED(HttpStatus.UNPROCESSABLE_CONTENT, "Category required"),
	TRANSFER_FIELDS_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "Transfer fields invalid"),
	TRANSFER_SAME_ACCOUNT(HttpStatus.UNPROCESSABLE_CONTENT, "Transfer to the same account"),
	IDEMPOTENCY_KEY_REUSED(HttpStatus.UNPROCESSABLE_CONTENT, "Idempotency key reused"),
	IDEMPOTENCY_REQUEST_IN_PROGRESS(HttpStatus.CONFLICT, "Idempotent request in progress"),

	// Reports
	INVALID_PERIOD(HttpStatus.BAD_REQUEST, "Invalid period"),

	// Client-chosen ids (funds). An id the client sent already belongs to something else.
	ID_CONFLICT(HttpStatus.CONFLICT, "Id conflict"),

	// Funds
	FUND_NOT_FOUND(HttpStatus.NOT_FOUND, "Fund not found"),
	FUND_CLOSED(HttpStatus.UNPROCESSABLE_CONTENT, "Fund closed"),
	FUND_LIMIT_REACHED(HttpStatus.UNPROCESSABLE_CONTENT, "Fund limit reached"),
	CONTRIBUTOR_NOT_FOUND(HttpStatus.NOT_FOUND, "Contributor not found"),
	CONTRIBUTOR_PHONE_TAKEN(HttpStatus.CONFLICT, "Contributor phone taken"),
	CONTRIBUTOR_HAS_CONTRIBUTIONS(HttpStatus.CONFLICT, "Contributor has contributions"),
	CONTRIBUTOR_LIMIT_REACHED(HttpStatus.UNPROCESSABLE_CONTENT, "Contributor limit reached"),
	CONTRIBUTION_NOT_FOUND(HttpStatus.NOT_FOUND, "Contribution not found"),
	SPEND_NOT_FOUND(HttpStatus.NOT_FOUND, "Spend not found"),
	ENTRY_LIMIT_REACHED(HttpStatus.UNPROCESSABLE_CONTENT, "Entry limit reached"),
	INVALID_PHONE(HttpStatus.BAD_REQUEST, "Invalid phone"),
	AMOUNT_INVALID(HttpStatus.BAD_REQUEST, "Amount invalid"),

	// Server side
	INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "Internal error");

	private final HttpStatus status;
	private final String title;

	ErrorCode(HttpStatus status, String title) {
		this.status = status;
		this.title = title;
	}

	public HttpStatus status() {
		return status;
	}

	public String title() {
		return title;
	}

}
