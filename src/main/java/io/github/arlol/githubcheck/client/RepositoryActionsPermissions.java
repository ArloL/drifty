package io.github.arlol.githubcheck.client;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * {@code GET|PUT /repos/{owner}/{repo}/actions/permissions}.
 * <p>
 * While Actions is off GitHub leaves {@code allowed_actions} out and answers
 * {@code false} for the pinning whatever it holds. The PUT keeps a field it
 * does not carry, and refuses {@code allowed_actions} beside
 * {@code enabled: false} with a 409.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@GitHubEndpoint(
		request = "PUT /repos/{owner}/{repo}/actions/permissions",
		response = "GET /repos/{owner}/{repo}/actions/permissions"
)
public record RepositoryActionsPermissions(
		boolean enabled,
		@Nullable AllowedActions allowedActions,
		@Nullable Boolean shaPinningRequired
) {
}
