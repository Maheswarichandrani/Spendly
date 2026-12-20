package com.sm.spendly.fund.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.sm.spendly.common.exception.BusinessRuleException;
import com.sm.spendly.common.exception.ErrorCode;
import com.sm.spendly.common.exception.NotFoundException;
import com.sm.spendly.common.money.Money;
import com.sm.spendly.common.web.CursorPage;
import com.sm.spendly.common.web.InstantIdCursor;
import com.sm.spendly.fund.dto.CreateFundRequest;
import com.sm.spendly.fund.dto.FundResponse;
import com.sm.spendly.fund.dto.FundSummaryResponse;
import com.sm.spendly.fund.dto.FundSummaryResponse.ReasonTotal;
import com.sm.spendly.fund.dto.FundSummaryResponse.TopContributor;
import com.sm.spendly.fund.dto.UpdateFundRequest;
import com.sm.spendly.fund.entity.Fund;
import com.sm.spendly.fund.entity.FundContributor;
import com.sm.spendly.fund.entity.FundStatus;
import com.sm.spendly.fund.mapper.FundMapper;
import com.sm.spendly.fund.repository.EntrySums;
import com.sm.spendly.fund.repository.FundContributionRepository;
import com.sm.spendly.fund.repository.FundContributorRepository;
import com.sm.spendly.fund.repository.FundRepository;
import com.sm.spendly.fund.repository.FundSpecs;
import com.sm.spendly.fund.repository.FundSpendRepository;
import com.sm.spendly.fund.repository.GroupCount;

/**
 * Funds: create (idempotent by the app's id), list, edit, close/reopen, delete/restore,
 * summary. Also the gate the contributor and entry services use: {@link #requireFund} and
 * {@link #requireOpen}.
 *
 * <p>Totals are never stored. Every response sums the live entries in the database. For a
 * list page that is one grouped query per table for all funds on the page, not one per fund.
 */
@Service
public class FundService {

	private static final Logger log = LoggerFactory.getLogger(FundService.class);

	/** Open + closed, not deleted. */
	static final int MAX_FUNDS = 100;

	private static final Sort NEWEST_FIRST = Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"));

	private final FundRepository repository;

	private final FundContributorRepository contributorRepository;

	private final FundContributionRepository contributionRepository;

	private final FundSpendRepository spendRepository;

	private final FundMapper mapper;

	public FundService(FundRepository repository, FundContributorRepository contributorRepository,
			FundContributionRepository contributionRepository, FundSpendRepository spendRepository,
			FundMapper mapper) {
		this.repository = repository;
		this.contributorRepository = contributorRepository;
		this.contributionRepository = contributionRepository;
		this.spendRepository = spendRepository;
		this.mapper = mapper;
	}

	// -------------------------------------------------------------------- create

	/**
	 * <ol>
	 * <li>Id already stored? Another user's → 409 ID_CONFLICT. Ours with the same content →
	 * replay (200). Ours with different content → 422.</li>
	 * <li>Limit, then insert. Fund starts OPEN.</li>
	 * </ol>
	 */
	@Transactional
	public CreateResult<FundResponse> create(UUID userId, CreateFundRequest request) {
		var existing = repository.findById(request.id());
		if (existing.isPresent()) {
			Fund fund = existing.get();
			if (!fund.getUserId().equals(userId)) {
				log.warn("Fund create id conflict userId={} fundId={}", userId, request.id());
				throw FundRules.idConflict();
			}
			if (!sameContent(fund, request)) {
				throw FundRules.idReused();
			}
			log.info("Fund create replayed userId={} fundId={}", userId, fund.getId());
			return CreateResult.replayed(toResponse(fund));
		}

		if (repository.countByUserIdAndDeletedAtIsNull(userId) >= MAX_FUNDS) {
			throw limitReached();
		}
		Fund fund = FundRules.insert(repository,
				new Fund(request.id(), userId, request.name(), request.target(), request.note()), "funds");
		log.info("Fund created userId={} fundId={}", userId, fund.getId());
		return CreateResult.created(toResponse(fund));
	}

	private static boolean sameContent(Fund fund, CreateFundRequest request) {
		return fund.getName().equals(request.name()) && FundRules.sameAmount(fund.getTarget(), request.target())
				&& FundRules.same(fund.getNote(), request.note());
	}

	// --------------------------------------------------------------------- reads

	@Transactional(readOnly = true)
	public FundResponse get(UUID userId, UUID fundId) {
		return toResponse(requireFund(userId, fundId));
	}

