package com.sm.spendly.fund.service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.sm.spendly.common.exception.BusinessRuleException;
import com.sm.spendly.common.exception.ErrorCode;
import com.sm.spendly.common.exception.NotFoundException;
import com.sm.spendly.common.persistence.ConstraintNames;
import com.sm.spendly.common.time.OccurredAtRules;
import com.sm.spendly.common.web.CursorPage;
import com.sm.spendly.common.web.InstantIdCursor;
import com.sm.spendly.fund.dto.ContributionResponse;
import com.sm.spendly.fund.dto.CreateContributionRequest;
import com.sm.spendly.fund.dto.CreateSpendRequest;
import com.sm.spendly.fund.dto.SpendResponse;
import com.sm.spendly.fund.dto.UpdateContributionRequest;
import com.sm.spendly.fund.dto.UpdateSpendRequest;
import com.sm.spendly.fund.entity.Fund;
import com.sm.spendly.fund.entity.FundContribution;
import com.sm.spendly.fund.entity.FundSpend;
import com.sm.spendly.fund.mapper.FundMapper;
import com.sm.spendly.fund.repository.FundContributionRepository;
import com.sm.spendly.fund.repository.FundContributorRepository;
import com.sm.spendly.fund.repository.FundSpecs;
import com.sm.spendly.fund.repository.FundSpendRepository;

/**
 * Money in (contributions) and money out (spends) of a fund. Both follow the same rules:
 * idempotent create by the app's id, edit, soft delete and restore, newest-first list.
 * None of it touches an account or a report: funds are their own ledger.
 */
@Service
public class FundEntryService {

	private static final Logger log = LoggerFactory.getLogger(FundEntryService.class);

	private static final String CONTRIBUTOR_FK = "fund_contributions_contributor_fk";

	private static final Sort NEWEST_FIRST = Sort.by(Sort.Order.desc("occurredAt"), Sort.Order.desc("id"));

	private final FundContributionRepository contributionRepository;

	private final FundSpendRepository spendRepository;

	private final FundContributorRepository contributorRepository;

	private final FundService fundService;

	private final FundMapper mapper;

	public FundEntryService(FundContributionRepository contributionRepository, FundSpendRepository spendRepository,
			FundContributorRepository contributorRepository, FundService fundService, FundMapper mapper) {
		this.contributionRepository = contributionRepository;
		this.spendRepository = spendRepository;
		this.contributorRepository = contributorRepository;
		this.fundService = fundService;
		this.mapper = mapper;
	}

	// ============================================================ contributions

	@Transactional(readOnly = true)
	public CursorPage<ContributionResponse> listContributions(UUID userId, UUID fundId, UUID contributorId,
			int limit, String cursor) {
		fundService.requireFund(userId, fundId);
		List<Specification<FundContribution>> where = new ArrayList<>();
		where.add(FundSpecs.equal("userId", userId));
		where.add(FundSpecs.equal("fundId", fundId));
		where.add(FundSpecs.isNull("deletedAt"));
		if (contributorId != null) {
			where.add(FundSpecs.equal("contributorId", contributorId));
		}
		if (cursor != null) {
			where.add(FundSpecs.after("occurredAt", InstantIdCursor.decode(cursor), true));
		}
		List<FundContribution> rows = contributionRepository.<FundContribution, List<FundContribution>>findBy(
				Specification.allOf(where), query -> query.sortBy(NEWEST_FIRST).limit(limit + 1).all());
		return FundRules.page(rows, limit, FundContribution::getOccurredAt, mapper::toContributionResponses);
	}

