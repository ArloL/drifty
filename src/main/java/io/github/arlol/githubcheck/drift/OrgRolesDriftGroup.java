package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.actual.ActualOrganizationRole;
import io.github.arlol.githubcheck.actual.ActualTeam;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.TeamMember;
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
 * For the same reason a team waits for its role while it, or a team below it,
 * has an entry and members the config does not declare: the people of child
 * teams get the role too. In a team without an entry only somebody the run
 * reports as an undeclared member of the organization counts, or the role would
 * wait for people no run reports.
 */
public class OrgRolesDriftGroup extends DriftGroup<Drifty.OrgGroupName> {

	private static final String NOT_ALL_ROLES = "drifty gives out no role while the config names one GitHub does not have, or has more than once";

	private static final String NOT_TAKEN_AWAY = "drifty does not take away a role it did not give";

	private final @Nullable Map<String, Drifty.OrganizationRole> desired;
	private final @Nullable Reading<List<ActualOrganizationRole>> actual;
	private final Map<String, Drifty.Team> declaredTeams;
	private final Map<String, ActualTeam> actualTeams;
	private final Set<String> undeclaredMembers;
	private final Drifty.@Nullable OrgGroupName unread;
	private final GitHubClient client;
	private final String org;

	/**
	 * @param desired           by the role's name, null when undeclared
	 * @param actual            null when {@code desired} is: nobody asked
	 *                          GitHub
	 * @param teams             by slug, those whose people this run compares
	 * @param undeclaredMembers of the organization, whom this run reports
	 * @param unread            the group that would say who is in a team or is
	 *                          undeclared, if drifty could not read GitHub's
	 *                          answer
	 */
	public OrgRolesDriftGroup(
			@Nullable Map<String, Drifty.OrganizationRole> desired,
			@Nullable Reading<List<ActualOrganizationRole>> actual,
			Map<String, Drifty.Team> teams,
			List<ActualTeam> actualTeams,
			Set<String> undeclaredMembers,
			Drifty.@Nullable OrgGroupName unread,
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
		this.undeclaredMembers = Names.set(undeclaredMembers);
		this.unread = unread;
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
		boolean allThere = byName.keySet().containsAll(wanted.keySet());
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
				var item = new DriftItem.OutOfReach(name, reason);
				fixes.add(
						named.isEmpty() ? DriftFix.failed(item, reason)
								: DriftFix.reported(item, reason)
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
					unread != null && grants.stream().anyMatch(Grant::team)
							? DriftFix.failed(
									missing,
									"not given while drifty cannot read "
											+ unread
											+ ", which may name undeclared members of the teams"
							)
							: fixes.isEmpty() ? new DriftFix(
									missing,
									() -> give(grants),
									grants.stream()
											.anyMatch(
													grant -> grant
															.held() == null
											)
							)
									: allThere ? DriftFix.reported(
											missing,
											NOT_ALL_ROLES
									) : DriftFix.failed(missing, NOT_ALL_ROLES)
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
				Held held = grant.team() ? heldNow(grant.holder(), parents)
						: null;
				if (held != null) {
					unfixed.add(
							!held.misplaced()
									&& held.reason().equals(grant.held())
											? FixResult.Unfixed.leftAlone(
													grant.item(),
													held.reason()
											)
											: new FixResult.Unfixed(
													grant.item(),
													held.reason()
											)
					);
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
		if (!actualTeams.containsKey(slug)) {
			return null;
		}
		var parents = new HashMap<String, @Nullable String>();
		actualTeams.values()
				.forEach(any -> parents.put(any.slug(), any.parent()));
		Held held = held(slug, parents, team -> {
			ActualTeam there = Objects.requireNonNull(
					actualTeams.get(team),
					"the family comes from these teams"
			);
			return Stream.of(there.members(), there.maintainers())
					.flatMap(Set::stream)
					.toList();
		});
		return held == null ? null : held.reason();
	}

	/**
	 * The teams' own fixes have run and may have changed who is in it, by a new
	 * member or by a child team it has now.
	 */
	private @Nullable Held heldNow(
			String slug,
			Map<String, @Nullable String> parents
	) {
		return held(
				slug,
				parents,
				team -> client.getTeamMembers(org, team)
						.direct()
						.stream()
						.map(TeamMember::login)
						.toList()
		);
	}

	/**
	 * @param misplaced whether that is over a team which is not where the
	 *                  config puts it, so that a move may have failed. Then the
	 *                  role counts as failed too
	 */
	private record Held(
			String reason,
			boolean misplaced
	) {
	}

	/**
	 * Why a team gets no role, null if it does. Somebody holds it back if no
	 * entry from their team up to this one, nor one below theirs, names them,
	 * or if the run reports them as an undeclared member of the organization.
	 *
	 * @param parents by the slug of each team GitHub has
	 * @param members the direct ones of a team, asked for only if they count
	 */
	private @Nullable Held held(
			String slug,
			Map<String, @Nullable String> parents,
			Function<String, List<String>> members
	) {
		var strangers = new ArrayList<String>();
		var misplaced = new AtomicBoolean();
		var all = family(slug, parents);
		all.forEach((team, elsewhere) -> {
			boolean compared = declaredTeams.containsKey(team);
			if (!compared && undeclaredMembers.isEmpty()) {
				return;
			}
			var line = new LinkedHashMap<String, @Nullable String>(all);
			line.keySet()
					.removeIf(
							other -> !family(other, parents).containsKey(team)
									&& !family(team, parents).containsKey(other)
					);
			String where = elsewhere == null || elsewhere.startsWith(team + ",")
					? Objects.requireNonNullElse(elsewhere, team)
					: team + ", below " + elsewhere;
			List<String> people = members.apply(team);
			Set<String> unnamed = compared
					? Names.without(people, declaredPeople(line))
					: Set.of();
			for (String login : people) {
				if (undeclaredMembers.contains(login)) {
					strangers.add(
							login + " (" + where + ", missing from members)"
					);
				} else if (unnamed.contains(login)) {
					strangers.add(login + " (" + where + ")");
				} else {
					continue;
				}
				if (elsewhere != null) {
					misplaced.set(true);
				}
			}
		});
		return strangers.isEmpty() ? null
				: new Held(
						"not given while it or a team below it has undeclared members: "
								+ strangers.stream()
										.sorted()
										.collect(Collectors.joining(", ")),
						misplaced.get()
				);
	}

	/**
	 * The team and every team below it on GitHub. An entry that places its team
	 * elsewhere declares nobody for the ones above, and neither does any below
	 * it: a move that fails, or is only reported, must not give them the role.
	 *
	 * @return by slug, with that place where there is one
	 */
	private Map<String, @Nullable String> family(
			String slug,
			Map<String, @Nullable String> parents
	) {
		var family = new LinkedHashMap<String, @Nullable String>();
		family.put(slug, null);
		var left = new ArrayDeque<>(List.of(slug));
		while (!left.isEmpty()) {
			String above = left.remove();
			parents.forEach((team, parent) -> {
				if (Names.same(parent, above) && !family.containsKey(team)) {
					String elsewhere = family.get(above);
					family.put(
							team,
							elsewhere == null ? elsewhere(team, above)
									: elsewhere
					);
					left.add(team);
				}
			});
		}
		return family;
	}

	private @Nullable String elsewhere(String team, String parent) {
		Drifty.Team entry = declaredTeams.get(team);
		return entry == null || Names.same(entry.parent, parent) ? null
				: team + ", which the config does not put under " + parent;
	}

	private List<String> declaredPeople(Map<String, @Nullable String> family) {
		return family.entrySet()
				.stream()
				.filter(team -> team.getValue() == null)
				.map(team -> declaredTeams.get(team.getKey()))
				.filter(Objects::nonNull)
				.flatMap(
						entry -> Stream.concat(
								entry.members.stream(),
								entry.maintainers.stream()
						)
				)
				.toList();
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
