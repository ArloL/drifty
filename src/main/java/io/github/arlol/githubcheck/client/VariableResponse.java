package io.github.arlol.githubcheck.client;

/** A variable of a repository or an environment, as GitHub lists it. */
@GitHubEndpoint(
		response = { "GET /repos/{owner}/{repo}/actions/variables/{name}",
				"GET /repos/{owner}/{repo}/agents/variables/{name}" }
)
public record VariableResponse(
		String name,
		String value,
		String createdAt,
		String updatedAt
) {
}