	/** Newest created first; same limit + 1 and cursor approach as transactions (note 011). */
	@Transactional(readOnly = true)
	public CursorPage<FundResponse> list(UUID userId, FundStatus status, int limit, String cursor) {
		List<Specification<Fund>> where = new ArrayList<>();
		where.add(FundSpecs.equal("userId", userId));
		where.add(FundSpecs.isNull("deletedAt"));
		if (status != null) {
			where.add(FundSpecs.equal("status", status));
		}
		if (cursor != null) {
			where.add(FundSpecs.after("createdAt", InstantIdCursor.decode(cursor), true));
		}
		List<Fund> rows = repository.<Fund, List<Fund>>findBy(Specification.allOf(where),
				query -> query.sortBy(NEWEST_FIRST).limit(limit + 1).all());
		return FundRules.page(rows, limit, Fund::getCreatedAt, this::toResponses);
	}

	/**
	 * Everything the overview screen shows. Each number is one aggregate query; nothing is
	 * summed in Java except the final divisions.
	 */
	@Transactional(readOnly = true)
	public FundSummaryResponse summary(UUID userId, UUID fundId) {
		Fund fund = requireFund(userId, fundId);
		List<UUID> ids = List.of(fundId);
		EntrySums contributions = first(contributionRepository.sumsByFunds(ids));
		EntrySums spends = first(spendRepository.sumsByFunds(ids));
		BigDecimal collected = total(contributions);
		BigDecimal spent = total(spends);

		BigDecimal targetProgress = fund.getTarget() == null ? null
				: Money.forDisplay(collected.divide(fund.getTarget(), 4, RoundingMode.HALF_UP));

		var top = contributionRepository.topContributors(fundId, PageRequest.of(0, 5));
		Map<UUID, FundContributor> people = contributorRepository
			.findByIdIn(top.stream().map(row -> row.contributorId()).toList()).stream()
			.collect(Collectors.toMap(FundContributor::getId, Function.identity()));
		List<TopContributor> topContributors = top.stream().map(row -> {
			FundContributor person = people.get(row.contributorId());
			return new TopContributor(row.contributorId(), person.getName(), person.getPhone(),
					Money.forDisplay(row.total()));
		}).toList();

		// spent > 0 whenever there is a reason row, so the division is safe.
		List<ReasonTotal> byReason = spendRepository.totalsByReason(fundId).stream()
			.map(row -> new ReasonTotal(row.getReason(), Money.forDisplay(row.getTotal()),
					Money.forDisplay(row.getTotal().divide(spent, 4, RoundingMode.HALF_UP))))
			.toList();

		return new FundSummaryResponse(fundId, Money.forDisplay(collected), Money.forDisplay(spent),
				Money.forDisplay(collected.subtract(spent)), Money.forDisplay(fund.getTarget()), targetProgress,
				contributorRepository.countByFundId(fundId), contributions == null ? 0 : contributions.count(),
				Money.forDisplay(contributionRepository.largest(fundId)), topContributors, byReason);
	}

	// --------------------------------------------------------------------- edit

	@Transactional
	public FundResponse update(UUID userId, UUID fundId, UpdateFundRequest request) {
		Fund fund = requireOpen(requireFund(userId, fundId));
		if (Boolean.TRUE.equals(request.clearTarget()) && request.target() != null) {
			throw new BusinessRuleException(ErrorCode.BUSINESS_RULE_VIOLATION,
					"Send either target or clearTarget, not both.");
		}
		if (request.name() != null) {
			fund.rename(request.name());
		}
		if (request.target() != null) {
			fund.changeTarget(request.target());
		}
		if (Boolean.TRUE.equals(request.clearTarget())) {
			fund.changeTarget(null);
		}
		if (request.note() != null) {
			fund.changeNote(request.note().isEmpty() ? null : request.note());
		}
		// Write now so updatedAt in the response is the stored one.
		repository.flush();
		log.info("Fund updated userId={} fundId={}", userId, fundId);
		return toResponse(fund);
	}

	/** Closing twice is fine: the state is already what was asked for. */
	@Transactional
	public FundResponse close(UUID userId, UUID fundId) {
		Fund fund = requireFund(userId, fundId);
		if (!fund.isClosed()) {
			fund.close();
			repository.flush();
			log.info("Fund closed userId={} fundId={}", userId, fundId);
		}
		return toResponse(fund);
	}

