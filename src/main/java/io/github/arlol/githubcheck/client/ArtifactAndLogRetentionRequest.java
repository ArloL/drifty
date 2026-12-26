package io.github.arlol.githubcheck.client;

@GitHubEndpoint(
		request = {
				"PUT /orgs/{org}/actions/permissions/artifact-and-log-retention",
				"PUT /repos/{owner}/{repo}/actions/permissions/artifact-and-log-retention" }
)
public record ArtifactAndLogRetentionRequest(
		long days
) {
}
