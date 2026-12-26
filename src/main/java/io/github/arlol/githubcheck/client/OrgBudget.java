package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

import org.jspecify.annotations.Nullable;

/** One entry of {@code GET /organizations/{org}/settings/billing/budgets}. */
public record OrgBudget(
		@JsonProperty(required = true) String id,
		@Nullable String budgetType,
		@Nullable String budgetProductSku,
		@Nullable String budgetScope,
		@Nullable String budgetEntityName,
		@Nullable String user,
		@JsonProperty(required = true) Long budgetAmount,
		@JsonProperty(required = true) Boolean preventFurtherUsage,
		@Nullable BudgetAlerting budgetAlerting
) {
}
