package io.github.arlol.githubcheck.client;

import org.jspecify.annotations.Nullable;

@GitHubEndpoint(
		response = { "GET /orgs/{org}/interaction-limits/pulls/creation-cap",
				"PATCH /orgs/{org}/interaction-limits/pulls/creation-cap",
				"GET /repos/{owner}/{repo}/interaction-limits/pulls/creation-cap",
				"PATCH /repos/{owner}/{repo}/interaction-limits/pulls/creation-cap" }
)
public record PullRequestCreationCapResponse(
		boolean enabled,
		long maxOpenPullRequests,
		boolean includeDrafts
) {
}
