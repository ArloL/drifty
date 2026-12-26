package io.github.arlol.githubcheck.client;

@GitHubEndpoint(
		response = {
				"GET /orgs/{org}/actions/permissions/artifact-and-log-retention",
				"GET /repos/{owner}/{repo}/actions/permissions/artifact-and-log-retention" }
)
public record ArtifactAndLogRetentionResponse(
		long days,
		long maximumAllowedDays
) {
}
