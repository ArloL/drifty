package io.github.arlol.githubcheck;

import java.util.EnumSet;
import java.util.Set;

import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * {@link OptInReads} for an organization: its Actions policy, and the two lists
 * GitHub keeps behind it, what it uses GitHub's own code security
 * configurations for, and what push protection blocks. Each is a request of its
 * own.
 */
public record OrgOptInReads(
		boolean actionsPermissions,
		boolean selectedActions,
		boolean selectedRepositories,
		boolean githubConfigurationDefaults,
		boolean githubConfigurationRepositories,
		boolean pushProtectionPatterns
) {

	public static final OrgOptInReads ALL = new OrgOptInReads(
			true,
			true,
			true,
			true,
			true,
			true
	);

	public static OrgOptInReads declaredBy(Drifty.Organization desired) {
		var actions = desired.actionsPermissions;
		var list = actions.selectedActions;
		boolean selectedActions = list != null
				&& (list.githubOwnedAllowed != null
						|| list.verifiedAllowed != null
						|| list.patternsAllowed != null);
		boolean selectedRepositories = actions.selectedRepositories != null;
		return new OrgOptInReads(
				actions.enabledRepositories != null
						|| actions.allowedActions != null
						|| actions.shaPinningRequired != null || selectedActions
						|| selectedRepositories,
				selectedActions,
				selectedRepositories,
				desired.githubCodeSecurityConfigurations.values()
						.stream()
						.anyMatch(it -> it.defaultForNewRepos != null),
				desired.githubCodeSecurityConfigurations.values()
						.stream()
						.anyMatch(it -> it.repositories != null),
				!desired.pushProtectionPatterns.provider.isEmpty()
						|| !desired.pushProtectionPatterns.custom.isEmpty()
		);
	}

	/** The groups that send nothing but these reads. */
	public Set<Drifty.OrgGroupName> groups() {
		var groups = EnumSet.noneOf(Drifty.OrgGroupName.class);
		if (actionsPermissions) {
			groups.add(Drifty.OrgGroupName.ORG_ACTIONS_PERMISSIONS);
		}
		if (pushProtectionPatterns) {
			groups.add(Drifty.OrgGroupName.ORG_PUSH_PROTECTION_PATTERNS);
		}
		return groups;
	}

}
