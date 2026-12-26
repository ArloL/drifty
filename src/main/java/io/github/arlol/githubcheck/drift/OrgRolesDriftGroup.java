package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.actual.ActualOrganizationRole;
import io.github.arlol.githubcheck.actual.ActualTeam;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.TeamMember;
import io.github.arlol.githubcheck.client.TeamMembers;
import io.github.arlol.githubcheck.client.TeamResponse;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Which teams and people have an organization role, such as security manager.
 * Once the config declares any, it is held against every role GitHub has, the
 * ones it does not name too: somebody else with a role is worth knowing.
 * <p>
 * Nobody loses a role, as with every membership: it is reported. Nothing is
 * given out either while the config names a role or a team GitHub does not
 * have, or a role it has twice, since these rights come right after an owner's.
 * For the same reason a team waits for its role while it has people no entry
 * declares: those of its child teams get the role too, and count as declared
 * where their own team's entry names them.
 */
public class OrgRolesDriftGroup extends DriftGroup<Drifty.OrgGroupName> {

	private static final String NOT_TAKEN_AWAY = "drifty does not take away a role it did not give";

	private final @Nullable Map<String, Drifty.OrganizationRole> desired;
	private final @Nullable Reading<List<ActualOrganizationRole>> actual;
	private final Map<String, Drifty.Team> declaredTeams;
	private final Map<String, ActualTeam> actualTeams;
	private final GitHubClient client;
	private final String org;

	/**
	 * @param desired by the role's name, null when undeclared
	 * @param actual  null when {@code desired} is: nobody asked GitHub
	 * @param teams   by slug, those whose people this run compares
	 */
	public OrgRolesDriftGroup(
			@Nullable Map<String, Drifty.OrganizationRole> desired,
			@Nullable Reading<List<ActualOrganizationRole>> actual,
			Map<String, Drifty.Team> teams,
			List<ActualTeam> actualTeams,
			GitHubClient client,
			String org
	) {
		// Sorted, because Pkl's mapper hands out a HashMap.
		this.desired = desired == null ? null : new TreeMap<>(desired);
		this.actual = actual;
		this.declaredTeams = Names.map(teams);
		this.actualTeams = Names.map(
				actualTeams.stream()
						.collect(
								Collectors.toMap(
										ActualTeam::slug,
										team -> team,
										(first, _) -> first
								)
						)
		);
		this.client = client;
		this.org = org;
	}

	@Override
	public Drifty.OrgGroupName name() {
		return Drifty.OrgGroupName.ORG_ROLES;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		var wanted = desired;
		if (wanted == null || actual == null) {
			return List.of();
		}
		return actual.fold(
				roles -> compare(wanted, roles),
				reason -> List.of(
						DriftFix.reported(
								new DriftItem.Unavailable(
										"",
										wanted.keySet(),
										reason
								),
								reason
						)
				)
		);
	}

	private List<DriftFix> compare(
			Map<String, Drifty.OrganizationRole> wanted,
			List<ActualOrganizationRole> roles
	) {
		Map<String, List<ActualOrganizationRole>> byName = roles.stream()
				.sorted(Comparator.comparingLong(ActualOrganizationRole::id))
				.collect(
						Collectors.groupingBy(
								ActualOrganizationRole::name,
								TreeMap::new,
								Collectors.toList()
						)
				);
		var fixes = new ArrayList<DriftFix>();
		var grants = new ArrayList<Grant>();
		wanted.forEach((name, holders) -> {
			var named = byName.getOrDefault(name, List.of());
			if (named.size() != 1) {
				String reason = named.isEmpty()
						? "no such organization role, only "
								+ String.join(", ", byName.keySet())
						: "GitHub has " + named.size()
								+ " organization roles of this name, with the ids "
								+ named.stream()
										.map(role -> String.valueOf(role.id()))
										.collect(Collectors.joining(", "));
				fixes.add(
						DriftFix.reported(
								new DriftItem.OutOfReach(name, reason),
								reason
						)
				);
				return;
			}
			ActualOrganizationRole role = named.getFirst();
			Names.without(holders.teams, role.teams())
					.forEach(
							slug -> grants.add(
									new Grant(
											role,
											slug,
											true,
											heldBefore(slug)
									)
							)
					);
			Names.without(holders.users, role.users())
					.forEach(
							login -> grants
									.add(new Grant(role, login, false, null))
					);
		});

		List<DriftItem> missing = grants.stream().map(Grant::item).toList();
		if (!missing.isEmpty()) {
			fixes.add(
					fixes.isEmpty()
							? new DriftFix(
									missing,
									() -> give(grants),
									grants.stream()
											.anyMatch(
													grant -> grant
															.held() == null
											)
							)
							: DriftFix.reported(
									missing,
									"drifty gives out no role while the config names one GitHub does not have, or has more than once"
							)
			);
		}
		byName.forEach((name, named) -> {
			if (named.size() == 1) {
				fixes.addAll(extras(name, named.getFirst(), wanted.get(name)));
				return;
			}
			// Which of them the config means is unknown, so none is declared.
			for (ActualOrganizationRole role : named) {
				fixes.addAll(extras(name + " (" + role.id() + ")", role, null));
			}
		});
		return fixes;
	}

