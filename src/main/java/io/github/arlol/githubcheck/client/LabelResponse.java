package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

import org.jspecify.annotations.Nullable;

@GitHubEndpoint(
		response = { "GET /repos/{owner}/{repo}/labels",
				"POST /repos/{owner}/{repo}/labels",
				"PATCH /repos/{owner}/{repo}/labels/{name}" },
		unmanaged = {
				"default — GitHub's note on where the label came from, not a setting",
				"archived_by — who archived the label, not a setting" }
)
public record LabelResponse(
		@JsonProperty(required = true) String name,
		@JsonProperty(required = true) String color,
		@Nullable String description,
		@Nullable String archivedAt
) {
}
