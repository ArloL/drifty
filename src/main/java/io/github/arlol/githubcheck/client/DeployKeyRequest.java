package io.github.arlol.githubcheck.client;

/**
 * @param readOnly never left out: GitHub creates a key that can write then
 */
@GitHubEndpoint(request = "POST /repos/{owner}/{repo}/keys")
public record DeployKeyRequest(
		String title,
		String key,
		boolean readOnly
) {
}
