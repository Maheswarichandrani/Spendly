package com.sm.spendly.fund.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * One row of a grouped aggregate over live entries: the group (a fund or a contributor),
 * the sum of amounts, how many entries, and the latest occurredAt. Built by JPQL
 * {@code select new ...EntrySums(...)} straight from the database's GROUP BY.
 */
public record EntrySums(UUID groupId, BigDecimal total, Long count, Instant lastAt) {
}
