package io.github.arlol.githubcheck.client;

import java.util.List;

/** Adds these users to the list; those already on it stay. */
@GitHubEndpoint(
		request = "PUT /repos/{owner}/{repo}/interaction-limits/pulls/bypass-list"
)
public record PullRequestBypassListRequest(
		List<String> users
) {

	public PullRequestBypassListRequest {
		users = List.copyOf(users);
	}

}
