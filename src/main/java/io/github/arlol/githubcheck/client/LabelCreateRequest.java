package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonInclude;

import org.jspecify.annotations.Nullable;

/** GitHub cannot create a label archived; that takes the PATCH. */
@JsonInclude(JsonInclude.Include.NON_NULL)
@GitHubEndpoint(request = "POST /repos/{owner}/{repo}/labels")
public record LabelCreateRequest(
		String name,
		@Nullable String color,
		@Nullable String description
) {
}
