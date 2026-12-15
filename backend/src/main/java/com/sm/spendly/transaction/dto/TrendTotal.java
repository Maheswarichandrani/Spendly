package com.sm.spendly.transaction.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

import com.sm.spendly.transaction.entity.TransactionKind;

/**
 * Sum of one kind in one bucket (a day or a month, in the user's timezone).
 *
 * @param bucket the day, or the first day of the month
 */
public record TrendTotal(LocalDate bucket, TransactionKind kind, BigDecimal total) {
}
