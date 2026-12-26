package io.github.arlol.githubcheck.client;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;

@GitHubEndpoint(
		response = "GET /organizations/{org}/settings/billing/budgets",
		unmanaged = {
				"effective_budget — only answered to a request about one user",
				"user — only answered to a request about one user",
				"total_count — the Link header pages the listing",
				"has_next_page — the Link header pages the listing",
				"budgets.budget_entity_id — a cost center, which is the enterprise's",
				"budgets.budget_thresholds — how much is used, which is not a setting",
				"budgets.consumed_amount — how much is used, which is not a setting",
				"budgets.expires_at — a budget that ends would drift from then on" }
)
public record BudgetsResponse(
		@JsonProperty(required = true) List<OrgBudget> budgets
) {

	public BudgetsResponse {
		budgets = List.copyOf(budgets);
	}

}
