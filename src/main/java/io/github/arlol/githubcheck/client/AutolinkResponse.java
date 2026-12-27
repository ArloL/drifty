package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

@GitHubEndpoint(
		response = { "GET /repos/{owner}/{repo}/autolinks",
				"POST /repos/{owner}/{repo}/autolinks" }
)
public record AutolinkResponse(
		long id,
		@JsonProperty(required = true) String keyPrefix,
		@JsonProperty(required = true) String urlTemplate,
		boolean isAlphanumeric
) {
}
