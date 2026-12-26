package io.github.arlol.githubcheck.client;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * GitHub leaves a field that is not sent as it is.
 *
 * @param reviewEffort {@code inherit} takes the repository's own away
 */
@GitHubEndpoint(
		request = "PATCH /repos/{owner}/{repo}/copilot/code-review/settings"
)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record CopilotCodeReviewRequest(
		@Nullable String reviewEffort,
		@Nullable SeverityFilter severityFilter,
		@Nullable Boolean customInstructionsEnabled,
		@Nullable Boolean mcpEnabled,
		@Nullable Boolean crossRepoContextEnabled
) {

	public enum SeverityFilter {
		@JsonProperty("no_filter")
		NO_FILTER, @JsonProperty("low")
		LOW, @JsonProperty("low_and_medium")
		LOW_AND_MEDIUM
	}

}
