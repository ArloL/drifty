package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.actual.ActualCollaborators;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Who has direct access to a repository. A missing or drifted collaborator is
 * one PUT, which invites a user who is not yet in and is idempotent for one who
 * is; a pending invitation appears in no listing, so the entry stays missing
 * until it is accepted. Team access is written through the organization's team
 * endpoint, which is why a repository under a personal account cannot name a
 * team. Anyone on GitHub the config does not list is reported and left in
 * place.
 * <p>
 * Nor is a custom role replaced by a standard one: the config may only repeat
 * the level an export saw in its place. The listing can show a custom role as a
 * level, so in an organization the fix asks for the role's name before it
 * changes one. That misses a custom role under a higher standard one from a
 * team or the organization.
 * <p>
 * A declared custom role is written only if the organization has it, because
 * GitHub does not document what it does with an unknown name. GitHub names the
 * highest role alone, so the fix reads it again: one that something higher
 * hides is reported on every run and never as fixed.
 * <p>
 * The account that owns the repository is not one of them: {@code ActualTypes}
 * drops it from the listing, and a config that names it is reported as the
 * config error it is rather than turned into a PUT GitHub answers 422.
 */
public class CollaboratorsDriftGroup extends DriftGroup<Drifty.GroupName> {

	private static final String UNKNOWN_ROLE = "drifty does not replace a role that may be custom with a standard one; change it on GitHub, or declare it in ";
	private static final String CUSTOM_USERS = "collaboratorCustomRoles";
	private static final String CUSTOM_TEAMS = "teamCustomRoles";

	/**
	 * @param shown as {@link ActualCollaborators} has it, so that no custom
	 *              role passes for a standard one
	 * @param sent  as GitHub takes it
	 */
	private record Wanted(
			String shown,
			String sent
	) {

		boolean custom() {
			return ActualCollaborators.isUnknownRole(shown);
		}

	}

	private final Map<String, Wanted> users;
	private final Map<String, Wanted> teams;
	private final ActualCollaborators actual;
	private final boolean organizationOwned;
	private final GitHubClient client;
	private final RepoRef ref;

	/** The organization's custom roles, once a fix has asked for them. */
	private @Nullable List<String> customRoles;

	public CollaboratorsDriftGroup(
			Map<String, Drifty.CollaboratorPermission> users,
			Map<String, Drifty.CollaboratorPermission> teams,
			Map<String, String> customUsers,
			Map<String, String> customTeams,
			@Nullable ActualCollaborators actual,
			boolean organizationOwned,
			GitHubClient client,
			RepoRef ref
	) {
		this.users = wanted(users, customUsers);
		this.teams = wanted(teams, customTeams);
		this.actual = actual == null
				? new ActualCollaborators(Map.of(), Map.of())
				: actual;
		this.organizationOwned = organizationOwned;
		this.client = client;
		this.ref = ref;
	}

	private static Map<String, Wanted> wanted(
			Map<String, Drifty.CollaboratorPermission> standard,
			Map<String, String> custom
	) {
		var wanted = new LinkedHashMap<String, Wanted>();
		standard.forEach(
				(name, permission) -> wanted.put(
						name,
						new Wanted(permission.toString(), permission.toString())
				)
		);
		custom.forEach(
				(name, role) -> wanted.put(
						name,
						new Wanted(ActualCollaborators.unknownRole(role), role)
				)
		);
		return Collections.unmodifiableMap(wanted);
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.COLLABORATORS;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		var fixes = new ArrayList<DriftFix>();

		Map<String, String> actualUsers = Names.map(actual.users());
		for (var entry : users.entrySet()) {
			String login = entry.getKey();
			Wanted wanted = entry.getValue();
			if (Names.same(login, ref.owner())) {
				fixes.add(
						DriftFix.reported(
								new DriftItem.FieldMismatch(
										login,
										wanted.shown(),
										null
								),
								"the account that owns a repository is its admin and cannot be a collaborator"
						)
				);
				continue;
			}
			if (wanted.custom() && !organizationOwned) {
				fixes.add(
						DriftFix.reported(
								new DriftItem.FieldMismatch(
										login,
										wanted.shown(),
										actualUsers.get(login)
								),
								"only a repository an organization owns has custom roles"
						)
				);
				continue;
			}
			String refused = actual.userRolesRefused();
			if (wanted.custom() && refused != null) {
				fixes.add(unavailable(login, wanted, refused));
				continue;
			}
			String got = actualUsers.get(login);
			DriftItem item = userDrift(login, wanted, got);
			if (item == null) {
				continue;
			}
			if (!wanted.custom() && ActualCollaborators.isUnknownRole(got)) {
				fixes.add(DriftFix.reported(item, UNKNOWN_ROLE + CUSTOM_USERS));
				continue;
			}
			fixes.add(new DriftFix(item, () -> {
				String refusal = wanted.custom() ? noSuchRole(wanted.sent())
						: got == null ? null : refusal(login);
				if (refusal != null) {
					return FixResult.unfixed(item, refusal);
				}
				boolean invited = client.addCollaborator(
						ref.owner(),
						ref.name(),
						login,
						wanted.sent()
				);
				// Until it is accepted there is no role to read.
				if (!wanted.custom() || invited) {
					return FixResult.success();
				}
				return confirmed(
						item,
						wanted,
						role(login),
						"a team, the organization's base permission, an organization role or being an organization owner"
				);
			}));
		}
		for (String login : Names
				.without(actualUsers.keySet(), users.keySet())) {
			fixes.add(reported(login, "collaborators"));
		}

		Map<String, String> actualTeams = Names.map(actual.teams());
		Map<String, String> refusedTeams = Names.map(actual.teamRolesRefused());
		for (var entry : teams.entrySet()) {
			String slug = entry.getKey();
			Wanted wanted = entry.getValue();
			String path = "teams." + slug;
			if (!organizationOwned) {
				var item = new DriftItem.FieldMismatch(
						path,
						wanted.shown(),
						null
				);
				fixes.add(
						DriftFix.reported(
								item,
								"a repository under a personal account cannot grant a team access"
						)
				);
				continue;
			}
			String refused = refusedTeams.get(slug);
			if (wanted.custom() && refused != null) {
				fixes.add(unavailable(path, wanted, refused));
				continue;
			}
			String got = actualTeams.get(slug);
			DriftItem item = got == null ? new DriftItem.SectionMissing(path)
					: ocompare(path, wanted.shown(), got).orElse(null);
			if (item == null) {
				continue;
			}
			if (!wanted.custom() && ActualCollaborators.isUnknownRole(got)) {
				fixes.add(DriftFix.reported(item, UNKNOWN_ROLE + CUSTOM_TEAMS));
				continue;
			}
			fixes.add(new DriftFix(item, () -> {
				String refusal = wanted.custom() ? noSuchRole(wanted.sent())
						: null;
				if (refusal != null) {
					return FixResult.unfixed(item, refusal);
				}
				client.setTeamRepositoryPermission(
						ref.owner(),
						slug,
						ref.owner(),
						ref.name(),
						wanted.sent()
				);
				if (!wanted.custom()) {
					return FixResult.success();
				}
				return confirmed(
						item,
						wanted,
						ActualTypes.teamRole(
								client.getTeamRepositoryRole(slug, ref)
						),
						"a parent team"
				);
			}));
		}
		for (String slug : Names
				.without(actualTeams.keySet(), teams.keySet())) {
			fixes.add(reported("teams." + slug, "teams"));
		}

		return fixes;
	}

