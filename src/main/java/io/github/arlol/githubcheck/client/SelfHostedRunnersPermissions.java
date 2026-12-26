package io.github.arlol.githubcheck.client;

/** Which repositories may have self-hosted runners of their own. */
@GitHubEndpoint(
		request = "PUT /orgs/{org}/actions/permissions/self-hosted-runners",
		response = "GET /orgs/{org}/actions/permissions/self-hosted-runners"
)
public record SelfHostedRunnersPermissions(
		ActionsEnabledRepositories enabledRepositories
) {
}
