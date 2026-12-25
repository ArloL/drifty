package io.github.arlol.githubcheck.client;

@GitHubEndpoint(
		response = { "GET /repos/{owner}/{repo}/autolinks",
				"POST /repos/{owner}/{repo}/autolinks" }
)
public record AutolinkResponse(
		long id,
		String keyPrefix,
		String urlTemplate,
		boolean isAlphanumeric
) {
}
