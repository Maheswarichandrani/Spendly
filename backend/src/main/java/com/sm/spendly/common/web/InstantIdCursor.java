package com.sm.spendly.common.web;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.UUID;

import com.sm.spendly.common.exception.BadRequestException;
import com.sm.spendly.common.exception.ErrorCode;

/**
 * The position in a list after which the next page starts: the last row's
 * (instant, id), where the instant is the list's sort column (occurredAt for transactions and
 * fund entries, createdAt for funds and contributors). Shared by every keyset-paginated list. Sent to the app as base64url text so it stays opaque: the app passes
 * it back unchanged and never builds one.
 *
 * <p>Why not ?page=3 (OFFSET)? OFFSET 10000 makes the database read and throw away 10000
 * rows, and if a new transaction is added between two page loads every row shifts by one:
 * the app sees a duplicate or misses one. A cursor says "continue after this exact row",
 * uses the index directly, and doesn't shift.
 */
public record InstantIdCursor(Instant at, UUID id) {

	public String encode() {
		String raw = at + "|" + id;
		return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
	}

	/** Anything that isn't a cursor we made gives 400, never a 500. */
	public static InstantIdCursor decode(String cursor) {
		try {
			String raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
			int bar = raw.indexOf('|');
			if (bar < 0) {
				throw invalid();
			}
			return new InstantIdCursor(Instant.parse(raw.substring(0, bar)), UUID.fromString(raw.substring(bar + 1)));
		}
		catch (IllegalArgumentException | DateTimeParseException ex) {
			throw invalid();
		}
	}

	private static BadRequestException invalid() {
		return new BadRequestException(ErrorCode.INVALID_PARAMETER, "Parameter 'cursor' is missing or invalid.");
	}

}
