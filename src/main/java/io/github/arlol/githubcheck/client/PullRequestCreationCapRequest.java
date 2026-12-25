package io.github.arlol.githubcheck.client;

@GitHubEndpoint(
		request = "PATCH /repos/{owner}/{repo}/interaction-limits/pulls/creation-cap"
)
public record PullRequestCreationCapRequest(
		boolean enabled,
		long maxOpenPullRequests,
		boolean includeDrafts
) {
}
