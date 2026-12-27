package io.github.arlol.githubcheck.client;

import org.jspecify.annotations.Nullable;

/** {@code GET|PUT .../actions/cache/retention-limit}. */
@GitHubEndpoint(
		request = { "PUT /organizations/{org}/actions/cache/retention-limit",
				"PUT /repos/{owner}/{repo}/actions/cache/retention-limit" },
		response = { "GET /organizations/{org}/actions/cache/retention-limit",
				"GET /repos/{owner}/{repo}/actions/cache/retention-limit" },
		strict = { "max_cache_retention_days — the answer has nothing else" }
)
public record ActionsCacheRetention(
		long maxCacheRetentionDays
) {
}
