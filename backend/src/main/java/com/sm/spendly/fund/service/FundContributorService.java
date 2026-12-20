package com.sm.spendly.fund.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.sm.spendly.common.exception.BusinessRuleException;
import com.sm.spendly.common.exception.ConflictException;
import com.sm.spendly.common.exception.ErrorCode;
import com.sm.spendly.common.exception.NotFoundException;
import com.sm.spendly.common.persistence.ConstraintNames;
import com.sm.spendly.common.validation.PhoneNumbers;
import com.sm.spendly.common.web.CursorPage;
import com.sm.spendly.common.web.InstantIdCursor;
import com.sm.spendly.fund.dto.ContributorResponse;
import com.sm.spendly.fund.dto.CreateContributorRequest;
import com.sm.spendly.fund.dto.UpdateContributorRequest;
import com.sm.spendly.fund.entity.Fund;
import com.sm.spendly.fund.entity.FundContributor;
import com.sm.spendly.fund.mapper.FundMapper;
import com.sm.spendly.fund.repository.EntrySums;
import com.sm.spendly.fund.repository.FundContributionRepository;
import com.sm.spendly.fund.repository.FundContributorRepository;
import com.sm.spendly.fund.repository.FundSpecs;

/**
 * The people who give to a fund. Every method first passes through
 * {@link FundService#requireFund}: the fund must be this user's and live, and the
 * contributor must belong to that fund.
 */
@Service
public class FundContributorService {

	private static final Logger log = LoggerFactory.getLogger(FundContributorService.class);

	static final int MAX_CONTRIBUTORS_PER_FUND = 500;

	private static final String PHONE_UNIQUE = "fund_contributors_fund_phone";

	private static final String CONTRIBUTOR_FK = "fund_contributions_contributor_fk";

	private static final Sort OLDEST_FIRST = Sort.by(Sort.Order.asc("createdAt"), Sort.Order.asc("id"));

	private final FundContributorRepository repository;

	private final FundContributionRepository contributionRepository;

	private final FundService fundService;

	private final FundMapper mapper;

	public FundContributorService(FundContributorRepository repository,
			FundContributionRepository contributionRepository, FundService fundService, FundMapper mapper) {
		this.repository = repository;
		this.contributionRepository = contributionRepository;
		this.fundService = fundService;
		this.mapper = mapper;
	}

	/** In the order they were added; the app sorts by name or total itself. */
	@Transactional(readOnly = true)
	public CursorPage<ContributorResponse> list(UUID userId, UUID fundId, int limit, String cursor) {
		fundService.requireFund(userId, fundId);
		List<Specification<FundContributor>> where = new ArrayList<>();
		where.add(FundSpecs.equal("userId", userId));
		where.add(FundSpecs.equal("fundId", fundId));
		if (cursor != null) {
			where.add(FundSpecs.after("createdAt", InstantIdCursor.decode(cursor), false));
		}
		List<FundContributor> rows = repository.<FundContributor, List<FundContributor>>findBy(
				Specification.allOf(where), query -> query.sortBy(OLDEST_FIRST).limit(limit + 1).all());
		return FundRules.page(rows, limit, FundContributor::getCreatedAt, this::toResponses);
	}

	/**
	 * Replay check comes before the "fund closed" check: a create that succeeded just before
	 * the fund was closed must still be acknowledged when the app retries it.
	 */
	@Transactional
	public CreateResult<ContributorResponse> add(UUID userId, UUID fundId, CreateContributorRequest request) {
		Fund fund = fundService.requireFund(userId, fundId);
		String phone = PhoneNumbers.normalize(request.phone());

		var existing = repository.findById(request.id());
		if (existing.isPresent()) {
			FundContributor contributor = existing.get();
			if (!contributor.getUserId().equals(userId) || !contributor.getFundId().equals(fundId)) {
				log.warn("Contributor create id conflict userId={} contributorId={}", userId, request.id());
				throw FundRules.idConflict();
			}
			if (!contributor.getPhone().equals(phone) || !FundRules.same(contributor.getName(), request.name())) {
				throw FundRules.idReused();
			}
			log.info("Contributor create replayed fundId={} contributorId={}", fundId, contributor.getId());
			return CreateResult.replayed(toResponse(contributor));
		}

		FundService.requireOpen(fund);
		if (repository.countByFundId(fundId) >= MAX_CONTRIBUTORS_PER_FUND) {
			throw new BusinessRuleException(ErrorCode.CONTRIBUTOR_LIMIT_REACHED,
					"A fund can have at most " + MAX_CONTRIBUTORS_PER_FUND + " contributors.");
		}
		if (repository.existsByFundIdAndPhone(fundId, phone)) {
			throw phoneTaken();
		}
		FundContributor contributor;
		try {
			contributor = FundRules.insert(repository,
					new FundContributor(request.id(), userId, fundId, phone, request.name()), "fund_contributors");
		}
		catch (DataIntegrityViolationException ex) {
			// Two different requests adding the same phone at the same moment.
			if (PHONE_UNIQUE.equals(ConstraintNames.of(ex))) {
				throw phoneTaken();
			}
			throw ex;
		}
		log.info("Contributor added fundId={} contributorId={}", fundId, contributor.getId());
		return CreateResult.created(toResponse(contributor));
	}

