package io.github.arlol.githubcheck.client;

import org.jspecify.annotations.Nullable;

@GitHubEndpoint(
		response = { "POST /organizations/{org}/settings/billing/budgets",
				"PATCH /organizations/{org}/settings/billing/budgets/{budget_id}" },
		unmanaged = { "message — says that the write went through",
				"budget.consumed_amount — how much is used, which is not a setting",
				"budget.expires_at — a budget that ends would drift from then on" }
)
public record BudgetWriteResponse(
		@Nullable OrgBudget budget
) {
}
