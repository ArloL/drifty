package io.github.arlol.githubcheck.client;

import java.util.List;

/**
 * {@code GET|PUT .../actions/permissions/selected-actions} of an organization
 * or a repository. Same shape in the response and the request, like
 * {@link WorkflowPermissions}.
 */
@GitHubEndpoint(
		request = { "PUT /orgs/{org}/actions/permissions/selected-actions",
				"PUT /repos/{owner}/{repo}/actions/permissions/selected-actions" },
		response = { "GET /orgs/{org}/actions/permissions/selected-actions",
				"GET /repos/{owner}/{repo}/actions/permissions/selected-actions" }
)
public record SelectedActions(
		boolean githubOwnedAllowed,
		boolean verifiedAllowed,
		List<String> patternsAllowed
) {

	public SelectedActions {
		patternsAllowed = patternsAllowed == null ? List.of()
				: List.copyOf(patternsAllowed);
	}

}
