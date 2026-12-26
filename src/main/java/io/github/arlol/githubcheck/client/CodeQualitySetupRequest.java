package io.github.arlol.githubcheck.client;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/** A field left null is not sent, and GitHub decides it. */
@GitHubEndpoint(
		request = "PATCH /repos/{owner}/{repo}/code-quality/setup",
		unmanaged = {
				"languages — which languages are scanned is left to GitHub's own detection, which changes as a repository does" }
)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record CodeQualitySetupRequest(
		CodeScanningDefaultSetupResponse.@Nullable State state,
		CodeScanningDefaultSetupResponse.@Nullable RunnerType runnerType,
		@Nullable String runnerLabel,
		@Nullable AiFindings aiFindingsOption
) {

	public enum AiFindings {
		@JsonProperty("disabled")
		DISABLED, @JsonProperty("on_push")
		ON_PUSH
	}

}
