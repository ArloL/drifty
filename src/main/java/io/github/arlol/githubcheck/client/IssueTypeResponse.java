package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

import org.jspecify.annotations.Nullable;

@GitHubEndpoint(
		response = { "GET /orgs/{org}/issue-types",
				"POST /orgs/{org}/issue-types",
				"PUT /orgs/{org}/issue-types/{issue_type_id}" },
		strict = {
				"is_enabled — GitHub shows it for every type; read as off or on, a missing one could start a write" }
)
public record IssueTypeResponse(
		long id,
		@JsonProperty(required = true) String name,
		@Nullable String description,
		@Nullable IssueTypeColor color,
		@JsonProperty(required = true) Boolean isEnabled
) {
}
