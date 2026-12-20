package com.sm.spendly.fund.repository;

import java.time.Instant;
import java.util.UUID;

import org.springframework.data.jpa.domain.Specification;

import com.sm.spendly.common.web.InstantIdCursor;

/**
 * Small reusable WHERE pieces for the fund lists (Specifications, note 011). Generic over
 * the entity because all four fund tables share the column names they filter on.
 */
public final class FundSpecs {

	private FundSpecs() {
	}

	public static <T> Specification<T> equal(String attribute, Object value) {
		return (root, query, cb) -> cb.equal(root.get(attribute), value);
	}

	public static <T> Specification<T> isNull(String attribute) {
		return (root, query, cb) -> cb.isNull(root.get(attribute));
	}

	/**
	 * Keyset condition for the next page: rows strictly after the cursor row in the list's
	 * order. Newest first: {@code (at, id) < (cursor.at, cursor.id)}. Oldest first: {@code >}.
	 */
	public static <T> Specification<T> after(String instantAttribute, InstantIdCursor cursor, boolean newestFirst) {
		Instant at = cursor.at();
		UUID id = cursor.id();
		return (root, query, cb) -> newestFirst
				? cb.or(cb.lessThan(root.get(instantAttribute), at),
						cb.and(cb.equal(root.get(instantAttribute), at), cb.lessThan(root.<UUID>get("id"), id)))
				: cb.or(cb.greaterThan(root.get(instantAttribute), at),
						cb.and(cb.equal(root.get(instantAttribute), at), cb.greaterThan(root.<UUID>get("id"), id)));
	}

}
