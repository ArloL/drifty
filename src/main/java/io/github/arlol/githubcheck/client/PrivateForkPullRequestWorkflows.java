package io.github.arlol.githubcheck.client;

/**
 * {@code GET|PUT .../actions/permissions/fork-pr-workflows-private-repos}.
 * <p>
 * The response always has all four. A repository's request keeps one left out
 * while the first is on, and clears the other three where it is off; nobody has
 * tried an organization's.
 */
@GitHubEndpoint(
		request = {
				"PUT /orgs/{org}/actions/permissions/fork-pr-workflows-private-repos",
				"PUT /repos/{owner}/{repo}/actions/permissions/fork-pr-workflows-private-repos" },
		response = {
				"GET /orgs/{org}/actions/permissions/fork-pr-workflows-private-repos",
				"GET /repos/{owner}/{repo}/actions/permissions/fork-pr-workflows-private-repos" }
)
public record PrivateForkPullRequestWorkflows(
		boolean runWorkflowsFromForkPullRequests,
		boolean sendWriteTokensToWorkflows,
		boolean sendSecretsAndVariables,
		boolean requireApprovalForForkPrWorkflows
) {
}
