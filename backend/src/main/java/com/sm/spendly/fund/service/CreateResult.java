package com.sm.spendly.fund.service;

/**
 * What an idempotent create returns: the row, and whether this call made it (201) or an
 * earlier call with the same id already had (200, a replay).
 */
public record CreateResult<T>(T body, boolean created) {

	static <T> CreateResult<T> created(T body) {
		return new CreateResult<>(body, true);
	}

	static <T> CreateResult<T> replayed(T body) {
		return new CreateResult<>(body, false);
	}

}
