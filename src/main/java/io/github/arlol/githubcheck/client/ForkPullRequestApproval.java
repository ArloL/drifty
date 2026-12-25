package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

/** {@code GET|PUT .../actions/permissions/fork-pr-contributor-approval}. */
@GitHubEndpoint(
		request = "PUT /repos/{owner}/{repo}/actions/permissions/fork-pr-contributor-approval",
		response = "GET /repos/{owner}/{repo}/actions/permissions/fork-pr-contributor-approval"
)
public record ForkPullRequestApproval(
		Policy approvalPolicy
) {

	public enum Policy {

		@JsonProperty("first_time_contributors_new_to_github")
		FIRST_TIME_CONTRIBUTORS_NEW_TO_GITHUB,

		@JsonProperty("first_time_contributors")
		FIRST_TIME_CONTRIBUTORS,

		@JsonProperty("all_external_contributors")
		ALL_EXTERNAL_CONTRIBUTORS

	}

}
