package com.sm.spendly.transaction.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.sm.spendly.transaction.entity.Transaction;

/**
 * Every method takes the userId (ownership, AGENTS.md section 5).
 *
 * <p>JpaSpecificationExecutor adds findBy(Specification, ...) for the filtered list, whose
 * WHERE clause is built at runtime from the filters the app sent (TransactionSpecs).
 */
public interface TransactionRepository extends JpaRepository<Transaction, UUID>, JpaSpecificationExecutor<Transaction> {

	/** Plain read, deleted or not. The service decides what a deleted row means. */
	Optional<Transaction> findByIdAndUserId(UUID id, UUID userId);

	/**
	 * Same row, locked: {@code SELECT ... FOR UPDATE}. Used by edit, delete and restore,
	 * which change balances based on the row's current values. A second request on the same
	 * transaction waits here until the first commits, then reads the fresh row, so a
	 * reversal can never be applied twice.
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select t from Transaction t where t.id = :id and t.userId = :userId")
	Optional<Transaction> findForUpdate(@Param("id") UUID id, @Param("userId") UUID userId);

	/** For idempotent create: the row an earlier request with this key made, if any. */
	Optional<Transaction> findByUserIdAndIdempotencyKey(UUID userId, String idempotencyKey);

	/**
	 * Moves every transaction (deleted ones too) from one category to another, in one SQL
	 * statement. Used when a category is deleted with a replacement. Balances don't change:
	 * only the label does.
	 */
	@Modifying(flushAutomatically = true)
	@Query("""
			update Transaction t set t.categoryId = :newCategoryId, t.updatedAt = :now
			where t.userId = :userId and t.categoryId = :oldCategoryId""")
	int reassignCategory(@Param("userId") UUID userId, @Param("oldCategoryId") UUID oldCategoryId,
			@Param("newCategoryId") UUID newCategoryId, @Param("now") Instant now);

}
