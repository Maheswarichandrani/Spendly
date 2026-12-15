package com.sm.spendly.transaction.dto;

import java.math.BigDecimal;
import java.util.UUID;

import com.sm.spendly.transaction.entity.TransactionKind;

/**
 * Sum of one category's income or expense in a period. Built by the database: JPQL
 * {@code select new ...CategoryTotal(t.kind, t.categoryId, sum(t.amount)) ... group by}
 * calls this constructor once per group (a DTO projection, note 009).
 */
public record CategoryTotal(TransactionKind kind, UUID categoryId, BigDecimal total) {
}
