package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.actual.ActualOrganizationRole;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.TeamResponse;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Which teams and people have an organization role, such as security manager.
 * Once the config declares any, it is held against every role GitHub has, the
 * ones it does not name too: somebody else with a role is worth knowing.
 * <p>
 * Nobody loses a role, as with every membership: it is reported. Nothing is
 * given out either while the config names a role or a team GitHub does not
 * have, since these rights come right after an owner's.
 */
public class OrgRolesDriftGroup extends DriftGroup<Drifty.OrgGroupName> {

	private static final String NOT_TAKEN_AWAY = "drifty does not take away a role it did not give";

	private final @Nullable Map<String, Drifty.OrganizationRole> desired;
	private final @Nullable Reading<List<ActualOrganizationRole>> actual;
	private final GitHubClient client;
	private final String org;

	/**
	 * @param desired by the role's name, null when undeclared
	 * @param actual  null when {@code desired} is: nobody asked GitHub
	 */
	public OrgRolesDriftGroup(
			@Nullable Map<String, Drifty.OrganizationRole> desired,
			@Nullable Reading<List<ActualOrganizationRole>> actual,
			GitHubClient client,
			String org
	) {
		// Sorted, because Pkl's mapper hands out a HashMap.
		this.desired = desired == null ? null : new TreeMap<>(desired);
		this.actual = actual;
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
		Map<String, ActualOrganizationRole> byName = roles.stream()
				.collect(
						Collectors.toMap(
								ActualOrganizationRole::name,
								role -> role,
								(first, _) -> first,
								TreeMap::new
						)
				);
		var fixes = new ArrayList<DriftFix>();
		var grants = new ArrayList<Grant>();
		wanted.forEach((name, holders) -> {
			ActualOrganizationRole role = byName.get(name);
			if (role == null) {
				String reason = "no such organization role, only "
						+ String.join(", ", byName.keySet());
				fixes.add(
						DriftFix.reported(
								new DriftItem.OutOfReach(name, reason),
								reason
						)
				);
				return;
			}
			Names.without(holders.teams, role.teams())
					.forEach(slug -> grants.add(new Grant(role, slug, true)));
			Names.without(holders.users, role.users())
					.forEach(
							login -> grants.add(new Grant(role, login, false))
					);
		});

		List<DriftItem> missing = grants.stream().map(Grant::item).toList();
		if (!missing.isEmpty()) {
			fixes.add(
					fixes.isEmpty() ? new DriftFix(missing, () -> give(grants))
							: DriftFix.reported(
									missing,
									"drifty gives out no role while the config names one GitHub does not have"
							)
			);
		}
		byName.forEach((name, role) -> {
			Drifty.OrganizationRole holders = wanted.get(name);
			Names.without(
					role.teams(),
					holders == null ? List.of() : holders.teams
			)
					.stream()
					.sorted()
					.forEach(
							slug -> fixes
									.add(extra(new Grant(role, slug, true)))
					);
			Names.without(
					role.users(),
					holders == null ? List.of() : holders.users
			)
					.stream()
					.sorted()
					.forEach(
							login -> fixes
									.add(extra(new Grant(role, login, false)))
					);
		});
		return fixes;
	}

	private static DriftFix extra(Grant grant) {
		return DriftFix.reported(
				new DriftItem.SectionExtra(grant.path()),
				NOT_TAKEN_AWAY
		);
	}

	/**
	 * The teams are looked up only now, since an earlier group of this run may
	 * have created one.
	 */
	private FixResult give(List<Grant> grants) {
		Set<String> unknown = unknownTeams(grants);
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
				grant.give(client, org);
			} catch (GitHubApiException e) {
				unfixed.add(
						new FixResult.Unfixed(grant.item(), e.getMessage())
				);
			}
		}
		return new FixResult(unfixed);
	}

	private Set<String> unknownTeams(List<Grant> grants) {
		List<String> wanted = grants.stream()
				.filter(Grant::team)
				.map(Grant::holder)
				.toList();
		return wanted.isEmpty() ? Set.of()
				: Names.without(
						wanted,
						client.listOrgTeams(org)
								.stream()
								.map(TeamResponse::slug)
								.toList()
				);
	}

	/** One role for one team or person. */
	private record Grant(
			ActualOrganizationRole role,
			String holder,
			boolean team
	) {

		private String path() {
			return role.name() + (team ? ".teams." : ".users.") + holder;
		}

		private DriftItem item() {
			return new DriftItem.SectionMissing(path());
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