	@Transactional
	public CreateResult<ContributionResponse> addContribution(UUID userId, UUID fundId,
			CreateContributionRequest request) {
		Fund fund = fundService.requireFund(userId, fundId);

		var existing = contributionRepository.findById(request.id());
		if (existing.isPresent()) {
			FundContribution earlier = existing.get();
			if (!earlier.getUserId().equals(userId) || !earlier.getFundId().equals(fundId)) {
				log.warn("Contribution create id conflict userId={} contributionId={}", userId, request.id());
				throw FundRules.idConflict();
			}
			if (!earlier.getContributorId().equals(request.contributorId())
					|| !FundRules.sameAmount(earlier.getAmount(), request.amount())
					|| !earlier.getOccurredAt().equals(truncated(request.occurredAt()))
					|| !FundRules.same(earlier.getNote(), request.note())) {
				throw FundRules.idReused();
			}
			log.info("Contribution create replayed fundId={} contributionId={}", fundId, earlier.getId());
			return CreateResult.replayed(mapper.toResponse(earlier));
		}

		FundService.requireOpen(fund);
		FundRules.requireAmount(request.amount());
		Instant occurredAt = OccurredAtRules.checked(request.occurredAt());
		contributorRepository.findByIdAndFundIdAndUserId(request.contributorId(), fundId, userId)
			.orElseThrow(FundContributorService::notFound);
		requireRoomForEntry(fundId);

		FundContribution contribution;
		try {
			contribution = FundRules.insert(contributionRepository, new FundContribution(request.id(), userId,
					fundId, request.contributorId(), request.amount(), occurredAt, request.note()),
					"fund_contributions");
		}
		catch (DataIntegrityViolationException ex) {
			// The contributor was removed between our check and the insert.
			if (CONTRIBUTOR_FK.equals(ConstraintNames.of(ex))) {
				throw FundContributorService.notFound();
			}
			throw ex;
		}
		log.info("Contribution created fundId={} contributionId={}", fundId, contribution.getId());
		return CreateResult.created(mapper.toResponse(contribution));
	}

	@Transactional
	public ContributionResponse updateContribution(UUID userId, UUID fundId, UUID contributionId,
			UpdateContributionRequest request) {
		FundService.requireOpen(fundService.requireFund(userId, fundId));
		FundContribution contribution = liveContribution(userId, fundId, contributionId);
		if (request.amount() != null) {
			contribution.changeAmount(FundRules.requireAmount(request.amount()));
		}
		if (request.occurredAt() != null) {
			contribution.changeOccurredAt(OccurredAtRules.checked(request.occurredAt()));
		}
		if (request.note() != null) {
			contribution.changeNote(request.note().isEmpty() ? null : request.note());
		}
		contributionRepository.flush();
		log.info("Contribution updated fundId={} contributionId={}", fundId, contributionId);
		return mapper.toResponse(contribution);
	}

	/** Soft delete: it stops counting everywhere. Twice = no-op. */
	@Transactional
	public void deleteContribution(UUID userId, UUID fundId, UUID contributionId) {
		FundService.requireOpen(fundService.requireFund(userId, fundId));
		FundContribution contribution = contributionRepository.findByIdAndFundIdAndUserId(contributionId, fundId,
				userId).orElseThrow(FundEntryService::contributionNotFound);
		if (!contribution.isDeleted()) {
			contribution.markDeleted(Instant.now());
			log.info("Contribution deleted fundId={} contributionId={}", fundId, contributionId);
		}
	}

	@Transactional
	public ContributionResponse restoreContribution(UUID userId, UUID fundId, UUID contributionId) {
		FundService.requireOpen(fundService.requireFund(userId, fundId));
		FundContribution contribution = contributionRepository.findByIdAndFundIdAndUserId(contributionId, fundId,
				userId).orElseThrow(FundEntryService::contributionNotFound);
		if (contribution.isDeleted()) {
			contribution.restore();
			contributionRepository.flush();
			log.info("Contribution restored fundId={} contributionId={}", fundId, contributionId);
		}
		return mapper.toResponse(contribution);
	}

	// ==================================================================== spends

	@Transactional(readOnly = true)
	public CursorPage<SpendResponse> listSpends(UUID userId, UUID fundId, int limit, String cursor) {
		fundService.requireFund(userId, fundId);
		List<Specification<FundSpend>> where = new ArrayList<>();
		where.add(FundSpecs.equal("userId", userId));
		where.add(FundSpecs.equal("fundId", fundId));
		where.add(FundSpecs.isNull("deletedAt"));
		if (cursor != null) {
			where.add(FundSpecs.after("occurredAt", InstantIdCursor.decode(cursor), true));
		}
		List<FundSpend> rows = spendRepository.<FundSpend, List<FundSpend>>findBy(Specification.allOf(where),
				query -> query.sortBy(NEWEST_FIRST).limit(limit + 1).all());
		return FundRules.page(rows, limit, FundSpend::getOccurredAt, mapper::toSpendResponses);
	}

