package com.sm.spendly.transaction.service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.sm.spendly.account.service.AccountService;
import com.sm.spendly.category.service.CategoryService;
import com.sm.spendly.common.exception.BadRequestException;
import com.sm.spendly.common.exception.BusinessRuleException;
import com.sm.spendly.common.exception.ConflictException;
import com.sm.spendly.common.exception.ErrorCode;
import com.sm.spendly.common.exception.NotFoundException;
import com.sm.spendly.common.persistence.ConstraintNames;
import com.sm.spendly.common.web.CursorPage;
import com.sm.spendly.transaction.dto.CategoryTotal;
import com.sm.spendly.transaction.dto.CreateTransactionRequest;
import com.sm.spendly.transaction.dto.KindTotal;
import com.sm.spendly.transaction.dto.TransactionFilter;
import com.sm.spendly.transaction.dto.TransactionResponse;
import com.sm.spendly.transaction.dto.TrendTotal;
import com.sm.spendly.transaction.dto.UpdateTransactionRequest;
import com.sm.spendly.transaction.entity.Transaction;
import com.sm.spendly.transaction.entity.TransactionKind;
import com.sm.spendly.transaction.mapper.TransactionMapper;
import com.sm.spendly.transaction.repository.TransactionRepository;
import com.sm.spendly.transaction.repository.TransactionSpecs;
import com.sm.spendly.user.service.UserService;

/**
 * The ledger: create, edit, delete, restore and list money movements.
 *
 * <p>The one rule every write follows: <b>the transaction row and the balances it moves
 * change in the same database transaction</b>. Each write method is one
 * {@code @Transactional}; AccountService.applyBalanceChanges joins it. If anything fails,
 * the row and every balance roll back together.
 *
 * <p>Order inside a write: change the row first, then apply balance deltas.
 * adjustBalance (inside applyBalanceChanges) first flushes pending changes, then clears the
 * persistence context, which detaches our Transaction object. That's fine: it only has
 * plain columns, so mapping it to the response afterwards reads no database.
 */
@Service
public class TransactionService {

	private static final Logger log = LoggerFactory.getLogger(TransactionService.class);

	static final Instant EARLIEST = Instant.parse("2000-01-01T00:00:00Z");

	/** Small clock differences and time zones ahead of UTC; real "future" items are recurring (later). */
	static final Duration MAX_AHEAD = Duration.ofDays(1);

	private static final String IDEMPOTENCY_INDEX = "transactions_user_idempotency_key";

	private static final Sort NEWEST_FIRST = Sort.by(Sort.Order.desc("occurredAt"), Sort.Order.desc("id"));

	private final TransactionRepository repository;

	private final TransactionMapper mapper;

	private final AccountService accountService;

	private final CategoryService categoryService;

	private final UserService userService;

	public TransactionService(TransactionRepository repository, TransactionMapper mapper, AccountService accountService,
			CategoryService categoryService, UserService userService) {
		this.repository = repository;
		this.mapper = mapper;
		this.accountService = accountService;
		this.categoryService = categoryService;
		this.userService = userService;
	}

	// -------------------------------------------------------------------- create

