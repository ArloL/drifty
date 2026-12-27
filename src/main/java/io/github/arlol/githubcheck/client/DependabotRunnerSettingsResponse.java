package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * @param runnerType text, so that a type GitHub adds is reported and does not
 *                   end the check of the repository
 */
@GitHubEndpoint(
		response = { "GET /repos/{owner}/{repo}/dependabot/runner-settings",
				"PUT /repos/{owner}/{repo}/dependabot/runner-settings" }
)
public record DependabotRunnerSettingsResponse(
		@JsonProperty(required = true) String runnerType,
		@Nullable List<String> runnerLabels,
		@Nullable String runnerGroup
) {

	public DependabotRunnerSettingsResponse {
		runnerLabels = runnerLabels == null ? null : List.copyOf(runnerLabels);
	}

}
