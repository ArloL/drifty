package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonInclude;

import org.jspecify.annotations.Nullable;

@JsonInclude(JsonInclude.Include.NON_NULL)
@GitHubEndpoint(
		request = "POST /organizations/{org}/settings/billing/budgets",
		unmanaged = "expires_at — a budget that ends would drift from then on"
)
public record BudgetCreateRequest(
		BudgetType budgetType,
		String budgetProductSku,
		BudgetScope budgetScope,
		@Nullable String budgetEntityName,
		@Nullable String user,
		long budgetAmount,
		boolean preventFurtherUsage,
		@Nullable BudgetAlerting budgetAlerting
) {
}