	/**
	 * Records a movement once, however many times the app retries the same request.
	 *
	 * <ol>
	 * <li>Same Idempotency-Key seen before: same body → return that row (no second post);
	 * different body → 422.</li>
	 * <li>Check the shape for the kind, the accounts and the category.</li>
	 * <li>Insert, flushing now so a racing duplicate key fails here (409), not at commit.</li>
	 * <li>Move the balances.</li>
	 * </ol>
	 */
	@Transactional
	public TransactionResponse create(UUID userId, String idempotencyKey, CreateTransactionRequest request) {
		String requestHash = IdempotencyHash.of(request);
		var earlier = repository.findByUserIdAndIdempotencyKey(userId, idempotencyKey);
		if (earlier.isPresent()) {
			if (!earlier.get().getRequestHash().equals(requestHash)) {
				throw new BusinessRuleException(ErrorCode.IDEMPOTENCY_KEY_REUSED,
						"This Idempotency-Key was already used for a different transaction. Use a new key.");
			}
			log.info("Transaction create replayed userId={} transactionId={}", userId, earlier.get().getId());
			return mapper.toResponse(earlier.get());
		}

		TransactionKind kind = request.kind();
		requireShape(kind, request.accountId(), request.destinationAccountId(), request.categoryId());
		Instant occurredAt = checkedOccurredAt(request.occurredAt() != null ? request.occurredAt() : Instant.now());

		accountService.requireActiveAccount(userId, request.accountId());
		if (kind == TransactionKind.TRANSFER) {
			accountService.requireActiveAccount(userId, request.destinationAccountId());
		}
		else {
			categoryService.requireActiveCategory(userId, request.categoryId(), kind.categoryKind());
		}

		Transaction transaction = new Transaction(userId, kind, request.amount(), request.accountId(),
				request.destinationAccountId(), request.categoryId(), occurredAt, request.note(), idempotencyKey,
				requestHash);
		try {
			transaction = repository.saveAndFlush(transaction);
		}
		catch (DataIntegrityViolationException ex) {
			if (IDEMPOTENCY_INDEX.equals(ConstraintNames.of(ex))) {
				// Another request with this key inserted first and is still running (or
				// just committed). Its result is the one that counts; the app retries.
				log.warn("Idempotency race caught by unique index userId={}", userId);
				throw new ConflictException(ErrorCode.IDEMPOTENCY_REQUEST_IN_PROGRESS,
						"The same request is still being processed. Retry in a moment.");
			}
			throw ex;
		}

		accountService.applyBalanceChanges(userId, effectsOf(transaction));
		log.info("Transaction created userId={} transactionId={} kind={}", userId, transaction.getId(), kind);
		return mapper.toResponse(transaction);
	}

	// --------------------------------------------------------------------- reads

	@Transactional(readOnly = true)
	public TransactionResponse get(UUID userId, UUID transactionId) {
		Transaction transaction = repository.findByIdAndUserId(transactionId, userId)
			.filter(found -> !found.isDeleted())
			.orElseThrow(TransactionService::notFound);
		return mapper.toResponse(transaction);
	}

	/**
	 * Newest first, filtered, one page at a time. The WHERE clause is assembled from the
	 * filters that are present (TransactionSpecs). We ask for limit + 1 rows: if the extra
	 * one comes back there is a next page, and no COUNT(*) query is needed.
	 */
	@Transactional(readOnly = true)
	public CursorPage<TransactionResponse> list(UUID userId, TransactionFilter filter) {
		List<Specification<Transaction>> where = new ArrayList<>();
		where.add(TransactionSpecs.ownedBy(userId));
		where.add(TransactionSpecs.notDeleted());

		if (filter.from() != null && filter.to() != null && filter.from().isAfter(filter.to())) {
			throw new BadRequestException(ErrorCode.INVALID_PARAMETER, "'from' must not be after 'to'.");
		}
		if (filter.from() != null || filter.to() != null) {
			// "December 1" means midnight to midnight where the user lives, not in UTC.
			ZoneId zone = userZone(userId);
			if (filter.from() != null) {
				where.add(TransactionSpecs.occurredFrom(filter.from().atStartOfDay(zone).toInstant()));
			}
			if (filter.to() != null) {
				where.add(TransactionSpecs.occurredBefore(filter.to().plusDays(1).atStartOfDay(zone).toInstant()));
			}
		}
		if (filter.accountId() != null) {
			where.add(TransactionSpecs.touchesAccount(filter.accountId()));
		}
		if (filter.categoryId() != null) {
			where.add(TransactionSpecs.inCategory(filter.categoryId()));
		}
		if (filter.kind() != null) {
			where.add(TransactionSpecs.ofKind(filter.kind()));
		}
		if (filter.q() != null && !filter.q().isBlank()) {
			where.add(TransactionSpecs.noteContains(filter.q().strip()));
		}
		if (filter.cursor() != null) {
			TransactionCursor cursor = TransactionCursor.decode(filter.cursor());
			where.add(TransactionSpecs.after(cursor.occurredAt(), cursor.id()));
		}

		int limit = filter.limit();
		List<Transaction> rows = repository.<Transaction, List<Transaction>>findBy(Specification.allOf(where),
				query -> query.sortBy(NEWEST_FIRST).limit(limit + 1).all());

		String nextCursor = null;
		if (rows.size() > limit) {
			rows = rows.subList(0, limit);
			Transaction last = rows.get(limit - 1);
			nextCursor = new TransactionCursor(last.getOccurredAt(), last.getId()).encode();
		}
		return new CursorPage<>(mapper.toResponses(rows), nextCursor);
	}

