package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * The list of policies has neither {@code conditions} nor {@code rules}, which
 * only a policy's own endpoint answers.
 */
@GitHubEndpoint(
		response = { "GET /repos/{owner}/{repo}/actions/policies/{policy_id}",
				"POST /repos/{owner}/{repo}/actions/policies",
				"PUT /repos/{owner}/{repo}/actions/policies/{policy_id}",
				"GET /orgs/{org}/actions/policies/{policy_id}",
				"POST /orgs/{org}/actions/policies",
				"PUT /orgs/{org}/actions/policies/{policy_id}" },
		unmanaged = {
				"conditions.organization_id — for a policy of an enterprise, which is not read",
				"conditions.organization_name — as above",
				"conditions.organization_property — as above",
				"_links — where the website shows it",
				"target — always actions",
				"source — the repository or organization itself, as source_type says" }
)
public record ActionsPolicyResponse(
		long id,
		@JsonProperty(required = true) String name,
		@JsonProperty(required = true) RulesetEnforcement enforcement,
		@JsonProperty(required = true) @Nullable RulesetSourceType sourceType,
		@Nullable ActionsPolicyConditions conditions,
		@Nullable List<ActionsRule> rules
) {

	public ActionsPolicyResponse {
		rules = rules == null ? null : List.copyOf(rules);
	}

}
