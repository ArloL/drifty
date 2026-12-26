package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

import java.util.Set;

/**
 * A team on an organization with its members by role. The description is
 * {@code ""} when GitHub has none and the parent slug null when the team has no
 * parent; the id is what a child team's parent reference wants.
 *
 * @param throughChildTeams who is in the team only as a member of a child team
 */
public record ActualTeam(
		long id,
		String slug,
		String name,
		String description,
		@Nullable String privacy,
		@Nullable String notificationSetting,
		@Nullable String parent,
		Set<String> members,
		Set<String> maintainers,
		Set<String> throughChildTeams
) {

	public ActualTeam {
		members = Set.copyOf(members);
		maintainers = Set.copyOf(maintainers);
		throughChildTeams = Set.copyOf(throughChildTeams);
	}

	/** A team whose child teams add nobody. */
	public ActualTeam(
			long id,
			String slug,
			String name,
			String description,
			@Nullable String privacy,
			@Nullable String notificationSetting,
			@Nullable String parent,
			Set<String> members,
			Set<String> maintainers
	) {
		this(
				id,
				slug,
				name,
				description,
				privacy,
				notificationSetting,
				parent,
				members,
				maintainers,
				Set.of()
		);
	}

}
