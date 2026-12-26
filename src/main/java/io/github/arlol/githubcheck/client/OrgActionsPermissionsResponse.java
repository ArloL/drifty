package io.github.arlol.githubcheck.client;

import org.jspecify.annotations.Nullable;

@GitHubEndpoint(response = "GET /orgs/{org}/actions/permissions")
public record OrgActionsPermissionsResponse(
		ActionsEnabledRepositories enabledRepositories,
		@Nullable AllowedActions allowedActions,
		@Nullable Boolean shaPinningRequired
) {
}
