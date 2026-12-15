package com.sm.spendly.transaction.dto;

import java.math.BigDecimal;

import com.sm.spendly.transaction.entity.TransactionKind;

/** Sum of one kind (INCOME or EXPENSE) in a period. A JPQL constructor projection. */
public record KindTotal(TransactionKind kind, BigDecimal total) {
}
