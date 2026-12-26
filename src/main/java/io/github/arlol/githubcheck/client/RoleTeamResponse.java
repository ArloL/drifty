package io.github.arlol.githubcheck.client;

import org.jspecify.annotations.Nullable;

@GitHubEndpoint(
		response = "GET /orgs/{org}/organization-roles/{role_id}/teams",
		unmanaged = {
				"name — the team's own settings are read with the teams; its slug is what names it here",
				"description — as above", "privacy — as above",
				"notification_setting — as above", "permission — as above",
				"permissions — as above", "parent — as above" }
)
public record RoleTeamResponse(
		String slug,
		@Nullable RoleAssignment assignment
) {
}
