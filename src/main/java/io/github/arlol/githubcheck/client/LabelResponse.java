package io.github.arlol.githubcheck.client;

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
		String name,
		String color,
		@Nullable String description,
		@Nullable String archivedAt
) {
}
