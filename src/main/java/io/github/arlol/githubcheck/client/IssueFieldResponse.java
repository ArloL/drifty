package io.github.arlol.githubcheck.client;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;

import org.jspecify.annotations.Nullable;

/** GitHub lists the options by name; {@code priority} is their order. */
@GitHubEndpoint(
		response = { "GET /orgs/{org}/issue-fields",
				"POST /orgs/{org}/issue-fields",
				"PATCH /orgs/{org}/issue-fields/{issue_field_id}" },
		unmanaged = { "options.created_at — a timestamp, not a setting",
				"options.updated_at — a timestamp, not a setting" }
)
public record IssueFieldResponse(
		long id,
		@JsonProperty(required = true) String name,
		@Nullable String description,
		@JsonProperty(required = true) IssueFieldDataType dataType,
		@Nullable IssueFieldVisibility visibility,
		@Nullable List<Option> options
) {

	public IssueFieldResponse {
		options = options == null ? null : List.copyOf(options);
	}

	/** Colors are the issue types'. */
	public record Option(
			long id,
			@JsonProperty(required = true) String name,
			@Nullable String description,
			@Nullable IssueTypeColor color,
			@Nullable Long priority
	) {
	}

}
