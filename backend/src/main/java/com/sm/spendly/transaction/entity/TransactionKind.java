package com.sm.spendly.transaction.entity;

import java.util.Set;

import com.sm.spendly.category.entity.CategoryKind;

/**
 * What a money movement is. The kind decides how it changes balances (BalanceEffects) and
 * whether reports count it (AGENTS.md section 7). Release 1 has these three; lend, borrow and
 * the rest come later with a migration that widens the CHECK.
 */
public enum TransactionKind {

	INCOME,
	EXPENSE,
	TRANSFER;

	/**
	 * The one rule for reports, budgets and insights: only these count as earning or
	 * spending. A transfer moves your own money and is neither.
	 */
	public static final Set<TransactionKind> REPORTABLE = Set.of(INCOME, EXPENSE);

	/** The category kind this transaction needs, or null for a transfer (no category). */
	public CategoryKind categoryKind() {
		return switch (this) {
			case INCOME -> CategoryKind.INCOME;
			case EXPENSE -> CategoryKind.EXPENSE;
			case TRANSFER -> null;
		};
	}

}
