package io.github.arlol.githubcheck.client;

import org.jspecify.annotations.Nullable;

import java.util.List;

@GitHubEndpoint(
		response = { "GET /orgs/{org}/copilot/code-review/settings",
				"PATCH /orgs/{org}/copilot/code-review/settings" },
		unmanaged = {
				"default_review_effort.github_default — what an organization without an effort inherits, which `effective` then says" }
)
public record CopilotCodeReviewOrgSettingsResponse(
		@Nullable DefaultReviewEffort defaultReviewEffort,
		@Nullable List<String> availableReviewEfforts
) {

	public CopilotCodeReviewOrgSettingsResponse {
		availableReviewEfforts = availableReviewEfforts == null ? null
				: List.copyOf(availableReviewEfforts);
	}

	/**
	 * @param configured null when the organization inherits, or has one GitHub
	 *                   no longer offers
	 */
	public record DefaultReviewEffort(
			@Nullable String configured,
			@Nullable String effective,
			@Nullable Boolean editable,
			@Nullable String managedBy
	) {
	}

}
