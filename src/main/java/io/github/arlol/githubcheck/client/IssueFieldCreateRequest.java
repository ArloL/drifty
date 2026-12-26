package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

import org.jspecify.annotations.Nullable;

@JsonInclude(JsonInclude.Include.NON_NULL)
@GitHubEndpoint(request = "POST /orgs/{org}/issue-fields")
public record IssueFieldCreateRequest(
		String name,
		IssueFieldDataType dataType,
		@Nullable String description,
		@Nullable IssueFieldVisibility visibility,
		@Nullable List<Option> options
) {

	public IssueFieldCreateRequest {
		options = options == null ? null : List.copyOf(options);
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record Option(
			String name,
			@Nullable String description,
			IssueTypeColor color,
			long priority
	) {
	}

}
