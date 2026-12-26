package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

import org.jspecify.annotations.Nullable;

/**
 * GitHub has no way to change the type.
 *
 * @param options replaces every option of the field. One left out, or sent
 *                without its id, goes, and by GitHub's description may take its
 *                values on the issues along. Null leaves them alone.
 */
@GitHubEndpoint(request = "PATCH /orgs/{org}/issue-fields/{issue_field_id}")
public record IssueFieldUpdateRequest(
		String name,
		@Nullable String description,
		@JsonInclude(
			JsonInclude.Include.NON_NULL
		) @Nullable IssueFieldVisibility visibility,
		@JsonInclude(
			JsonInclude.Include.NON_NULL
		) @Nullable List<Option> options
) {

	public IssueFieldUpdateRequest {
		options = options == null ? null : List.copyOf(options);
	}

	/** @param id null for a new option only */
	public record Option(
			@JsonInclude(JsonInclude.Include.NON_NULL) @Nullable Long id,
			String name,
			@Nullable String description,
			IssueTypeColor color,
			long priority
	) {
	}

}
