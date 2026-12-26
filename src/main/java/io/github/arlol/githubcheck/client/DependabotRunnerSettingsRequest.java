package io.github.arlol.githubcheck.client;

import org.jspecify.annotations.Nullable;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/** GitHub allows neither a label nor a group beside {@code standard}. */
@GitHubEndpoint(
		request = "PUT /repos/{owner}/{repo}/dependabot/runner-settings"
)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record DependabotRunnerSettingsRequest(
		RunnerType runnerType,
		@Nullable List<String> runnerLabels,
		@Nullable String runnerGroup
) {

	public DependabotRunnerSettingsRequest {
		runnerLabels = runnerLabels == null ? null : List.copyOf(runnerLabels);
	}

	public enum RunnerType {
		@JsonProperty("standard")
		STANDARD, @JsonProperty("labeled")
		LABELED
	}

}
