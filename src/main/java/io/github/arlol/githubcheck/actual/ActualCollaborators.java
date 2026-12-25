package io.github.arlol.githubcheck.actual;

import java.util.Map;

import org.jspecify.annotations.Nullable;

/**
 * Who has direct access to a repository: collaborators by login and teams by
 * slug, each with the permission in the config's vocabulary ({@code pull},
 * {@code triage}, {@code moderate}, {@code push}, {@code maintain},
 * {@code admin}), or {@link #unknownRole} for one the config cannot name. A
 * member who reaches the repository through an org role is in neither map.
 */
public record ActualCollaborators(
		Map<String, String> users,
		Map<String, String> teams
) {

	private static final String UNKNOWN_ROLE = "role ";

	public ActualCollaborators {
		users = Map.copyOf(users);
		teams = Map.copyOf(teams);
	}

	/** Worded so that no custom role's name can pass for a permission. */
	public static String unknownRole(String name) {
		return UNKNOWN_ROLE + "\"" + name + "\"";
	}

	public static boolean isUnknownRole(@Nullable String permission) {
		return permission != null && permission.startsWith(UNKNOWN_ROLE);
	}

}
