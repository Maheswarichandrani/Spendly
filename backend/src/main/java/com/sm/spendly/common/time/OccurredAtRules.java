package com.sm.spendly.common.time;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import com.sm.spendly.common.exception.BadRequestException;
import com.sm.spendly.common.exception.ErrorCode;

/**
 * The one rule for "when did this money move", shared by transactions and fund entries.
 */
public final class OccurredAtRules {

	public static final Instant EARLIEST = Instant.parse("2000-01-01T00:00:00Z");

	/** Small clock differences and time zones ahead of UTC; real "future" items are recurring (later). */
	public static final Duration MAX_AHEAD = Duration.ofDays(1);

	private OccurredAtRules() {
	}

	/**
	 * Bounds the date and cuts it to microseconds, the precision Postgres stores. Without
	 * that, the value in memory (nanoseconds) would differ from the stored one: a list
	 * cursor or an idempotent-replay comparison built from it would not match exactly.
	 */
	public static Instant checked(Instant occurredAt) {
		if (occurredAt.isBefore(EARLIEST) || occurredAt.isAfter(Instant.now().plus(MAX_AHEAD))) {
			throw new BadRequestException(ErrorCode.VALIDATION_FAILED,
					"occurredAt must be between 2000-01-01 and 1 day from now.");
		}
		return occurredAt.truncatedTo(ChronoUnit.MICROS);
	}

}
