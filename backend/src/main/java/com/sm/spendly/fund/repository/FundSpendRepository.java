package com.sm.spendly.fund.repository;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.sm.spendly.fund.entity.FundSpend;

/** Every aggregate here counts only live rows. */
public interface FundSpendRepository extends JpaRepository<FundSpend, UUID>, JpaSpecificationExecutor<FundSpend> {

	Optional<FundSpend> findByIdAndFundIdAndUserId(UUID id, UUID fundId, UUID userId);

	long countByFundIdAndDeletedAtIsNull(UUID fundId);

	@Query("""
			select new com.sm.spendly.fund.repository.EntrySums(s.fundId, sum(s.amount), count(s), max(s.occurredAt))
			from FundSpend s
			where s.fundId in :fundIds and s.deletedAt is null
			group by s.fundId""")
	List<EntrySums> sumsByFunds(@Param("fundIds") Collection<UUID> fundIds);

	/**
	 * Spend per reason, largest first. "Lamps" and "lamps" are one reason: we group by the
	 * lower-cased text. The label shown is the spelling of the most recent spend in that
	 * group: array_agg collects the reasons newest first and [1] takes the first. Native SQL
	 * because JPQL has no array_agg.
	 */
	@Query(nativeQuery = true, value = """
			select (array_agg(s.reason order by s.occurred_at desc, s.id desc))[1] as reason,
			       sum(s.amount) as total
			from fund_spends s
			where s.fund_id = :fundId and s.deleted_at is null
			group by lower(s.reason)
			order by total desc, reason""")
	List<ReasonRow> totalsByReason(@Param("fundId") UUID fundId);

	/** Interface projection: Spring Data fills each getter from the column of the same name. */
	interface ReasonRow {

		String getReason();

		BigDecimal getTotal();

	}

}
