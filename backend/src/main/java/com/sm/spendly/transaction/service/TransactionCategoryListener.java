package com.sm.spendly.transaction.service;

import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.sm.spendly.category.event.CategoryReplacedEvent;
import com.sm.spendly.transaction.repository.TransactionRepository;

/**
 * Reacts when a category is deleted with a replacement: moves its transactions over.
 *
 * <p>{@code @EventListener} (not {@code @TransactionalEventListener}): Spring calls this
 * method directly from {@code publishEvent}, on the same thread, before publishEvent
 * returns. So it runs inside the category delete's database transaction. If the update
 * fails, the delete rolls back too.
 *
 * <p>{@code Propagation.MANDATORY} makes that a rule: called without a running transaction,
 * it throws instead of silently starting its own.
 */
@Component
class TransactionCategoryListener {

	private static final Logger log = LoggerFactory.getLogger(TransactionCategoryListener.class);

	private final TransactionRepository repository;

	TransactionCategoryListener(TransactionRepository repository) {
		this.repository = repository;
	}

	@EventListener
	@Transactional(propagation = Propagation.MANDATORY)
	public void onCategoryReplaced(CategoryReplacedEvent event) {
		int moved = repository.reassignCategory(event.userId(), event.oldCategoryId(), event.newCategoryId(),
				Instant.now());
		log.info("Transactions moved to replacement category userId={} from={} to={} count={}", event.userId(),
				event.oldCategoryId(), event.newCategoryId(), moved);
	}

}
