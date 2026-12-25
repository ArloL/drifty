package io.github.arlol.githubcheck.client;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * {@code GET|PUT /repos/{owner}/{repo}/actions/permissions}.
 * <p>
 * Both nullable fields are null when GitHub leaves them out, which it may do
 * while Actions is off. They are then left out of the PUT too, rather than sent
 * as a value nobody read.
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
