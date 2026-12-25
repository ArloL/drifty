package io.github.arlol.githubcheck.client;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.annotation.JsonInclude;

/** A field left null is not sent, and GitHub decides it. */
@GitHubEndpoint(
		request = "PATCH /repos/{owner}/{repo}/code-scanning/default-setup",
		unmanaged = {
				"languages — which languages CodeQL scans is left to GitHub's own detection, which changes as a repository does" }
)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record CodeScanningDefaultSetupRequest(
		CodeScanningDefaultSetupResponse.State state,
		CodeScanningDefaultSetupResponse.@Nullable QuerySuite querySuite,
		CodeScanningDefaultSetupResponse.@Nullable ThreatModel threatModel,
		CodeScanningDefaultSetupResponse.@Nullable RunnerType runnerType,
		@Nullable String runnerLabel
) {

	public CodeScanningDefaultSetupRequest(
			CodeScanningDefaultSetupResponse.State state
	) {
		this(state, null, null, null, null);
	}

}
