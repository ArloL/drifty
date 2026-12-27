package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

import org.jspecify.annotations.Nullable;

@GitHubEndpoint(
		response = "GET /orgs/{org}/organization-roles/{role_id}/users",
		unmanaged = { "name — profile", "email — profile",
				"inherited_from — the teams somebody has the role through, which the role's list of teams has" }
)
public record RoleUserResponse(
		@JsonProperty(required = true) String login,
		@Nullable RoleAssignment assignment
) {
}
