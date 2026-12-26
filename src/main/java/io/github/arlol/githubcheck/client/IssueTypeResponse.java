package io.github.arlol.githubcheck.client;

import org.jspecify.annotations.Nullable;

@GitHubEndpoint(
		response = { "GET /orgs/{org}/issue-types",
				"POST /orgs/{org}/issue-types",
				"PUT /orgs/{org}/issue-types/{issue_type_id}" }
)
public record IssueTypeResponse(
		long id,
		String name,
		@Nullable String description,
		@Nullable IssueTypeColor color,
		@Nullable Boolean isEnabled
) {
}
