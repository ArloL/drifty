package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

import org.jspecify.annotations.Nullable;

/**
 * {@code GET .../code-quality/setup}. The enums of
 * {@link CodeQualitySetupRequest} as GitHub spells them. Text, so that a value
 * drifty does not know fails no repository.
 */
@GitHubEndpoint(
		response = "GET /repos/{owner}/{repo}/code-quality/setup",
		unmanaged = {
				"languages — which languages are scanned is GitHub's own detection, which changes as a repository does",
				"schedule — GitHub's own, no request sets it" },
		strict = {
				"state — without it the answer says nothing about the setting" }
)
public record CodeQualitySetupResponse(
		@JsonProperty(required = true) String state,
		@Nullable String runnerType,
		@Nullable String runnerLabel,
		@Nullable String aiFindingsOption
) {
}
