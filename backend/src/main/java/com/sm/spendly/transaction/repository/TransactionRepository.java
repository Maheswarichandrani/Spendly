package com.sm.spendly.transaction.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.sm.spendly.transaction.dto.CategoryTotal;
import com.sm.spendly.transaction.dto.KindTotal;
import com.sm.spendly.transaction.entity.Transaction;
import com.sm.spendly.transaction.entity.TransactionKind;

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


	// ------------------------------------------------------------------ reports
	// Every report query has the same WHERE: this user, live rows, the reportable kinds
	// (INCOME, EXPENSE; never transfers), occurred_at in [from, to). The database adds the
	// numbers; no rows are loaded into Java (AGENTS.md section 9). The range uses the index
	// (user_id, occurred_at DESC, id DESC) WHERE deleted_at IS NULL.

	/** Total per kind. A kind with no rows is simply missing from the result. */
	@Query("""
			select new com.sm.spendly.transaction.dto.KindTotal(t.kind, sum(t.amount))
			from Transaction t
			where t.userId = :userId and t.deletedAt is null and t.kind in :kinds
			  and t.occurredAt >= :from and t.occurredAt < :to
			group by t.kind""")
	List<KindTotal> totalsByKind(@Param("userId") UUID userId, @Param("kinds") Collection<TransactionKind> kinds,
			@Param("from") Instant from, @Param("to") Instant to);

	/** Total per (kind, category), largest first. */
	@Query("""
			select new com.sm.spendly.transaction.dto.CategoryTotal(t.kind, t.categoryId, sum(t.amount))
			from Transaction t
			where t.userId = :userId and t.deletedAt is null and t.kind in :kinds
			  and t.occurredAt >= :from and t.occurredAt < :to
			group by t.kind, t.categoryId
			order by sum(t.amount) desc""")
	List<CategoryTotal> totalsByCategory(@Param("userId") UUID userId,
			@Param("kinds") Collection<TransactionKind> kinds, @Param("from") Instant from, @Param("to") Instant to);

	/**
	 * Totals per day or month <b>in the user's timezone</b>, per kind. Native SQL because JPQL
	 * has no "convert to this time zone, then cut to the day": Postgres does it with
	 * {@code occurred_at AT TIME ZONE 'Asia/Kolkata'} (timestamptz -> local timestamp) and
	 * {@code date_trunc('day' | 'month', ...)}. Column names here are the table's, not Java's.
	 *
	 * @param unit "day" or "month"
	 * @param kinds kind names, e.g. ["INCOME", "EXPENSE"] (native queries bind plain values)
	 */
	@Query(nativeQuery = true, value = """
			select cast(date_trunc(:unit, t.occurred_at at time zone :zone) as date) as bucket,
			       t.kind as kind,
			       sum(t.amount) as total
			from transactions t
			where t.user_id = :userId and t.deleted_at is null and t.kind in (:kinds)
			  and t.occurred_at >= :from and t.occurred_at < :to
			group by 1, 2""")
	List<TrendRow> trend(@Param("userId") UUID userId, @Param("kinds") Collection<String> kinds,
			@Param("from") Instant from, @Param("to") Instant to, @Param("unit") String unit,
			@Param("zone") String zone);

	/**
	 * Interface projection for the native trend query: Spring Data implements it at runtime,
	 * each getter reading the result column of the same name (bucket, kind, total).
	 */
	interface TrendRow {

		LocalDate getBucket();

		String getKind();

		BigDecimal getTotal();

	}

}