	@Transactional
	public ContributorResponse rename(UUID userId, UUID fundId, UUID contributorId, UpdateContributorRequest request) {
		FundService.requireOpen(fundService.requireFund(userId, fundId));
		FundContributor contributor = repository.findByIdAndFundIdAndUserId(contributorId, fundId, userId)
			.orElseThrow(FundContributorService::notFound);
		if (request.name() != null) {
			contributor.rename(request.name().isEmpty() ? null : request.name());
			repository.flush();
		}
		log.info("Contributor updated fundId={} contributorId={}", fundId, contributorId);
		return toResponse(contributor);
	}

	/**
	 * Only a contributor with no live contributions can go. The row is locked first
	 * (SELECT ... FOR UPDATE): a contribution being added for this person at the same time
	 * either committed before (we see it and refuse) or waits for us and then fails its
	 * foreign key, because the contributor is gone.
	 *
	 * <p>Their soft-deleted contributions are removed for good with them; those can no
	 * longer be restored.
	 */
	@Transactional
	public void remove(UUID userId, UUID fundId, UUID contributorId) {
		FundService.requireOpen(fundService.requireFund(userId, fundId));
		FundContributor contributor = repository.findForUpdate(contributorId, fundId, userId)
			.orElseThrow(FundContributorService::notFound);
		if (contributionRepository.countByContributorIdAndDeletedAtIsNull(contributorId) > 0) {
			throw hasContributions();
		}
		int purged = contributionRepository.purgeDeletedOf(contributorId);
		repository.delete(contributor);
		try {
			repository.flush();
		}
		catch (DataIntegrityViolationException ex) {
			if (CONTRIBUTOR_FK.equals(ConstraintNames.of(ex))) {
				throw hasContributions();
			}
			throw ex;
		}
		log.info("Contributor removed fundId={} contributorId={} purgedDeleted={}", fundId, contributorId, purged);
	}

	// ------------------------------------------------------------------- helpers

	private ContributorResponse toResponse(FundContributor contributor) {
		return toResponses(List.of(contributor)).get(0);
	}

	/** One grouped query for the page's totals, like the fund list. */
	private List<ContributorResponse> toResponses(List<FundContributor> contributors) {
		if (contributors.isEmpty()) {
			return List.of();
		}
		Map<UUID, EntrySums> sums = contributionRepository
			.sumsByContributors(contributors.stream().map(FundContributor::getId).toList()).stream()
			.collect(Collectors.toMap(EntrySums::groupId, Function.identity()));
		return contributors.stream().map(contributor -> {
			EntrySums mine = sums.get(contributor.getId());
			return mine == null ? mapper.toResponse(contributor, BigDecimal.ZERO, 0, null)
					: mapper.toResponse(contributor, mine.total(), mine.count(), mine.lastAt());
		}).toList();
	}

	private static ConflictException phoneTaken() {
		return new ConflictException(ErrorCode.CONTRIBUTOR_PHONE_TAKEN,
				"Someone with this phone is already in this fund.");
	}

	private static ConflictException hasContributions() {
		return new ConflictException(ErrorCode.CONTRIBUTOR_HAS_CONTRIBUTIONS,
				"This person has contributions. Delete them first.");
	}

	static NotFoundException notFound() {
		return new NotFoundException(ErrorCode.CONTRIBUTOR_NOT_FOUND, "Contributor not found.");
	}

}
