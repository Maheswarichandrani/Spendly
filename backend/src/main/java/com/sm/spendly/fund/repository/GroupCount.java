package com.sm.spendly.fund.repository;

import java.util.UUID;

/** A count per group, from a JPQL GROUP BY. */
public record GroupCount(UUID groupId, Long count) {
}
