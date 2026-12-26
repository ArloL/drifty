package io.github.arlol.githubcheck.client;

@GitHubEndpoint(
		response = "POST /repos/{owner}/{repo}/environments/{environment_name}/deployment-branch-policies",
		strict = "id — a policy is deleted by it, and GitHub cannot name one without"
)
public record DeploymentBranchPolicyResponse(
		long id,
		String name,
		BranchPolicyType type
) {
}
