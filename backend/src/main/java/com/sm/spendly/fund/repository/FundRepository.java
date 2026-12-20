package com.sm.spendly.fund.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import com.sm.spendly.fund.entity.Fund;

/** Every method takes the userId (ownership, AGENTS.md section 5). */
public interface FundRepository extends JpaRepository<Fund, UUID>, JpaSpecificationExecutor<Fund> {

	/** A live fund of this user. The gate every fund and child endpoint goes through. */
	Optional<Fund> findByIdAndUserIdAndDeletedAtIsNull(UUID id, UUID userId);

	/** Deleted or not: only restore needs to see deleted funds. */
	Optional<Fund> findByIdAndUserId(UUID id, UUID userId);

	long countByUserIdAndDeletedAtIsNull(UUID userId);

}
