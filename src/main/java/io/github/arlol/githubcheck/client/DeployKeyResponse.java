package io.github.arlol.githubcheck.client;

import org.jspecify.annotations.Nullable;

/**
 * @param enabled false where the organization or enterprise has disabled deploy
 *                keys
 */
@GitHubEndpoint(
		response = { "GET /repos/{owner}/{repo}/keys",
				"POST /repos/{owner}/{repo}/keys" },
		unmanaged = "verified — GitHub's own check of the key, which no request sets"
)
public record DeployKeyResponse(
		long id,
		@Nullable String title,
		@Nullable String key,
		@Nullable Boolean readOnly,
		@Nullable Boolean enabled,
		@Nullable String createdAt,
		@Nullable String addedBy,
		@Nullable String lastUsed
) {
}
