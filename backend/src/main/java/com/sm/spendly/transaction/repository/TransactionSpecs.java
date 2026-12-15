package com.sm.spendly.transaction.repository;

import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

import org.springframework.data.jpa.domain.Specification;

import com.sm.spendly.transaction.entity.Transaction;
import com.sm.spendly.transaction.entity.TransactionKind;

/**
 * Building blocks for the filtered list. Each method returns one condition of the WHERE
 * clause as a {@link Specification}: a small function that, given the query's root
 * ({@code t}), its CriteriaQuery and the CriteriaBuilder ({@code cb}), returns a Predicate.
 *
 * <p>The service picks the ones whose filter the app sent and combines them with
 * {@code Specification.allOf(...)} (AND). Hibernate turns the result into one SQL query.
 * This replaces the fragile {@code (:x is null or t.x = :x)} JPQL trick, which Postgres
 * often rejects ("could not determine data type of parameter").
 *
 * <p>Attribute names ("userId", "occurredAt"...) are the Java field names of Transaction.
 */
public final class TransactionSpecs {

	private TransactionSpecs() {
	}

	public static Specification<Transaction> ownedBy(UUID userId) {
		return (t, query, cb) -> cb.equal(t.get("userId"), userId);
	}

	public static Specification<Transaction> notDeleted() {
		return (t, query, cb) -> cb.isNull(t.get("deletedAt"));
	}

	/** occurred_at >= from (inclusive). */
	public static Specification<Transaction> occurredFrom(Instant from) {
		return (t, query, cb) -> cb.greaterThanOrEqualTo(t.get("occurredAt"), from);
	}

	/** occurred_at < before (exclusive): the start of the day after the last wanted day. */
	public static Specification<Transaction> occurredBefore(Instant before) {
		return (t, query, cb) -> cb.lessThan(t.get("occurredAt"), before);
	}

	/** Money left this account or came into it (a transfer appears in both accounts). */
	public static Specification<Transaction> touchesAccount(UUID accountId) {
		return (t, query, cb) -> cb.or(
				cb.equal(t.get("accountId"), accountId),
				cb.equal(t.get("destinationAccountId"), accountId));
	}

	public static Specification<Transaction> inCategory(UUID categoryId) {
		return (t, query, cb) -> cb.equal(t.get("categoryId"), categoryId);
	}

	public static Specification<Transaction> ofKind(TransactionKind kind) {
		return (t, query, cb) -> cb.equal(t.get("kind"), kind);
	}

	/**
	 * Case-insensitive "note contains text". % and _ are LIKE wildcards; the user's text is
	 * escaped so searching "50%" finds "50%" and not everything starting with "50".
	 */
	public static Specification<Transaction> noteContains(String text) {
		String pattern = "%" + escapeLike(text.toLowerCase(Locale.ROOT)) + "%";
		return (t, query, cb) -> cb.like(cb.lower(t.get("note")), pattern, '\\');
	}

	/**
	 * Keyset pagination: rows that come after the cursor in the order
	 * {@code occurred_at DESC, id DESC}. In SQL:
	 * {@code occurred_at < :at OR (occurred_at = :at AND id < :id)}.
	 * The id breaks ties between rows with the same time, so no row is skipped or repeated.
	 */
	public static Specification<Transaction> after(Instant occurredAt, UUID id) {
		return (t, query, cb) -> cb.or(
				cb.lessThan(t.get("occurredAt"), occurredAt),
				cb.and(cb.equal(t.get("occurredAt"), occurredAt), cb.lessThan(t.<UUID>get("id"), id)));
	}

	static String escapeLike(String text) {
		return text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
	}

}
