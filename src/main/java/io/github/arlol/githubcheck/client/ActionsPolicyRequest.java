package io.github.arlol.githubcheck.client;

import java.util.List;

/**
 * Always whole: GitHub keeps what a PUT leaves out.
 */
@GitHubEndpoint(
		request = { "POST /repos/{owner}/{repo}/actions/policies",
				"PUT /repos/{owner}/{repo}/actions/policies/{policy_id}",
				"POST /orgs/{org}/actions/policies",
				"PUT /orgs/{org}/actions/policies/{policy_id}" },
		undocumented = {
				"conditions.repository_id — sent for an organization's policy alone",
				"conditions.repository_name — as above",
				"conditions.repository_property — as above" }
)
public record ActionsPolicyRequest(
		String name,
		RulesetEnforcement enforcement,
		ActionsPolicyConditions conditions,
		List<ActionsRule> rules
) {

	public ActionsPolicyRequest {
		rules = List.copyOf(rules);
	}

	/** The policy GitHub has once it has applied this whole. */
	public ActionsPolicyResponse applied(long id) {
		return new ActionsPolicyResponse(
				id,
				name,
				enforcement,
				null,
				conditions,
				rules
		);
	}

}
