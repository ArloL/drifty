package io.github.arlol.githubcheck;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Set;

import io.github.arlol.githubcheck.actual.ActualCodeSecurityConfiguration;
import io.github.arlol.githubcheck.actual.ActualCustomProperty;
import io.github.arlol.githubcheck.actual.ActualGitHubCodeSecurityConfiguration;
import io.github.arlol.githubcheck.actual.ActualOrgActionsPermissions;
import io.github.arlol.githubcheck.actual.ActualOrgMember;
import io.github.arlol.githubcheck.actual.ActualOrgOptIns;
import io.github.arlol.githubcheck.actual.ActualOrgSecret;
import io.github.arlol.githubcheck.actual.ActualOrgVariable;
import io.github.arlol.githubcheck.actual.ActualOrganization;
import io.github.arlol.githubcheck.actual.ActualPushProtectionPatterns;
import io.github.arlol.githubcheck.actual.ActualRuleset;
import io.github.arlol.githubcheck.actual.ActualRunnerGroup;
import io.github.arlol.githubcheck.actual.ActualTeam;
import io.github.arlol.githubcheck.actual.ActualWebhook;
import io.github.arlol.githubcheck.actual.ActualWorkflowPermissions;

/**
 * Everything drifty knows about one organization on GitHub, in drifty's own
 * vocabulary — the org-level counterpart of {@link RepositoryState}, and held
 * to the same rule: no field here is a GitHub response type.
 * <p>
 * A field is null when the organization does not manage the group that reads
 * it: the request is never sent, and the group that would compare it is not
 * built.
 *
 * @param rulesetsUnavailable   GitHub's reason why the plan has no rulesets
 * @param inheritedRunnerGroups the names of the enterprise's runner groups,
 *                              which are not the organization's to change
 * @param owners                the logins of the organization's owners, read
 *                              for the teams
 */
public record OrganizationState(
		String login,
		@Nullable ActualOrganization settings,
		@Nullable ActualOrgActionsPermissions actionsPermissions,
		@Nullable ActualWorkflowPermissions workflowPermissions,
		List<ActualOrgSecret> actionSecrets,
		List<ActualOrgVariable> actionVariables,
		List<ActualWebhook> webhooks,
		List<ActualCustomProperty> customProperties,
		List<ActualRuleset> rulesets,
		@Nullable String rulesetsUnavailable,
		List<ActualCodeSecurityConfiguration> codeSecurityConfigurations,
		List<ActualGitHubCodeSecurityConfiguration> githubCodeSecurityConfigurations,
		@Nullable ActualPushProtectionPatterns pushProtectionPatterns,
		List<ActualTeam> teams,
		List<ActualOrgMember> members,
		List<ActualRunnerGroup> runnerGroups,
		List<String> inheritedRunnerGroups,
		ActualOrgOptIns optIns,
		Set<String> owners
) {

	public OrganizationState {
		actionSecrets = List.copyOf(actionSecrets);
		actionVariables = List.copyOf(actionVariables);
		webhooks = List.copyOf(webhooks);
		customProperties = List.copyOf(customProperties);
		rulesets = List.copyOf(rulesets);
		codeSecurityConfigurations = List.copyOf(codeSecurityConfigurations);
		githubCodeSecurityConfigurations = List
				.copyOf(githubCodeSecurityConfigurations);
		teams = List.copyOf(teams);
		members = List.copyOf(members);
		runnerGroups = List.copyOf(runnerGroups);
		inheritedRunnerGroups = List.copyOf(inheritedRunnerGroups);
		owners = Set.copyOf(owners);
	}

	/**
	 * A state of an organization that inherits no runner groups, uses no
	 * configuration of GitHub's and has no opt-in settings, its owners unread.
	 */
	public OrganizationState(
			String login,
			@Nullable ActualOrganization settings,
			@Nullable ActualOrgActionsPermissions actionsPermissions,
			@Nullable ActualWorkflowPermissions workflowPermissions,
			List<ActualOrgSecret> actionSecrets,
			List<ActualOrgVariable> actionVariables,
			List<ActualWebhook> webhooks,
			List<ActualCustomProperty> customProperties,
			List<ActualRuleset> rulesets,
			List<ActualCodeSecurityConfiguration> codeSecurityConfigurations,
			List<ActualTeam> teams,
			List<ActualOrgMember> members,
			List<ActualRunnerGroup> runnerGroups
	) {
		this(
				login,
				settings,
				actionsPermissions,
				workflowPermissions,
				actionSecrets,
				actionVariables,
				webhooks,
				customProperties,
				rulesets,
				null,
				codeSecurityConfigurations,
				List.of(),
				null,
				teams,
				members,
				runnerGroups,
				List.of(),
				ActualOrgOptIns.NONE,
				Set.of()
		);
	}

	/** A state with nothing in the sections added after the first five. */
	public OrganizationState(
			String login,
			@Nullable ActualOrganization settings,
			@Nullable ActualOrgActionsPermissions actionsPermissions,
			@Nullable ActualWorkflowPermissions workflowPermissions,
			List<ActualOrgSecret> actionSecrets
	) {
		this(
				login,
				settings,
				actionsPermissions,
				workflowPermissions,
				actionSecrets,
				List.of(),
				List.of(),
				List.of(),
				List.of(),
				List.of(),
				List.of(),
				List.of(),
				List.of()
		);
	}

}
