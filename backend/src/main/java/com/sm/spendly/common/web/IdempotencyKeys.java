package com.sm.spendly.common.web;

/**
 * The Idempotency-Key header: a value the app makes once per write and repeats when it
 * retries that write. Funds don't store it (their ids make creates idempotent) but still
 * require and validate it, so every write endpoint speaks the same contract.
 */
public final class IdempotencyKeys {

	public static final String HEADER = "Idempotency-Key";

	public static final String PATTERN = "^[A-Za-z0-9_-]{8,64}$";

	public static final String MESSAGE = "Idempotency-Key must be 8-64 letters, digits, _ or -.";

	private IdempotencyKeys() {
	}

}
