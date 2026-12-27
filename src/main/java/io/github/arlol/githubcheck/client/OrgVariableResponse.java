package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

@GitHubEndpoint(
		response = { "GET /orgs/{org}/actions/variables/{name}",
				"GET /orgs/{org}/agents/variables/{name}" }
)
public record OrgVariableResponse(
		@JsonProperty(required = true) String name,
		@JsonProperty(required = true) String value,
		String createdAt,
		String updatedAt,
		@JsonProperty(required = true) SecretVisibility visibility
) {
}
