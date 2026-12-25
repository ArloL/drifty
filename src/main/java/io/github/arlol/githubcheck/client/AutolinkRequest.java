package io.github.arlol.githubcheck.client;

@GitHubEndpoint(request = "POST /repos/{owner}/{repo}/autolinks")
public record AutolinkRequest(
		String keyPrefix,
		String urlTemplate,
		boolean isAlphanumeric
) {
}
