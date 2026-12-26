package io.github.arlol.githubcheck.client;

/** A direct member of a team, not one of a child team. */
public record TeamMember(
		String login,
		Role role
) {

	/** GitHub's GraphQL names for the two. */
	public enum Role {
		MEMBER, MAINTAINER
	}

}
