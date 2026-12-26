package io.github.arlol.githubcheck.client;

import java.util.List;

import org.jspecify.annotations.Nullable;

/**
 * {@code GET|PATCH .../copilot/code-review/settings}.
 *
 * @param severityFilter {@link CopilotCodeReviewRequest.SeverityFilter} as
 *                       GitHub spells it. Text, so that one drifty does not
 *                       know fails no repository.
 */
@GitHubEndpoint(
		response = "GET /repos/{owner}/{repo}/copilot/code-review/settings",
		unmanaged = {
				"review_effort.effective — what an inherited effort comes to, which the organization decides" }
)
public record CopilotCodeReviewResponse(
		@Nullable ReviewEffort reviewEffort,
		@Nullable List<String> availableReviewEfforts,
		@Nullable String severityFilter,
		@Nullable Boolean customInstructionsEnabled,
		@Nullable Boolean mcpEnabled,
		@Nullable Boolean crossRepoContextEnabled
) {

	public CopilotCodeReviewResponse {
		availableReviewEfforts = availableReviewEfforts == null ? null
				: List.copyOf(availableReviewEfforts);
	}

	/** @param configured null when the repository inherits */
	public record ReviewEffort(
			@Nullable String configured
	) {
	}

}
