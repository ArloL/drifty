package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

/** A variable of a repository or an environment, as GitHub lists it. */
@GitHubEndpoint(
		response = { "GET /repos/{owner}/{repo}/actions/variables/{name}",
				"GET /repos/{owner}/{repo}/agents/variables/{name}" }
)
public record VariableResponse(
		@JsonProperty(required = true) String name,
		@JsonProperty(required = true) String value,
		String createdAt,
		String updatedAt
) {
}
