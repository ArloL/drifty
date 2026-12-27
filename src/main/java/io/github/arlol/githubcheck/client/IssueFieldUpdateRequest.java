package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

import org.jspecify.annotations.Nullable;

/**
 * GitHub has no way to change the type.
 *
 * @param options replaces every option of the field. One left out is deleted,
 *                and its value disappears from the issues. One GitHub has, sent
 *                without its id, is refused with a 422 (tried on 2026-12-27).
 *                Null leaves them alone.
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

	/**
	 * @param id          null for a new option only
	 * @param description null keeps the one GitHub has, "" removes it. The
	 *                    field's own goes with null
	 */
	public record Option(
			@JsonInclude(JsonInclude.Include.NON_NULL) @Nullable Long id,
			String name,
			@Nullable String description,
			IssueTypeColor color,
			long priority
	) {
	}

}
