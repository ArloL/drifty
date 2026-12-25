package io.github.arlol.githubcheck.client;

/**
 * Answer of {@code GET
 * /repos/{owner}/{repo}/collaborators/{username}/permission}. {@code role_name}
 * is the highest role from every source, a team or the organization included,
 * and names a custom one.
 */
@GitHubEndpoint(
		response = "GET /repos/{owner}/{repo}/collaborators/{username}/permission",
		unmanaged = {
				"permission — the legacy level, which takes maintain for write and triage for read",
				"user — the account the request already names" }
)
public record CollaboratorPermissionResponse(
		String roleName
) {
}
