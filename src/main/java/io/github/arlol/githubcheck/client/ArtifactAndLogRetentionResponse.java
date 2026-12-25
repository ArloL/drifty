package io.github.arlol.githubcheck.client;

@GitHubEndpoint(
		response = "GET /repos/{owner}/{repo}/actions/permissions/artifact-and-log-retention"
)
public record ArtifactAndLogRetentionResponse(
		long days,
		long maximumAllowedDays
) {
}
