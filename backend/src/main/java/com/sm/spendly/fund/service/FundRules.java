package com.sm.spendly.fund.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.jpa.repository.JpaRepository;

import com.sm.spendly.common.exception.BadRequestException;
import com.sm.spendly.common.exception.BusinessRuleException;
import com.sm.spendly.common.exception.ConflictException;
import com.sm.spendly.common.exception.ErrorCode;
import com.sm.spendly.common.money.Money;
import com.sm.spendly.common.persistence.ClientIdEntity;
import com.sm.spendly.common.persistence.ConstraintNames;
import com.sm.spendly.common.web.CursorPage;
import com.sm.spendly.common.web.InstantIdCursor;

/** Small rules shared by the fund services. Static, no state, no proxy needed. */
final class FundRules {

	/** Live contributions + spends per fund. */
	static final int MAX_ENTRIES_PER_FUND = 10_000;

	private FundRules() {
	}

	/** The contract's own code for a bad amount: 400 AMOUNT_INVALID, not VALIDATION_FAILED. */
	static BigDecimal requireAmount(BigDecimal amount) {
		if (!Money.isValidPositiveAmount(amount)) {
			throw new BadRequestException(ErrorCode.AMOUNT_INVALID,
					"Amount must be more than 0 with at most 15 digits and 4 decimals.");
		}
		return amount;
	}

	/** BigDecimal-safe equality that also accepts null on both sides ("2.0" equals "2.00"). */
	static boolean sameAmount(BigDecimal a, BigDecimal b) {
		if (a == null || b == null) {
			return a == b;
		}
		return a.compareTo(b) == 0;
	}

	static boolean same(Object a, Object b) {
		return Objects.equals(a, b);
	}

	/** The id exists but belongs to another user, or to another fund. Says nothing about whose. */
	static ConflictException idConflict() {
		return new ConflictException(ErrorCode.ID_CONFLICT, "This id is already used. Generate a new id.");
	}

	/** Same id as an earlier create, different content. */
	static BusinessRuleException idReused() {
		return new BusinessRuleException(ErrorCode.IDEMPOTENCY_KEY_REUSED,
				"This id was already used with different data. Generate a new id.");
	}

	/**
	 * Inserts a new row now (flush), so a primary-key clash shows up here and not at commit.
	 * A clash on the primary key means an identical create is running at this moment: the
	 * app retries and the retry finds the row and replays it. We can't answer 200 from here,
	 * because a failed insert has already marked this database transaction rollback-only.
	 */
	static <T extends ClientIdEntity> T insert(JpaRepository<T, ?> repository, T entity, String table) {
		try {
			return repository.saveAndFlush(entity);
		}
		catch (DataIntegrityViolationException ex) {
			if ((table + "_pkey").equals(ConstraintNames.of(ex))) {
				throw new ConflictException(ErrorCode.IDEMPOTENCY_REQUEST_IN_PROGRESS,
						"The same request is still being processed. Retry in a moment.");
			}
			throw ex;
		}
	}

	/**
	 * Cuts a "limit + 1" result to one page. The extra row only tells us there is a next
	 * page; the cursor is the last row actually returned.
	 */
	static <T extends ClientIdEntity, R> CursorPage<R> page(List<T> rows, int limit, Function<T, Instant> sortValue,
			Function<List<T>, List<R>> toResponses) {
		String nextCursor = null;
		if (rows.size() > limit) {
			rows = rows.subList(0, limit);
			T last = rows.get(limit - 1);
			nextCursor = new InstantIdCursor(sortValue.apply(last), last.getId()).encode();
		}
		return new CursorPage<>(toResponses.apply(rows), nextCursor);
	}

}