	/**
	 * GitHub names the highest role from every source, so a standard one can
	 * hide the declared role. The report says so, as a check cannot tell.
	 */
	private static @Nullable DriftItem userDrift(
			String login,
			Wanted wanted,
			@Nullable String got
	) {
		if (got == null) {
			return new DriftItem.SectionMissing(login);
		}
		if (wanted.shown().equals(got)) {
			return null;
		}
		return new DriftItem.FieldMismatch(
				login,
				wanted.shown(),
				wanted.custom() ? got + " (the highest role from any source)"
						: got
		);
	}

	/** Why the custom role is not written; a failed read throws. */
	private @Nullable String noSuchRole(String role) {
		if (customRoles == null) {
			customRoles = client.getCustomRepositoryRoles(ref.owner());
		}
		if (customRoles.contains(role)) {
			return null;
		}
		return ref.owner() + " has no custom repository role \"" + role
				+ "\"; GitHub lists "
				+ (customRoles.isEmpty() ? "none"
						: customRoles.stream()
								.sorted()
								.collect(
										Collectors.joining("\", \"", "\"", "\"")
								));
	}

	private static FixResult confirmed(
			DriftItem item,
			Wanted wanted,
			@Nullable String got,
			String elsewhere
	) {
		if (wanted.shown().equals(got)) {
			return FixResult.success();
		}
		if (ActualCollaborators.unknownRole("none").equals(got)) {
			return FixResult.unfixed(
					item,
					"GitHub took the role and answers none: the invitation has not been accepted yet"
			);
		}
		return FixResult.unfixed(
				item,
				got == null
						? "GitHub took the role and does not say which one applies"
						: "GitHub took the role and still answers " + got
								+ ", the highest one: " + elsewhere
								+ " may give more, which hides the declared role"
		);
	}

	private @Nullable String role(String login) {
		return ActualTypes.collaboratorRole(
				client.getCollaboratorPermission(ref.owner(), ref.name(), login)
		);
	}

	/** Why the role somebody has must stay; a failed read throws. */
	private @Nullable String refusal(String login) {
		if (!organizationOwned) {
			return null;
		}
		String role = role(login);
		if (role == null) {
			return "GitHub does not say which role would be replaced";
		}
		return ActualCollaborators.isUnknownRole(role)
				? "GitHub answers " + role
						+ ", possibly from a team or the organization; "
						+ UNKNOWN_ROLE + CUSTOM_USERS
				: null;
	}

	private static DriftFix unavailable(
			String path,
			Wanted wanted,
			String reason
	) {
		return DriftFix.reported(
				new DriftItem.Unavailable(path, wanted.shown(), reason),
				reason
		);
	}

	private static DriftFix reported(String path, String what) {
		return DriftFix.reported(
				new DriftItem.SectionExtra(path),
				"drifty does not remove " + what
						+ ": they would lose their access to the repository"
		);
	}

}