	@Transactional
	public CreateResult<SpendResponse> addSpend(UUID userId, UUID fundId, CreateSpendRequest request) {
		Fund fund = fundService.requireFund(userId, fundId);

		var existing = spendRepository.findById(request.id());
		if (existing.isPresent()) {
			FundSpend earlier = existing.get();
			if (!earlier.getUserId().equals(userId) || !earlier.getFundId().equals(fundId)) {
				log.warn("Spend create id conflict userId={} spendId={}", userId, request.id());
				throw FundRules.idConflict();
			}
			if (!FundRules.sameAmount(earlier.getAmount(), request.amount())
					|| !earlier.getReason().equals(request.reason())
					|| !earlier.getOccurredAt().equals(truncated(request.occurredAt()))
					|| !FundRules.same(earlier.getNote(), request.note())) {
				throw FundRules.idReused();
			}
			log.info("Spend create replayed fundId={} spendId={}", fundId, earlier.getId());
			return CreateResult.replayed(mapper.toResponse(earlier));
		}

		FundService.requireOpen(fund);
		FundRules.requireAmount(request.amount());
		Instant occurredAt = OccurredAtRules.checked(request.occurredAt());
		requireRoomForEntry(fundId);

		FundSpend spend = FundRules.insert(spendRepository, new FundSpend(request.id(), userId, fundId,
				request.amount(), request.reason(), occurredAt, request.note()), "fund_spends");
		log.info("Spend created fundId={} spendId={}", fundId, spend.getId());
		return CreateResult.created(mapper.toResponse(spend));
	}

	@Transactional
	public SpendResponse updateSpend(UUID userId, UUID fundId, UUID spendId, UpdateSpendRequest request) {
		FundService.requireOpen(fundService.requireFund(userId, fundId));
		FundSpend spend = spendRepository.findByIdAndFundIdAndUserId(spendId, fundId, userId)
			.filter(found -> !found.isDeleted())
			.orElseThrow(FundEntryService::spendNotFound);
		if (request.amount() != null) {
			spend.changeAmount(FundRules.requireAmount(request.amount()));
		}
		if (request.reason() != null) {
			spend.changeReason(request.reason());
		}
		if (request.occurredAt() != null) {
			spend.changeOccurredAt(OccurredAtRules.checked(request.occurredAt()));
		}
		if (request.note() != null) {
			spend.changeNote(request.note().isEmpty() ? null : request.note());
		}
		spendRepository.flush();
		log.info("Spend updated fundId={} spendId={}", fundId, spendId);
		return mapper.toResponse(spend);
	}

	@Transactional
	public void deleteSpend(UUID userId, UUID fundId, UUID spendId) {
		FundService.requireOpen(fundService.requireFund(userId, fundId));
		FundSpend spend = spendRepository.findByIdAndFundIdAndUserId(spendId, fundId, userId)
			.orElseThrow(FundEntryService::spendNotFound);
		if (!spend.isDeleted()) {
			spend.markDeleted(Instant.now());
			log.info("Spend deleted fundId={} spendId={}", fundId, spendId);
		}
	}

	@Transactional
	public SpendResponse restoreSpend(UUID userId, UUID fundId, UUID spendId) {
		FundService.requireOpen(fundService.requireFund(userId, fundId));
		FundSpend spend = spendRepository.findByIdAndFundIdAndUserId(spendId, fundId, userId)
			.orElseThrow(FundEntryService::spendNotFound);
		if (spend.isDeleted()) {
			spend.restore();
			spendRepository.flush();
			log.info("Spend restored fundId={} spendId={}", fundId, spendId);
		}
		return mapper.toResponse(spend);
	}

	// ------------------------------------------------------------------- helpers

	private FundContribution liveContribution(UUID userId, UUID fundId, UUID contributionId) {
		return contributionRepository.findByIdAndFundIdAndUserId(contributionId, fundId, userId)
			.filter(found -> !found.isDeleted())
			.orElseThrow(FundEntryService::contributionNotFound);
	}

	/** Size guard, not a money rule: under a race it may let one extra row in, which is harmless. */
	private void requireRoomForEntry(UUID fundId) {
		long entries = contributionRepository.countByFundIdAndDeletedAtIsNull(fundId)
				+ spendRepository.countByFundIdAndDeletedAtIsNull(fundId);
		if (entries >= FundRules.MAX_ENTRIES_PER_FUND) {
			throw new BusinessRuleException(ErrorCode.ENTRY_LIMIT_REACHED,
					"A fund can have at most " + FundRules.MAX_ENTRIES_PER_FUND + " contributions and spends.");
		}
	}

	/** Compare like the database stores it (microseconds), or a true replay would look different. */
	private static Instant truncated(Instant instant) {
		return instant == null ? null : instant.truncatedTo(ChronoUnit.MICROS);
	}

	private static NotFoundException contributionNotFound() {
		return new NotFoundException(ErrorCode.CONTRIBUTION_NOT_FOUND, "Contribution not found.");
	}

	private static NotFoundException spendNotFound() {
		return new NotFoundException(ErrorCode.SPEND_NOT_FOUND, "Spend not found.");
	}

}
