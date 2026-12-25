package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
 * Nor is a role the config cannot name replaced by one it can: drifty could not
 * put it back. The listing can show a custom role as a level, so in an
 * organization the fix asks for the role's name before it changes one. That
 * misses a custom role under a higher standard one from a team or the
 * organization.
 * <p>
 * The account that owns the repository is not one of them: {@code ActualTypes}
 * drops it from the listing, and a config that names it is reported as the
 * config error it is rather than turned into a PUT GitHub answers 422.
 */
public class CollaboratorsDriftGroup extends DriftGroup<Drifty.GroupName> {

	private static final String UNKNOWN_ROLE = "drifty does not replace a role it cannot declare";

	private final Map<String, Drifty.CollaboratorPermission> users;
	private final Map<String, Drifty.CollaboratorPermission> teams;
	private final ActualCollaborators actual;
	private final boolean organizationOwned;
	private final GitHubClient client;
	private final RepoRef ref;

	public CollaboratorsDriftGroup(
			Map<String, Drifty.CollaboratorPermission> users,
			Map<String, Drifty.CollaboratorPermission> teams,
			@Nullable ActualCollaborators actual,
			boolean organizationOwned,
			GitHubClient client,
			RepoRef ref
	) {
		this.users = Collections.unmodifiableMap(new LinkedHashMap<>(users));
		this.teams = Collections.unmodifiableMap(new LinkedHashMap<>(teams));
		this.actual = actual == null
				? new ActualCollaborators(Map.of(), Map.of())
				: actual;
		this.organizationOwned = organizationOwned;
		this.client = client;
		this.ref = ref;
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
			String wanted = entry.getValue().toString();
			if (Names.same(login, ref.owner())) {
				fixes.add(
						DriftFix.reported(
								new DriftItem.FieldMismatch(
										login,
										wanted,
										null
								),
								"the account that owns a repository is its admin and cannot be a collaborator"
						)
				);
				continue;
			}
			String got = actualUsers.get(login);
			DriftItem item = got == null ? new DriftItem.SectionMissing(login)
					: ocompare(login, wanted, got).orElse(null);
			if (item != null && ActualCollaborators.isUnknownRole(got)) {
				fixes.add(DriftFix.reported(item, UNKNOWN_ROLE));
				continue;
			}
			if (item != null) {
				fixes.add(new DriftFix(item, () -> {
					String refusal = got == null ? null : refusal(login);
					if (refusal != null) {
						return FixResult.unfixed(item, refusal);
					}
					client.addCollaborator(
							ref.owner(),
							ref.name(),
							login,
							wanted
					);
					return FixResult.success();
				}));
			}
		}
		for (String login : Names
				.without(actualUsers.keySet(), users.keySet())) {
			fixes.add(reported(login, "collaborators"));
		}

		Map<String, String> actualTeams = Names.map(actual.teams());
		for (var entry : teams.entrySet()) {
			String slug = entry.getKey();
			String wanted = entry.getValue().toString();
			String path = "teams." + slug;
			if (!organizationOwned) {
				var item = new DriftItem.FieldMismatch(path, wanted, null);
				fixes.add(
						DriftFix.reported(
								item,
								"a repository under a personal account cannot grant a team access"
						)
				);
				continue;
			}
			String got = actualTeams.get(slug);
			DriftItem item = got == null ? new DriftItem.SectionMissing(path)
					: ocompare(path, wanted, got).orElse(null);
			if (item != null && ActualCollaborators.isUnknownRole(got)) {
				fixes.add(DriftFix.reported(item, UNKNOWN_ROLE));
				continue;
			}
			if (item != null) {
				fixes.add(new DriftFix(item, () -> {
					client.setTeamRepositoryPermission(
							ref.owner(),
							slug,
							ref.owner(),
							ref.name(),
							wanted
					);
					return FixResult.success();
				}));
			}
		}
		for (String slug : Names
				.without(actualTeams.keySet(), teams.keySet())) {
			fixes.add(reported("teams." + slug, "teams"));
		}

		return fixes;
	}

	/** Why the role somebody has must stay; a failed read throws. */
	private @Nullable String refusal(String login) {
		if (!organizationOwned) {
			return null;
		}
		String role = ActualTypes.collaboratorRole(
				client.getCollaboratorPermission(ref.owner(), ref.name(), login)
		);
		if (role == null) {
			return "GitHub does not say which role would be replaced";
		}
		return ActualCollaborators.isUnknownRole(role)
				? "GitHub answers " + role
						+ ", possibly from a team or the organization; "
						+ UNKNOWN_ROLE
				: null;
	}

	private static DriftFix reported(String path, String what) {
		return DriftFix.reported(
				new DriftItem.SectionExtra(path),
				"drifty does not remove " + what + " it did not add"
		);
	}

}
