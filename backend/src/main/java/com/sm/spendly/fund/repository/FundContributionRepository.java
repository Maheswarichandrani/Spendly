package com.sm.spendly.fund.repository;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.sm.spendly.fund.entity.FundContribution;

/**
 * Every aggregate here counts only live rows ({@code deletedAt is null}): a deleted
 * contribution never appears in any sum.
 */
public interface FundContributionRepository
		extends JpaRepository<FundContribution, UUID>, JpaSpecificationExecutor<FundContribution> {

	Optional<FundContribution> findByIdAndFundIdAndUserId(UUID id, UUID fundId, UUID userId);

	long countByFundIdAndDeletedAtIsNull(UUID fundId);

	long countByContributorIdAndDeletedAtIsNull(UUID contributorId);

	/** Sum, count and latest date per fund, for a page of funds (or one fund). */
	@Query("""
			select new com.sm.spendly.fund.repository.EntrySums(c.fundId, sum(c.amount), count(c), max(c.occurredAt))
			from FundContribution c
			where c.fundId in :fundIds and c.deletedAt is null
			group by c.fundId""")
	List<EntrySums> sumsByFunds(@Param("fundIds") Collection<UUID> fundIds);

	/** Sum, count and latest date per contributor, for a page of contributors. */
	@Query("""
			select new com.sm.spendly.fund.repository.EntrySums(c.contributorId, sum(c.amount), count(c), max(c.occurredAt))
			from FundContribution c
			where c.contributorId in :contributorIds and c.deletedAt is null
			group by c.contributorId""")
	List<EntrySums> sumsByContributors(@Param("contributorIds") Collection<UUID> contributorIds);

	/** Biggest givers first. The Pageable only carries the LIMIT (top 5). */
	@Query("""
			select new com.sm.spendly.fund.repository.ContributorTotal(c.contributorId, sum(c.amount))
			from FundContribution c
			where c.fundId = :fundId and c.deletedAt is null
			group by c.contributorId
			order by sum(c.amount) desc, c.contributorId""")
	List<ContributorTotal> topContributors(@Param("fundId") UUID fundId, Pageable limit);

	@Query("select max(c.amount) from FundContribution c where c.fundId = :fundId and c.deletedAt is null")
	BigDecimal largest(@Param("fundId") UUID fundId);

	/**
	 * Removes a contributor's soft-deleted contributions for good, so the contributor row
	 * can go. Live ones were checked first (there are none).
	 */
	@Modifying(flushAutomatically = true)
	@Query("delete from FundContribution c where c.contributorId = :contributorId and c.deletedAt is not null")
	int purgeDeletedOf(@Param("contributorId") UUID contributorId);

}
