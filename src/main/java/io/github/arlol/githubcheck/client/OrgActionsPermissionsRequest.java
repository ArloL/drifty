package io.github.arlol.githubcheck.client;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Body of {@code PUT /orgs/{org}/actions/permissions}. {@code
 * enabledRepositories} is required by the API even when only {@code
 * allowedActions} or {@code shaPinningRequired} drifted, so it is always sent.
 * The other two are null, and left out, only where GitHub reported none.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@GitHubEndpoint(request = "PUT /orgs/{org}/actions/permissions")
public record OrgActionsPermissionsRequest(
		ActionsEnabledRepositories enabledRepositories,
		@Nullable AllowedActions allowedActions,
		@Nullable Boolean shaPinningRequired
) {
}
