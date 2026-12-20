package com.sm.spendly.fund.repository;

import java.math.BigDecimal;
import java.util.UUID;

/** Sum of one contributor's live contributions. */
public record ContributorTotal(UUID contributorId, BigDecimal total) {
}
