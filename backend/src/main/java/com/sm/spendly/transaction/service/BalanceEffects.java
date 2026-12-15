package com.sm.spendly.transaction.service;

import java.math.BigDecimal;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.UUID;

import com.sm.spendly.transaction.entity.TransactionKind;

/**
 * The money movement rule (AGENTS.md section 7) as code: how one transaction changes
 * account balances. Everything that touches balances goes through here, so the rule lives
 * in exactly one place.
 *
 * <pre>
 *   INCOME    account +amount
 *   EXPENSE   account -amount
 *   TRANSFER  account -amount, destination +amount
 * </pre>
 *
 * The maps are TreeMaps, sorted by account id. TransactionService applies deltas in that
 * order, so two requests that touch the same two accounts always lock them in the same
 * order and can't deadlock.
 */
final class BalanceEffects {

	private BalanceEffects() {
	}

	/** accountId -> delta this transaction adds to its balance. */
	static SortedMap<UUID, BigDecimal> of(TransactionKind kind, BigDecimal amount, UUID accountId,
			UUID destinationAccountId) {
		SortedMap<UUID, BigDecimal> effects = new TreeMap<>();
		switch (kind) {
			case INCOME -> effects.put(accountId, amount);
			case EXPENSE -> effects.put(accountId, amount.negate());
			case TRANSFER -> {
				effects.put(accountId, amount.negate());
				effects.merge(destinationAccountId, amount, BigDecimal::add);
			}
		}
		return effects;
	}

	/** Every delta flipped: what undoing the effect adds. */
	static SortedMap<UUID, BigDecimal> negate(Map<UUID, BigDecimal> effects) {
		SortedMap<UUID, BigDecimal> negated = new TreeMap<>();
		effects.forEach((accountId, delta) -> negated.put(accountId, delta.negate()));
		return negated;
	}

	/**
	 * What to add so the balances go from {@code before} to {@code after}: after - before per
	 * account. Accounts whose delta is zero are dropped (no UPDATE needed).
	 */
	static SortedMap<UUID, BigDecimal> difference(Map<UUID, BigDecimal> before, Map<UUID, BigDecimal> after) {
		SortedMap<UUID, BigDecimal> difference = new TreeMap<>(after);
		before.forEach((accountId, delta) -> difference.merge(accountId, delta.negate(), BigDecimal::add));
		// signum, not equals(ZERO): 0.0000 doesn't equal 0 for BigDecimal.equals.
		difference.values().removeIf(delta -> delta.signum() == 0);
		return difference;
	}

}
