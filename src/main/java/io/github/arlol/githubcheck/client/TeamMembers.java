package io.github.arlol.githubcheck.client;

import java.util.List;

/**
 * @param direct       the team's own members
 * @param ofChildTeams the logins of its child teams' members, some of whom may
 *                     be its own as well
 */
public record TeamMembers(
		List<TeamMember> direct,
		List<String> ofChildTeams
) {

	public TeamMembers {
		direct = List.copyOf(direct);
		ofChildTeams = List.copyOf(ofChildTeams);
	}

}
