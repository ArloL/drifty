package io.github.arlol.githubcheck.actual;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.jspecify.annotations.Nullable;

/**
 * Who has direct access to a repository: collaborators by login and teams by
 * slug, each with the permission in the config's vocabulary ({@code pull},
 * {@code triage}, {@code moderate}, {@code push}, {@code maintain},
 * {@code admin}), or {@link #unknownRole} for any other, a custom one. A member
 * who reaches the repository through an org role is in neither map.
 *
 * @param userRolesRefused why GitHub does not say who has a custom role, or
 *                         null. {@code users} then shows one as a level
 * @param teamRolesRefused likewise for each team it was asked about
 */
public record ActualCollaborators(
		Map<String, String> users,
		Map<String, String> teams,
		@Nullable String userRolesRefused,
		Map<String, String> teamRolesRefused
) {

	private static final String UNKNOWN_ROLE = "role ";

	/** What the schema refuses as the name of a custom role. */
	private static final Set<String> STANDARD_ROLES = Set.of(
			"read",
			"pull",
			"triage",
			"moderate",
			"write",
			"push",
			"maintain",
			"admin",
			"none"
	);

	public ActualCollaborators {
		users = Map.copyOf(users);
		teams = Map.copyOf(teams);
		teamRolesRefused = Map.copyOf(teamRolesRefused);
	}

	public ActualCollaborators(
			Map<String, String> users,
			Map<String, String> teams
	) {
		this(users, teams, null, Map.of());
	}

	/** The same, where GitHub refused to name some roles. */
	public ActualCollaborators refusing(
			@Nullable String userRoles,
			Map<String, String> teamRoles
	) {
		return new ActualCollaborators(users, teams, userRoles, teamRoles);
	}

	/** Worded so that no custom role's name can pass for a permission. */
	public static String unknownRole(String name) {
		return UNKNOWN_ROLE + "\"" + name + "\"";
	}

	public static boolean isUnknownRole(@Nullable String permission) {
		return permission != null && permission.startsWith(UNKNOWN_ROLE);
	}

	/** The name a config can declare as a custom role, null for any other. */
	public static @Nullable String customRole(@Nullable String permission) {
		if (permission == null || !isUnknownRole(permission)) {
			return null;
		}
		String name = permission
				.substring(UNKNOWN_ROLE.length() + 1, permission.length() - 1);
		return name.isEmpty() || !name.equals(name.strip())
				|| STANDARD_ROLES.contains(name.toLowerCase(Locale.ROOT)) ? null
						: name;
	}

}
