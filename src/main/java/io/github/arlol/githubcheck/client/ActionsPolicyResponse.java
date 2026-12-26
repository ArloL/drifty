package io.github.arlol.githubcheck.client;

import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * The list of policies has neither {@code conditions} nor {@code rules}, which
 * only a policy's own endpoint answers.
 */
@GitHubEndpoint(
		response = { "GET /repos/{owner}/{repo}/actions/policies/{policy_id}",
				"POST /repos/{owner}/{repo}/actions/policies",
				"PUT /repos/{owner}/{repo}/actions/policies/{policy_id}" },
		unmanaged = {
				"rules[restrict_actions_actors] — a policy with one is reported and never written",
				"conditions.organization_id — for a policy of an enterprise, which is not read",
				"conditions.organization_name — as above",
				"conditions.organization_property — as above",
				"conditions.repository_id — for a policy of an organization, which is not read either",
				"conditions.repository_name — as above",
				"conditions.repository_property — as above",
				"_links — where the website shows it",
				"target — always actions",
				"source — the repository itself, as source_type says" }
)
public record ActionsPolicyResponse(
		long id,
		String name,
		RulesetEnforcement enforcement,
		@Nullable RulesetSourceType sourceType,
		@Nullable ActionsPolicyConditions conditions,
		@Nullable List<ActionsRule> rules
) {

	public ActionsPolicyResponse {
		rules = rules == null ? null : List.copyOf(rules);
	}

}
