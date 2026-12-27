package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

import org.jspecify.annotations.Nullable;

@GitHubEndpoint(response = "GET /orgs/{org}/actions/permissions")
public record OrgActionsPermissionsResponse(
		@JsonProperty(
				required = true
		) ActionsEnabledRepositories enabledRepositories,
		@Nullable AllowedActions allowedActions,
		@Nullable Boolean shaPinningRequired
) {
}
