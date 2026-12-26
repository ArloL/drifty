package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonInclude;

import org.jspecify.annotations.Nullable;

/**
 * Body of the team PATCH. {@code parent_team_id} is sent even when null: that
 * is how a parent is removed, and omitting it would keep the one GitHub has.
 * The POST does not accept that null, so it uses {@link TeamCreateRequest}. Any
 * other field that is null is left out, and GitHub keeps what it has.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@GitHubEndpoint(
		request = "PATCH /orgs/{org}/teams/{team_slug}",
		unmanaged = {
				"parent_team_slug — drifty resolves a parent to an id and sends parent_team_id, which the same PATCH accepts and which removes a parent when null",
				"permission — deprecated by GitHub; a team's repository access is written per repository, which CollaboratorsDriftGroup does" }
)
public record TeamRequest(
		@Nullable String name,
		@Nullable String description,
		@Nullable String privacy,
		@Nullable String notificationSetting,
		@JsonInclude(JsonInclude.Include.ALWAYS) @Nullable Long parentTeamId
) {
}
