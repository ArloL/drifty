package io.github.arlol.githubcheck.actual;

import java.util.List;

/**
 * An organization role and who has been given it.
 *
 * @param teams slugs of the teams that have it themselves, not through a parent
 * @param users logins of the people who have it themselves, not through a team
 */
public record ActualOrganizationRole(
		long id,
		String name,
		List<String> teams,
		List<String> users
) {

	public ActualOrganizationRole {
		teams = List.copyOf(teams);
		users = List.copyOf(users);
	}

}
