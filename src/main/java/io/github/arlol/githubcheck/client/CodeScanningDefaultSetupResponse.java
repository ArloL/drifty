package io.github.arlol.githubcheck.client;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.annotation.JsonProperty;

@GitHubEndpoint(
		response = "GET /repos/{owner}/{repo}/code-scanning/default-setup",
		unmanaged = {
				"languages — which languages CodeQL scans is GitHub's own detection, which changes as a repository does",
				"schedule — GitHub's own, no request sets it" },
		strict = {
				"state — without it the answer says nothing about the setting" }
)
public record CodeScanningDefaultSetupResponse(
		@JsonProperty(required = true) State state,
		@Nullable QuerySuite querySuite,
		@Nullable ThreatModel threatModel,
		@Nullable RunnerType runnerType,
		@Nullable String runnerLabel
) {

	public boolean isEnabled() {
		return State.NOT_CONFIGURED != state;
	}

	public enum State {
		@JsonProperty("configured")
		CONFIGURED, @JsonProperty("not-configured")
		NOT_CONFIGURED
	}

	public enum QuerySuite {
		@JsonProperty("default")
		DEFAULT, @JsonProperty("extended")
		EXTENDED
	}

	public enum ThreatModel {
		@JsonProperty("remote")
		REMOTE, @JsonProperty("remote_and_local")
		REMOTE_AND_LOCAL
	}

	public enum RunnerType {
		@JsonProperty("standard")
		STANDARD, @JsonProperty("labeled")
		LABELED
	}

}
