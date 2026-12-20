package com.sm.spendly.fund.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.sm.spendly.fund.entity.FundContributor;

public interface FundContributorRepository
		extends JpaRepository<FundContributor, UUID>, JpaSpecificationExecutor<FundContributor> {

	/** Scoped by user AND fund: a contributor of another fund is "not found" here. */
	Optional<FundContributor> findByIdAndFundIdAndUserId(UUID id, UUID fundId, UUID userId);

	/** Same, locked (SELECT ... FOR UPDATE), for remove: see FundContributorService.remove. */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select c from FundContributor c where c.id = :id and c.fundId = :fundId and c.userId = :userId")
	Optional<FundContributor> findForUpdate(@Param("id") UUID id, @Param("fundId") UUID fundId,
			@Param("userId") UUID userId);

	boolean existsByFundIdAndPhone(UUID fundId, String phone);

	long countByFundId(UUID fundId);

	List<FundContributor> findByIdIn(Collection<UUID> ids);

	/** Contributors per fund for one page of funds: one query, not one per fund. */
	@Query("""
			select new com.sm.spendly.fund.repository.GroupCount(c.fundId, count(c))
			from FundContributor c
			where c.fundId in :fundIds
			group by c.fundId""")
	List<GroupCount> countByFunds(@Param("fundIds") Collection<UUID> fundIds);

}
