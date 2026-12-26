package io.github.arlol.githubcheck.client;

import org.jspecify.annotations.Nullable;

/** {@code GET|PUT .../actions/cache/storage-limit}. */
@GitHubEndpoint(
		request = { "PUT /organizations/{org}/actions/cache/storage-limit",
				"PUT /repos/{owner}/{repo}/actions/cache/storage-limit" },
		response = { "GET /organizations/{org}/actions/cache/storage-limit",
				"GET /repos/{owner}/{repo}/actions/cache/storage-limit" }
)
public record ActionsCacheStorage(
		@Nullable Long maxCacheSizeGb
) {
}