	// ------------------------------------------------------------------ reports
	// Read-only aggregates for the report feature, which must not use this repository itself.
	// All of them count only TransactionKind.REPORTABLE (income and expense).

	/** INCOME and EXPENSE totals in [from, to). Both keys are always present (0 when none). */
	@Transactional(readOnly = true)
	public Map<TransactionKind, BigDecimal> reportTotals(UUID userId, Instant from, Instant to) {
		Map<TransactionKind, BigDecimal> totals = new EnumMap<>(TransactionKind.class);
		TransactionKind.REPORTABLE.forEach(kind -> totals.put(kind, BigDecimal.ZERO));
		for (KindTotal row : repository.totalsByKind(userId, TransactionKind.REPORTABLE, from, to)) {
			totals.put(row.kind(), row.total());
		}
		return totals;
	}

	/** Totals per category and kind in [from, to), largest first. */
	@Transactional(readOnly = true)
	public List<CategoryTotal> reportByCategory(UUID userId, Instant from, Instant to) {
		return repository.totalsByCategory(userId, TransactionKind.REPORTABLE, from, to);
	}

	/**
	 * Totals per bucket and kind; buckets are days or months in {@code zone}. Only buckets
	 * with transactions are returned; the caller fills the gaps.
	 */
	@Transactional(readOnly = true)
	public List<TrendTotal> reportTrend(UUID userId, Instant from, Instant to, boolean monthly, ZoneId zone) {
		List<String> kinds = TransactionKind.REPORTABLE.stream().map(Enum::name).toList();
		return repository.trend(userId, kinds, from, to, monthly ? "month" : "day", zone.getId()).stream()
			.map(row -> new TrendTotal(row.getBucket(), TransactionKind.valueOf(row.getKind()), row.getTotal()))
			.toList();
	}

	// --------------------------------------------------------------------- edit

	/**
	 * Applies the sent fields, then moves balances by (new effect - old effect). Changing
	 * the amount 250 → 300 on an expense moves the account by -50; moving it from Cash to
	 * HDFC gives Cash +250 and HDFC -250.
	 *
	 * <p>The row is locked first (findForUpdate), so two edits of the same transaction run
	 * one after the other, each seeing the other's result.
	 */
	@Transactional
	public TransactionResponse update(UUID userId, UUID transactionId, UpdateTransactionRequest request) {
		Transaction transaction = repository.findForUpdate(transactionId, userId)
			.filter(found -> !found.isDeleted())
			.orElseThrow(TransactionService::notFound);
		SortedMap<UUID, BigDecimal> before = effectsOf(transaction);
		TransactionKind kind = transaction.getKind();

		// A newly chosen account or category must be active; the ones already on the
		// transaction may be archived (fixing an old transaction must still work).
		if (request.accountId() != null && !request.accountId().equals(transaction.getAccountId())) {
			accountService.requireActiveAccount(userId, request.accountId());
			transaction.moveToAccount(request.accountId());
		}
		if (request.destinationAccountId() != null) {
			if (kind != TransactionKind.TRANSFER) {
				throw new BusinessRuleException(ErrorCode.TRANSFER_FIELDS_INVALID,
						"Only transfers have a destination account.");
			}
			if (!request.destinationAccountId().equals(transaction.getDestinationAccountId())) {
				accountService.requireActiveAccount(userId, request.destinationAccountId());
				transaction.moveToDestination(request.destinationAccountId());
			}
		}
		if (request.categoryId() != null) {
			if (kind == TransactionKind.TRANSFER) {
				throw new BusinessRuleException(ErrorCode.TRANSFER_FIELDS_INVALID, "A transfer has no category.");
			}
			if (!request.categoryId().equals(transaction.getCategoryId())) {
				categoryService.requireActiveCategory(userId, request.categoryId(), kind.categoryKind());
				transaction.changeCategory(request.categoryId());
			}
		}
		if (kind == TransactionKind.TRANSFER
				&& transaction.getAccountId().equals(transaction.getDestinationAccountId())) {
			throw sameAccount();
		}
		if (request.amount() != null) {
			transaction.changeAmount(request.amount());
		}
		if (request.occurredAt() != null) {
			transaction.changeOccurredAt(checkedOccurredAt(request.occurredAt()));
		}
		if (request.note() != null) {
			transaction.changeNote(request.note().isEmpty() ? null : request.note());
		}

		// Write the row now (also sets updatedAt), then the balances.
		repository.flush();
		SortedMap<UUID, BigDecimal> change = BalanceEffects.difference(before, effectsOf(transaction));
		if (!change.isEmpty()) {
			accountService.applyBalanceChanges(userId, change);
		}
		log.info("Transaction updated userId={} transactionId={}", userId, transactionId);
		return mapper.toResponse(transaction);
	}

