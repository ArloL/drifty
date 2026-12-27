package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

@GitHubEndpoint(
		response = "POST /repos/{owner}/{repo}/environments/{environment_name}/deployment-branch-policies",
		strict = {
				"id — a policy is deleted by it, and GitHub cannot name one without",
				"name — a policy is matched by it; without it the policy would be deleted as an extra one",
				"type — as the name; seen in all 9 answers" }
)
public record DeploymentBranchPolicyResponse(
		long id,
		@JsonProperty(required = true) String name,
		@JsonProperty(required = true) BranchPolicyType type
) {
}
