package io.github.arlol.githubcheck.client;

import org.jspecify.annotations.Nullable;

/** One entry of {@code GET /organizations/{org}/settings/billing/budgets}. */
public record OrgBudget(
		@Nullable String id,
		@Nullable String budgetType,
		@Nullable String budgetProductSku,
		@Nullable String budgetScope,
		@Nullable String budgetEntityName,
		@Nullable String user,
		@Nullable Long budgetAmount,
		@Nullable Boolean preventFurtherUsage,
		@Nullable BudgetAlerting budgetAlerting
) {
}
