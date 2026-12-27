package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * One entry of {@code GET /repos/{owner}/{repo}/collaborators}. The five
 * permission booleans are what the access level is read from, unless {@code
 * role_name} is a role they cannot spell: {@code moderate}, or a custom one.
 * Otherwise it is the same thing in GitHub's other vocabulary (read, write).
 */
@GitHubEndpoint(
		response = "GET /repos/{owner}/{repo}/collaborators",
		unmanaged = {
				"email — a collaborator is compared by login and permission; the profile is the user's",
				"name — the profile is the user's, as above" }
)
public record CollaboratorResponse(
		@JsonProperty(required = true) String login,
		String roleName,
		Permissions permissions
) {
}
