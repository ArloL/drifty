package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

@GitHubEndpoint(
		response = { "GET /repos/{owner}/{repo}/actions/secrets/{secret_name}",
				"GET /repos/{owner}/{repo}/dependabot/secrets/{secret_name}",
				"GET /repos/{owner}/{repo}/codespaces/secrets/{secret_name}",
				"GET /repos/{owner}/{repo}/agents/secrets/{secret_name}" }
)
public record Secret(
		@JsonProperty(required = true) String name,
		String createdAt,
		String updatedAt
) {
}
