package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

@GitHubEndpoint(
		response = { "GET /orgs/{org}/actions/secrets/{secret_name}",
				"GET /orgs/{org}/dependabot/secrets/{secret_name}",
				"GET /orgs/{org}/codespaces/secrets/{secret_name}",
				"GET /orgs/{org}/agents/secrets/{secret_name}" }
)
public record OrgSecretResponse(
		@JsonProperty(required = true) String name,
		String createdAt,
		String updatedAt,
		@JsonProperty(required = true) SecretVisibility visibility
) {
}
