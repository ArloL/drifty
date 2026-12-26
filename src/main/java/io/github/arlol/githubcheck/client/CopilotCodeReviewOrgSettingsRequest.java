package io.github.arlol.githubcheck.client;

/** @param defaultReviewEffort {@code inherit} clears the organization's own */
@GitHubEndpoint(request = "PATCH /orgs/{org}/copilot/code-review/settings")
public record CopilotCodeReviewOrgSettingsRequest(
		String defaultReviewEffort
) {
}
