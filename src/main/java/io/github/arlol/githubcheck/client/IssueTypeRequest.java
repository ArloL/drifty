package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonInclude;

import org.jspecify.annotations.Nullable;

/**
 * The PUT replaces the type: a description left out is removed and a colour
 * left out becomes gray (tried on 2026-12-26).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@GitHubEndpoint(
		request = { "POST /orgs/{org}/issue-types",
				"PUT /orgs/{org}/issue-types/{issue_type_id}" }
)
public record IssueTypeRequest(
		String name,
		boolean isEnabled,
		@Nullable String description,
		@Nullable IssueTypeColor color
) {
}
