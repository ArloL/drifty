package io.github.arlol.githubcheck.client;

/**
 * {@code GET|PUT .../actions/permissions/fork-pr-workflows-private-repos}.
 * <p>
 * The response always has all four. The request requires only the first, and
 * GitHub does not say what becomes of one left out, so all four are sent.
 */
@GitHubEndpoint(
		request = "PUT /repos/{owner}/{repo}/actions/permissions/fork-pr-workflows-private-repos",
		response = "GET /repos/{owner}/{repo}/actions/permissions/fork-pr-workflows-private-repos"
)
public record PrivateForkPullRequestWorkflows(
		boolean runWorkflowsFromForkPullRequests,
		boolean sendWriteTokensToWorkflows,
		boolean sendSecretsAndVariables,
		boolean requireApprovalForForkPrWorkflows
) {
}
