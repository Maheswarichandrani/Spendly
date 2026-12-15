package com.sm.spendly.transaction.dto;

import java.time.LocalDate;
import java.util.UUID;

import com.sm.spendly.transaction.entity.TransactionKind;

/**
 * The list's query parameters, gathered by the controller (already validated there).
 * Every field except limit is optional; null = don't filter on it.
 *
 * @param from first day, inclusive, in the user's timezone
 * @param to last day, inclusive, in the user's timezone
 * @param accountId source or destination account
 * @param q text the note must contain, case-insensitive
 * @param cursor nextCursor of the previous page
 */
public record TransactionFilter(
		LocalDate from,
		LocalDate to,
		UUID accountId,
		UUID categoryId,
		TransactionKind kind,
		String q,
		int limit,
		String cursor) {
}
