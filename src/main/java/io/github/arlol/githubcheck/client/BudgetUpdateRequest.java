package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonInclude;

import org.jspecify.annotations.Nullable;

/** What a budget is for cannot be changed. */
@JsonInclude(JsonInclude.Include.NON_NULL)
@GitHubEndpoint(
		request = "PATCH /organizations/{org}/settings/billing/budgets/{budget_id}",
		unmanaged = "expires_at — a budget that ends would drift from then on"
)
public record BudgetUpdateRequest(
		long budgetAmount,
		boolean preventFurtherUsage,
		@Nullable BudgetAlerting budgetAlerting
) {
}
