package io.github.arlol.githubcheck.client;

@GitHubEndpoint(
		request = "PUT /repos/{owner}/{repo}/actions/permissions/artifact-and-log-retention"
)
public record ArtifactAndLogRetentionRequest(
		long days
) {
}