	@Transactional
	public FundResponse reopen(UUID userId, UUID fundId) {
		Fund fund = requireFund(userId, fundId);
		if (fund.isClosed()) {
			fund.reopen();
			repository.flush();
			log.info("Fund reopened userId={} fundId={}", userId, fundId);
		}
		return toResponse(fund);
	}

	// ----------------------------------------------------------- delete / undo

	/** Soft delete; the entries stay, so restore brings every total back. Twice = no-op. */
	@Transactional
	public void delete(UUID userId, UUID fundId) {
		Fund fund = repository.findByIdAndUserId(fundId, userId).orElseThrow(FundService::notFound);
		if (fund.isDeleted()) {
			return;
		}
		fund.markDeleted(Instant.now());
		log.info("Fund deleted userId={} fundId={}", userId, fundId);
	}

	@Transactional
	public FundResponse restore(UUID userId, UUID fundId) {
		Fund fund = repository.findByIdAndUserId(fundId, userId).orElseThrow(FundService::notFound);
		if (fund.isDeleted()) {
			if (repository.countByUserIdAndDeletedAtIsNull(userId) >= MAX_FUNDS) {
				throw limitReached();
			}
			fund.restore();
			repository.flush();
			log.info("Fund restored userId={} fundId={}", userId, fundId);
		}
		return toResponse(fund);
	}

	// ------------------------------------------------- used by sibling services

	/**
	 * A live fund of this user, or 404. Another user's fund and a deleted fund look the
	 * same: not found. Joins the caller's transaction (no annotation needed: it never runs
	 * on its own).
	 */
	public Fund requireFund(UUID userId, UUID fundId) {
		return repository.findByIdAndUserIdAndDeletedAtIsNull(fundId, userId).orElseThrow(FundService::notFound);
	}

	/** Closed funds are read-only. */
	public static Fund requireOpen(Fund fund) {
		if (fund.isClosed()) {
			throw new BusinessRuleException(ErrorCode.FUND_CLOSED, "This fund is closed. Reopen it to make changes.");
		}
		return fund;
	}

	// ------------------------------------------------------------------- helpers

	private FundResponse toResponse(Fund fund) {
		return toResponses(List.of(fund)).get(0);
	}

	/**
	 * Three grouped queries for the whole page (contributions, spends, contributor counts),
	 * then a lookup per fund in memory. A fund with no rows simply has no entry: 0 / null.
	 */
	private List<FundResponse> toResponses(List<Fund> funds) {
		if (funds.isEmpty()) {
			return List.of();
		}
		List<UUID> ids = funds.stream().map(Fund::getId).toList();
		Map<UUID, EntrySums> in = byGroup(contributionRepository.sumsByFunds(ids));
		Map<UUID, EntrySums> out = byGroup(spendRepository.sumsByFunds(ids));
		Map<UUID, Long> people = contributorRepository.countByFunds(ids).stream()
			.collect(Collectors.toMap(GroupCount::groupId, GroupCount::count));
		log.debug("Fund totals loaded fundCount={}", ids.size());

		return funds.stream().map(fund -> {
			EntrySums collected = in.get(fund.getId());
			EntrySums spent = out.get(fund.getId());
			return mapper.toResponse(fund, total(collected), total(spent), people.getOrDefault(fund.getId(), 0L),
					latest(collected, spent));
		}).toList();
	}

	private static Map<UUID, EntrySums> byGroup(List<EntrySums> rows) {
		return rows.stream().collect(Collectors.toMap(EntrySums::groupId, Function.identity()));
	}

	private static EntrySums first(List<EntrySums> rows) {
		return rows.isEmpty() ? null : rows.get(0);
	}

	private static BigDecimal total(EntrySums sums) {
		return sums == null ? BigDecimal.ZERO : sums.total();
	}

	private static Instant latest(EntrySums a, EntrySums b) {
		Instant x = a == null ? null : a.lastAt();
		Instant y = b == null ? null : b.lastAt();
		if (x == null) {
			return y;
		}
		if (y == null) {
			return x;
		}
		return x.isAfter(y) ? x : y;
	}

	private static BusinessRuleException limitReached() {
		return new BusinessRuleException(ErrorCode.FUND_LIMIT_REACHED,
				"You can have at most " + MAX_FUNDS + " funds. Delete one first.");
	}

	static NotFoundException notFound() {
		return new NotFoundException(ErrorCode.FUND_NOT_FOUND, "Fund not found.");
	}

}
