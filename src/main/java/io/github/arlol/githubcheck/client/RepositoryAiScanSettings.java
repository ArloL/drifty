package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Whether AI Scan reads a repository's pull requests and the whole repository,
 * and does the latter again every week. The answer may leave out all but
 * {@code prScan}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@GitHubEndpoint(
		request = "PATCH /repos/{owner}/{repo}/code-scanning/ai-scan",
		response = { "GET /repos/{owner}/{repo}/code-scanning/ai-scan",
				"PATCH /repos/{owner}/{repo}/code-scanning/ai-scan" }
)
public record RepositoryAiScanSettings(
		@JsonProperty(required = true) AiScanSettings.@Nullable Scan prScan,
		AiScanSettings.@Nullable Scan repositoryScan,
		AiScanSettings.@Nullable Scan scheduledRepositoryScan
) {
}
