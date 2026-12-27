package io.github.arlol.githubcheck.client;

import org.jspecify.annotations.Nullable;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * {@code GET|PUT .../actions/permissions/selected-actions} of an organization
 * or a repository. Same shape in the response and the request, like
 * {@link WorkflowPermissions}.
 * <p>
 * GitHub's description requires none of the fields. One it leaves out is null
 * and left out of the PUT too, rather than sent as a value nobody read.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@GitHubEndpoint(
		request = { "PUT /orgs/{org}/actions/permissions/selected-actions",
				"PUT /repos/{owner}/{repo}/actions/permissions/selected-actions" },
		response = { "GET /orgs/{org}/actions/permissions/selected-actions",
				"GET /repos/{owner}/{repo}/actions/permissions/selected-actions" },
		strict = {
				"github_owned_allowed — an answer without it is no allow list, and read as unset it would be written over; seen in all 26 answers" }
)
public record SelectedActions(
		@JsonProperty(required = true) @Nullable Boolean githubOwnedAllowed,
		@Nullable Boolean verifiedAllowed,
		@Nullable List<String> patternsAllowed
) {

	public SelectedActions {
		patternsAllowed = patternsAllowed == null ? null
				: List.copyOf(patternsAllowed);
	}

}
