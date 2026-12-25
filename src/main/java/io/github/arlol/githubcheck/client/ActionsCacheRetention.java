package io.github.arlol.githubcheck.client;

import org.jspecify.annotations.Nullable;

/** {@code GET|PUT .../actions/cache/retention-limit}. */
@GitHubEndpoint(
		request = "PUT /repos/{owner}/{repo}/actions/cache/retention-limit",
		response = "GET /repos/{owner}/{repo}/actions/cache/retention-limit"
)
public record ActionsCacheRetention(
		@Nullable Long maxCacheRetentionDays
) {
}
