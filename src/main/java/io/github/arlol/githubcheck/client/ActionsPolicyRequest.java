package io.github.arlol.githubcheck.client;

import java.util.List;

/**
 * Always whole: GitHub keeps what a PUT leaves out.
 */
@GitHubEndpoint(
		request = { "POST /repos/{owner}/{repo}/actions/policies",
				"PUT /repos/{owner}/{repo}/actions/policies/{policy_id}" },
		unmanaged = "rules[restrict_actions_actors] — a config names no actors, and a policy with this rule is never written"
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
