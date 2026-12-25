package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonInclude;

import org.jspecify.annotations.Nullable;

/** GitHub keeps what is null here, because it is not sent. */
@JsonInclude(JsonInclude.Include.NON_NULL)
@GitHubEndpoint(request = "PATCH /repos/{owner}/{repo}/labels/{name}")
public record LabelUpdateRequest(
		@Nullable String newName,
		@Nullable String color,
		@Nullable String description,
		@Nullable Boolean archived
) {
}