	private static List<DriftFix> extras(
			String label,
			ActualOrganizationRole role,
			Drifty.@Nullable OrganizationRole declared
	) {
		Set<String> teams = Names.without(
				role.teams(),
				declared == null ? List.of() : declared.teams
		);
		Set<String> users = Names.without(
				role.users(),
				declared == null ? List.of() : declared.users
		);
		return Stream.concat(
				teams.stream().sorted().map(slug -> label + ".teams." + slug),
				users.stream().sorted().map(login -> label + ".users." + login)
		).map(OrgRolesDriftGroup::extra).toList();
	}

	private static DriftFix extra(String path) {
		return DriftFix
				.reported(new DriftItem.SectionExtra(path), NOT_TAKEN_AWAY);
	}

	/**
	 * The teams are looked up only now, since an earlier group of this run may
	 * have created one.
	 */
	private FixResult give(List<Grant> grants) {
		List<String> wanted = grants.stream()
				.filter(Grant::team)
				.map(Grant::holder)
				.toList();
		List<TeamResponse> teams = wanted.isEmpty() ? List.of()
				: client.listOrgTeams(org);
		Set<String> unknown = Names.without(
				wanted,
				teams.stream().map(TeamResponse::slug).toList()
		);
		var parents = new HashMap<String, @Nullable String>();
		for (TeamResponse team : teams) {
			parents.put(
					team.slug(),
					team.parent() == null ? null : team.parent().slug()
			);
		}
		var unfixed = new ArrayList<FixResult.Unfixed>();
		for (Grant grant : grants) {
			if (!unknown.isEmpty()) {
				unfixed.add(
						new FixResult.Unfixed(
								grant.item(),
								"drifty gives out no role while the config names a team "
										+ org + " does not have: "
										+ String.join(", ", unknown)
						)
				);
				continue;
			}
			try {
				String held = grant.team() ? heldNow(grant.holder(), parents)
						: null;
				if (held != null) {
					unfixed.add(new FixResult.Unfixed(grant.item(), held));
					continue;
				}
				grant.give(client, org);
			} catch (GitHubApiException e) {
				unfixed.add(
						new FixResult.Unfixed(grant.item(), e.getMessage())
				);
			}
		}
		return new FixResult(unfixed);
	}

	/** By what the check has read. A team still to be created is not in it. */
	private @Nullable String heldBefore(String slug) {
		ActualTeam team = actualTeams.get(slug);
		if (team == null) {
			return null;
		}
		var parents = new HashMap<String, @Nullable String>();
		actualTeams.values()
				.forEach(any -> parents.put(any.slug(), any.parent()));
		return held(
				entries(slug, parents),
				Stream.of(
						team.members(),
						team.maintainers(),
						team.throughChildTeams()
				).flatMap(Set::stream).toList()
		);
	}

	/**
	 * The teams' own fixes have run and may have changed who is in it, by a new
	 * member or by a child team it has now.
	 */
	private @Nullable String heldNow(
			String slug,
			Map<String, @Nullable String> parents
	) {
		List<Drifty.Team> entries = entries(slug, parents);
		if (entries.isEmpty()) {
			return null;
		}
		TeamMembers people = client.getTeamMembers(org, slug);
		return held(
				entries,
				Stream.concat(
						people.direct().stream().map(TeamMember::login),
						people.ofChildTeams().stream()
				).toList()
		);
	}

	/**
	 * What the config declares of a team and of every team below it.
	 *
	 * @param parents by the slug of each team GitHub has
	 */
	private List<Drifty.Team> entries(
			String slug,
			Map<String, @Nullable String> parents
	) {
		var family = new ArrayList<>(List.of(slug));
		// Grows while it is read, so that children of children are found too.
		for (int i = 0; i < family.size(); i++) {
			String above = family.get(i);
			parents.forEach((team, parent) -> {
				if (Names.same(parent, above)) {
					family.add(team);
				}
			});
		}
		var entries = new ArrayList<Drifty.Team>();
		for (String team : family) {
			Drifty.Team entry = declaredTeams.get(team);
			if (entry != null) {
				entries.add(entry);
			}
		}
		return entries;
	}

	/**
	 * Why a team with these people gets no role, null if it does. Without an
	 * entry nothing says who belongs there.
	 */
	private static @Nullable String held(
			List<Drifty.Team> entries,
			List<String> people
	) {
		if (entries.isEmpty()) {
			return null;
		}
		Set<String> strangers = Names.without(
				people,
				entries.stream()
						.flatMap(
								entry -> Stream.concat(
										entry.members.stream(),
										entry.maintainers.stream()
								)
						)
						.toList()
		);
		return strangers.isEmpty() ? null
				: "not given while it has people whom neither its own entry under teams nor that of a team below it declares: "
						+ strangers.stream()
								.sorted()
								.collect(Collectors.joining(", "));
	}

	/**
	 * One role for one team or person.
	 *
	 * @param held why the check expects it not to be given, if it does
	 */
	private record Grant(
			ActualOrganizationRole role,
			String holder,
			boolean team,
			@Nullable String held
	) {

		private DriftItem item() {
			String path = role.name() + (team ? ".teams." : ".users.") + holder;
			return held == null ? new DriftItem.SectionMissing(path)
					: new DriftItem.OutOfReach(path, held);
		}

		private void give(GitHubClient client, String org) {
			if (team) {
				client.giveTeamOrganizationRole(org, holder, role.id());
			} else {
				client.giveUserOrganizationRole(org, holder, role.id());
			}
		}

	}

}
