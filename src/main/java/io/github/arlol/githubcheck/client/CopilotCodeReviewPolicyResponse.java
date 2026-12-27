package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

import org.jspecify.annotations.Nullable;

/**
 * @param configuredState null when the organization has set nothing
 * @param effectiveState  what applies, the enterprise's policy considered
 */
@GitHubEndpoint(response = "GET /orgs/{org}/copilot/policies/code-review")
public record CopilotCodeReviewPolicyResponse(
		CopilotCodeReviewPolicyRequest.@Nullable State configuredState,
		@JsonProperty(
				required = true
		) CopilotCodeReviewPolicyRequest.State effectiveState,
		@Nullable Boolean editable,
		@Nullable String managedBy
) {
}