	// ----------------------------------------------------------- delete / undo

	/**
	 * Soft delete: the row stays (so undo can bring it back) but stops counting: its
	 * effect on balances is reversed and lists and reports skip it. Deleting twice is a
	 * no-op, so a retried delete can't reverse twice (the row lock makes that hold under
	 * concurrency too).
	 */
	@Transactional
	public void delete(UUID userId, UUID transactionId) {
		Transaction transaction = repository.findForUpdate(transactionId, userId)
			.orElseThrow(TransactionService::notFound);
		if (transaction.isDeleted()) {
			return;
		}
		transaction.markDeleted(Instant.now());
		repository.flush();
		accountService.applyBalanceChanges(userId, BalanceEffects.negate(effectsOf(transaction)));
		log.info("Transaction deleted userId={} transactionId={}", userId, transactionId);
	}

	/**
	 * Undo of a delete: the effect is applied again. Works even if its account or category
	 * was archived since; undo must not fail.
	 */
	@Transactional
	public TransactionResponse restore(UUID userId, UUID transactionId) {
		Transaction transaction = repository.findForUpdate(transactionId, userId)
			.orElseThrow(TransactionService::notFound);
		if (!transaction.isDeleted()) {
			return mapper.toResponse(transaction);
		}
		transaction.restore();
		repository.flush();
		accountService.applyBalanceChanges(userId, effectsOf(transaction));
		log.info("Transaction restored userId={} transactionId={}", userId, transactionId);
		return mapper.toResponse(transaction);
	}

	// ------------------------------------------------------------------- helpers

	private static SortedMap<UUID, BigDecimal> effectsOf(Transaction transaction) {
		return BalanceEffects.of(transaction.getKind(), transaction.getAmount(), transaction.getAccountId(),
				transaction.getDestinationAccountId());
	}

	/** The fields each kind needs (the DB's transactions_shape CHECK says the same). */
	private static void requireShape(TransactionKind kind, UUID accountId, UUID destinationAccountId,
			UUID categoryId) {
		if (kind == TransactionKind.TRANSFER) {
			if (destinationAccountId == null) {
				throw new BusinessRuleException(ErrorCode.TRANSFER_FIELDS_INVALID,
						"A transfer needs a destination account.");
			}
			if (categoryId != null) {
				throw new BusinessRuleException(ErrorCode.TRANSFER_FIELDS_INVALID, "A transfer has no category.");
			}
			if (destinationAccountId.equals(accountId)) {
				throw sameAccount();
			}
		}
		else {
			if (destinationAccountId != null) {
				throw new BusinessRuleException(ErrorCode.TRANSFER_FIELDS_INVALID,
						"Only transfers have a destination account.");
			}
			if (categoryId == null) {
				throw new BusinessRuleException(ErrorCode.CATEGORY_REQUIRED,
						"Pick a category for this " + kind.name().toLowerCase() + ".");
			}
		}
	}

	/**
	 * Bounds the date and cuts it to microseconds, the precision Postgres stores. Without
	 * that, the value in memory (nanoseconds) would differ from the stored one and the list
	 * cursor built from it would not match exactly.
	 */
	private static Instant checkedOccurredAt(Instant occurredAt) {
		if (occurredAt.isBefore(EARLIEST) || occurredAt.isAfter(Instant.now().plus(MAX_AHEAD))) {
			throw new BadRequestException(ErrorCode.VALIDATION_FAILED,
					"occurredAt must be between 2000-01-01 and 1 day from now.");
		}
		return occurredAt.truncatedTo(ChronoUnit.MICROS);
	}

	private ZoneId userZone(UUID userId) {
		String timezone = userService.getById(userId).timezone();
		return timezone != null ? ZoneId.of(timezone) : ZoneId.of("UTC");
	}

	private static BusinessRuleException sameAccount() {
		return new BusinessRuleException(ErrorCode.TRANSFER_SAME_ACCOUNT,
				"A transfer needs two different accounts.");
	}

	private static NotFoundException notFound() {
		return new NotFoundException(ErrorCode.TRANSACTION_NOT_FOUND, "Transaction not found.");
	}

}
