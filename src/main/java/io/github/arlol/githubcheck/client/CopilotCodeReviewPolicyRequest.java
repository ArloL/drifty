package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

@GitHubEndpoint(request = "PUT /orgs/{org}/copilot/policies/code-review")
public record CopilotCodeReviewPolicyRequest(
		State state
) {

	public enum State {

		@JsonProperty("enabled")
		ENABLED, @JsonProperty("disabled")
		DISABLED;

		public static State of(boolean enabled) {
			return enabled ? ENABLED : DISABLED;
		}

	}

}
