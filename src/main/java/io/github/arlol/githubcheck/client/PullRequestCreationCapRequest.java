package io.github.arlol.githubcheck.client;

@GitHubEndpoint(
		request = { "PATCH /orgs/{org}/interaction-limits/pulls/creation-cap",
				"PATCH /repos/{owner}/{repo}/interaction-limits/pulls/creation-cap" }
)
public record PullRequestCreationCapRequest(
		boolean enabled,
		long maxOpenPullRequests,
		boolean includeDrafts
) {
}
