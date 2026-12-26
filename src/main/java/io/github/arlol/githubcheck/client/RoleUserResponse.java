package io.github.arlol.githubcheck.client;

import org.jspecify.annotations.Nullable;

@GitHubEndpoint(
		response = "GET /orgs/{org}/organization-roles/{role_id}/users",
		unmanaged = { "name — profile", "email — profile",
				"inherited_from — the teams somebody has the role through, which the role's list of teams has" }
)
public record RoleUserResponse(
		String login,
		@Nullable RoleAssignment assignment
) {
}
