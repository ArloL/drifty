package io.github.arlol.githubcheck.client;

/** In which repositories Copilot's cloud agent may work. */
@GitHubEndpoint(
		request = "PUT /orgs/{org}/copilot/coding-agent/permissions",
		response = "GET /orgs/{org}/copilot/coding-agent/permissions"
)
public record CopilotCloudAgentPermissions(
		ActionsEnabledRepositories enabledRepositories
) {
}
