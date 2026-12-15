package com.sm.spendly.category.event;

import java.util.UUID;

/**
 * Published by CategoryService while deleting a category with a replacement, before the
 * category row is deleted: "everything that points to oldCategoryId must point to
 * newCategoryId now".
 *
 * <p>The category feature doesn't know who listens. Today the transaction feature does
 * (TransactionCategoryListener); budgets could later. Listeners run synchronously, in the
 * same thread and database transaction as the delete.
 */
public record CategoryReplacedEvent(UUID userId, UUID oldCategoryId, UUID newCategoryId) {
}
