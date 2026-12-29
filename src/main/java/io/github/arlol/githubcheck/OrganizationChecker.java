package io.github.arlol.githubcheck;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import io.github.arlol.githubcheck.actual.ActualAiScan;
import io.github.arlol.githubcheck.actual.ActualOrgMember;
import io.github.arlol.githubcheck.actual.ActualOrganization;
import io.github.arlol.githubcheck.client.DriftyFaultException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepositorySummaryResponse;
import io.github.arlol.githubcheck.client.RepositoryVisibility;
import io.github.arlol.githubcheck.client.SecretStore;
import io.github.arlol.githubcheck.drift.DeclaredSettings;
import io.github.arlol.githubcheck.drift.DriftFix;
import io.github.arlol.githubcheck.drift.DriftGroup;
import io.github.arlol.githubcheck.drift.DriftReport;
import io.github.arlol.githubcheck.drift.ManagedGroups;
import io.github.arlol.githubcheck.drift.OrgActionsCacheLimitsDriftGroup;
import io.github.arlol.githubcheck.drift.OrgActionsPermissionsDriftGroup;
import io.github.arlol.githubcheck.drift.OrgActionsPoliciesDriftGroup;
import io.github.arlol.githubcheck.drift.OrgAiScanDriftGroup;
import io.github.arlol.githubcheck.drift.OrgArtifactAndLogRetentionDriftGroup;
import io.github.arlol.githubcheck.drift.OrgBudgetsDriftGroup;
import io.github.arlol.githubcheck.drift.OrgCodeSecurityConfigurationsDriftGroup;
import io.github.arlol.githubcheck.drift.SecurityConfiguration;
import io.github.arlol.githubcheck.drift.OrgCopilotCloudAgentDriftGroup;
import io.github.arlol.githubcheck.drift.OrgCopilotCodeReviewDriftGroup;
import io.github.arlol.githubcheck.drift.OrgCopilotContentExclusionDriftGroup;
import io.github.arlol.githubcheck.drift.OrgCustomPropertiesDriftGroup;
import io.github.arlol.githubcheck.drift.OrgDependabotRepositoryAccessDriftGroup;
import io.github.arlol.githubcheck.drift.OrgForkPullRequestApprovalDriftGroup;
import io.github.arlol.githubcheck.drift.OrgImmutableReleasesDriftGroup;
import io.github.arlol.githubcheck.drift.OrgLargerRunnersDriftGroup;
import io.github.arlol.githubcheck.drift.OrgMembersDriftGroup;
import io.github.arlol.githubcheck.drift.OrgOidcCustomPropertiesDriftGroup;
import io.github.arlol.githubcheck.drift.OrgOidcSubjectClaimDriftGroup;
import io.github.arlol.githubcheck.drift.OrgPrivateForkPullRequestWorkflowsDriftGroup;
import io.github.arlol.githubcheck.drift.OrgIssueFieldsDriftGroup;
import io.github.arlol.githubcheck.drift.OrgIssueTypesDriftGroup;
import io.github.arlol.githubcheck.drift.OrgPullRequestLimitDriftGroup;
import io.github.arlol.githubcheck.drift.OrgRolesDriftGroup;
import io.github.arlol.githubcheck.drift.OrgPushProtectionPatternsDriftGroup;
import io.github.arlol.githubcheck.drift.OrgPrivateRegistriesDriftGroup;
import io.github.arlol.githubcheck.drift.OrgRulesetDriftGroup;
import io.github.arlol.githubcheck.drift.OrgRunnerGroupsDriftGroup;
import io.github.arlol.githubcheck.drift.OrgSelfHostedRunnersDriftGroup;
import io.github.arlol.githubcheck.drift.OrgSettingsDriftGroup;
import io.github.arlol.githubcheck.drift.OrgSecretsDriftGroup;
import io.github.arlol.githubcheck.drift.OrgTeamsDriftGroup;
import io.github.arlol.githubcheck.drift.OrgVariablesDriftGroup;
import io.github.arlol.githubcheck.drift.OrgWebhooksDriftGroup;
import io.github.arlol.githubcheck.drift.OrgWorkflowPermissionsDriftGroup;
import io.github.arlol.githubcheck.drift.SecretValues;
import io.github.arlol.githubcheck.drift.UnavailableDriftGroup;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;

/**
 * Checks one organization: compares its actual state against {@code drifty.pkl}
 * and — in fix mode — writes the drift away. Reading that state is
 * {@link OrganizationStateReader}'s job. The org-level counterpart of
 * {@link RepositoryChecker}.
 */
public class OrganizationChecker {

	private final GitHubClient client;
	private final boolean fix;
	// Both belong to the org secrets group: a secret value comes from
	// DRIFTY_GITHUB_SECRETS, and the state file is what says which value drifty
	// last wrote, since GitHub never reads one back.
	private final SecretValues githubSecrets;
	private final DriftyState state;
	/** Whether each organization requires the sign-off, as GitHub last said. */
	private final Map<String, Boolean> signoffs = new ConcurrentHashMap<>();
	/** AI Scan of each organization that was asked, as GitHub last said. */
	private final Map<String, ActualAiScan> aiScans = new ConcurrentHashMap<>();
	/** By organization, whether each repository is public as listed. */
	private final Map<String, Map<String, Boolean>> publicRepositories = new ConcurrentHashMap<>();
	/** By organization, those whose configurations could be read. */
	private final Map<String, OrgCodeSecurityConfigurationsDriftGroup> configurations = new ConcurrentHashMap<>();

	OrganizationChecker(
			GitHubClient client,
			boolean fix,
			Map<String, String> githubSecrets,
			DriftyState state
	) {
		this(client, fix, new SecretValues(githubSecrets, Set.of()), state);
	}

	OrganizationChecker(
			GitHubClient client,
			boolean fix,
			SecretValues githubSecrets,
			DriftyState state
	) {
		this.client = client;
		this.fix = fix;
		this.githubSecrets = githubSecrets;
		this.state = state;
	}

	/**
	 * Checks one organization against the block the config keys under its
	 * login.
	 *
	 * @param repos the organization's repositories as GitHub listed them. The
	 *              caller already has that listing, and the org secrets group
	 *              needs it to turn a secret's selected repositories into names
	 */
	public CheckResult.Entry check(
			String login,
			Drifty.Organization desired,
			List<RepositorySummaryResponse> repos
	) {
		ManagedGroups<Drifty.OrgGroupName> managed = ManagedGroups
				.of(desired.managed);
		publicRepositories.put(login, publicRepositories(repos));
		// One per organization, which its failures belong to.
		var failures = FetchFailures.checking();
		try {
			OrganizationState actual = new OrganizationStateReader(
					client,
					failures,
					groups -> OrgRunnerGroupsDriftGroup.deleted(
							desired.runnerGroups,
							groups,
							largerRunnerGroups(desired)
					)
			).fetchState(
					login,
					managed,
					repos,
					OrgOptInReads.declaredBy(desired),
					settings -> seen(login, settings)
			);
			var aiScan = actual.optIns().aiScan();
			var scans = aiScan == null ? null : aiScan.value();
			if (scans != null) {
				aiScans.put(login, scans);
			}
			if (actual.settings() == null) {
				return CheckResult.Entry.missing(login);
			}
			var unread = failures.byGroup();
			return DriftReport.entry(
					login,
					managed,
					createDriftGroups(
							actual,
							desired,
							repositoryIds(repos),
							unread.keySet(),
							failures.refused()
					),
					unread,
					fix
			);
		} catch (RuntimeException e) {
			return CheckResult.Entry
					.error(login, DriftyFaultException.message(e));
		}
	}

	private void seen(String login, ActualOrganization settings) {
		signoffs.put(login, settings.webCommitSignoffRequired());
	}

	/**
	 * What holds for the repositories of {@code login} after {@link #check}.
	 */
	OrganizationLimits limits(String login, Drifty.Organization desired) {
		return new OrganizationLimits(
				requiresSignoff(login, desired),
				aiScan(login, desired),
				securityConfigurations(login, desired)
		);
	}

	/**
	 * What GitHub has, and in a check what {@code --fix} would first have
	 * written there.
	 */
	private @Nullable ActualAiScan aiScan(
			String login,
			Drifty.Organization desired
	) {
		var seen = aiScans.get(login);
		if (fix || seen == null || !ManagedGroups.of(desired.managed)
				.manages(Drifty.OrgGroupName.ORG_AI_SCAN)) {
			return seen;
		}
		var wanted = desired.aiScan;
		return new ActualAiScan(
				wanted.pullRequests != null ? wanted.pullRequests
						: seen.pullRequests(),
				wanted.repositories != null ? wanted.repositories
						: seen.repositories()
		);
	}

	/**
	 * Whether {@code login} requires a sign-off of all its repositories: on
	 * GitHub after {@link #check}, or once {@code --fix} has written the
	 * config.
	 */
	private boolean requiresSignoff(String login, Drifty.Organization desired) {
		return signoffs.getOrDefault(login, false)
				|| desired.webCommitSignoffRequired
						&& ManagedGroups.of(desired.managed)
								.manages(Drifty.OrgGroupName.ORG_SETTINGS);
	}

	/**
	 * The code security configuration of each repository of {@code login} that
	 * has one: as {@link #check} left it, or in check mode as {@code --fix}
	 * would. Where the configurations could not be read, the config's count.
	 */
	Map<String, SecurityConfiguration> securityConfigurations(
			String login,
			Drifty.Organization desired
	) {
		if (!ManagedGroups.of(desired.managed)
				.manages(
						Drifty.OrgGroupName.ORG_CODE_SECURITY_CONFIGURATIONS
				)) {
			return Map.of();
		}
		var read = configurations.get(login);
		return read != null ? read.configurations(fix)
				: unreadConfigurations(login, desired);
	}

	private Map<String, SecurityConfiguration> unreadConfigurations(
			String login,
			Drifty.Organization desired
	) {
		var byRepository = new HashMap<String, SecurityConfiguration>();
		new OrgCodeSecurityConfigurationsDriftGroup(
				desired.codeSecurityConfigurations,
				List.of(),
				Map.of(),
				List.of(),
				Map.of(),
				desired.repositories,
				publicRepositories.getOrDefault(login, Map.of()),
				client,
				login
		).unreadConfigurations().forEach(byRepository::put);
		desired.githubCodeSecurityConfigurations.forEach((name, it) -> {
			if (it.repositories != null) {
				var configuration = new SecurityConfiguration(
						name,
						Map.of(),
						false,
						true,
						true
				).unread();
				it.repositories.forEach(
						repository -> byRepository
								.put(repository, configuration)
				);
			}
		});
		return Names.map(byRepository);
	}

	private static Map<String, Boolean> publicRepositories(
			List<RepositorySummaryResponse> repos
	) {
		return repos.stream()
				.filter(repo -> repo.visibility() != null)
				.collect(
						Collectors.toMap(
								RepositorySummaryResponse::name,
								repo -> repo
										.visibility() == RepositoryVisibility.PUBLIC,
								(a, _) -> a
						)
				);
	}

	static Map<String, Long> repositoryIds(
			List<RepositorySummaryResponse> repos
	) {
		return repos.stream()
				.filter(repo -> repo.id() != null)
				.collect(
						Collectors.toMap(
								RepositorySummaryResponse::name,
								RepositorySummaryResponse::id,
								(a, _) -> a
						)
				);
	}

	// ─── Drift groups
	// ──────────────────────────────────────────────────────────────

	/**
	 * This organization's drifted groups — see {@link DriftReport#groupDrifts}.
	 */
	Map<DriftGroup<Drifty.OrgGroupName>, List<DriftFix>> computeGroupDrifts(
			OrganizationState actual,
			Drifty.Organization desired,
			Map<String, Long> repositoryIds
	) {
		return DriftReport
				.groupDrifts(createDriftGroups(actual, desired, repositoryIds));
	}

	List<DriftGroup<Drifty.OrgGroupName>> createDriftGroups(
			OrganizationState actual,
			Drifty.Organization desired,
			Map<String, Long> repositoryIds
	) {
		return createDriftGroups(
				actual,
				desired,
				repositoryIds,
				Set.of(),
				Map.of()
		);
	}

	/**
	 * @param unread  the groups {@code actual} is empty for because drifty
	 *                could not read GitHub's answer
	 * @param refused why GitHub refused to show a group, by its name
	 */
	private List<DriftGroup<Drifty.OrgGroupName>> createDriftGroups(
			OrganizationState actual,
			Drifty.Organization desired,
			Map<String, Long> repositoryIds,
			Set<String> unread,
			Map<String, String> refused
	) {
		boolean membersUnread = unread
				.contains(Drifty.OrgGroupName.ORG_MEMBERS.toString());
		boolean teamsUnread = unread
				.contains(Drifty.OrgGroupName.ORG_TEAMS.toString());
		ManagedGroups<Drifty.OrgGroupName> managed = ManagedGroups
				.of(desired.managed);
		var groups = new ArrayList<DriftGroup<Drifty.OrgGroupName>>();
		groups.add(
				new OrgSettingsDriftGroup(
						desired,
						actual.settings(),
						client,
						actual.login(),
						settings -> seen(actual.login(), settings)
				)
		);
		String noActions = refused
				.get(Drifty.OrgGroupName.ORG_ACTIONS_PERMISSIONS.toString());
		groups.add(
				noActions == null
						? new OrgActionsPermissionsDriftGroup(
								desired.actionsPermissions,
								actual.actionsPermissions(),
								repositoryIds,
								client,
								actual.login()
						)
						: new UnavailableDriftGroup<>(
								Drifty.OrgGroupName.ORG_ACTIONS_PERMISSIONS,
								DeclaredSettings.of(desired.actionsPermissions),
								noActions
						)
		);
		groups.add(
				new OrgWorkflowPermissionsDriftGroup(
						desired.defaultWorkflowPermissions,
						desired.canApprovePullRequestReviews,
						actual.workflowPermissions(),
						client,
						actual.login()
				)
		);
		groups.add(
				new OrgSecretsDriftGroup(
						SecretStore.ACTIONS,
						desired.actionsSecrets,
						actual.actionSecrets(),
						repositoryIds,
						githubSecrets,
						state,
						client,
						actual.login()
				)
		);
		groups.add(
				new OrgVariablesDriftGroup(
						SecretStore.ACTIONS,
						desired.actionsVariables,
						actual.actionVariables(),
						repositoryIds,
						client,
						actual.login()
				)
		);
		groups.add(
				new OrgWebhooksDriftGroup(
						desired.webhooks,
						actual.webhooks(),
						githubSecrets,
						state,
						client,
						actual.login()
				)
		);
		groups.add(
				new OrgCustomPropertiesDriftGroup(
						desired.customProperties,
						actual.customProperties(),
						client,
						actual.login()
				)
		);
		String noRulesets = actual.rulesetsUnavailable();
		groups.add(
				noRulesets == null
						? new OrgRulesetDriftGroup(
								desired.rulesets,
								actual.rulesets(),
								repositoryIds,
								client,
								actual.login()
						)
						: new UnavailableDriftGroup<>(
								Drifty.OrgGroupName.ORG_RULESETS,
								desired.rulesets.keySet(),
								noRulesets
						)
		);
		var securityConfigurations = new OrgCodeSecurityConfigurationsDriftGroup(
				desired.codeSecurityConfigurations,
				actual.codeSecurityConfigurations(),
				desired.githubCodeSecurityConfigurations,
				actual.githubCodeSecurityConfigurations(),
				repositoryIds,
				desired.repositories,
				publicRepositories.getOrDefault(actual.login(), Map.of()),
				client,
				actual.login()
		);
		if (!unread.contains(securityConfigurations.name().toString())) {
			configurations.put(actual.login(), securityConfigurations);
		}
		groups.add(securityConfigurations);
		groups.add(
				new OrgPushProtectionPatternsDriftGroup(
						desired.pushProtectionPatterns,
						actual.pushProtectionPatterns(),
						client,
						actual.login()
				)
		);
		groups.add(
				new OrgTeamsDriftGroup(
						desired.teams,
						actual.teams(),
						actual.owners(),
						undeclaredMembers(desired, actual, managed),
						membersUnread,
						client,
						actual.login()
				)
		);
		groups.add(
				new OrgMembersDriftGroup(
						desired.members,
						actual.members(),
						client,
						actual.login()
				)
		);
		groups.add(
				new OrgRunnerGroupsDriftGroup(
						desired.runnerGroups,
						actual.runnerGroups(),
						actual.inheritedRunnerGroups(),
						largerRunnerGroups(desired),
						repositoryIds,
						client,
						actual.login()
				)
		);
		groups.add(
				new OrgForkPullRequestApprovalDriftGroup(
						desired.forkPullRequestApproval,
						actual.optIns().forkPullRequestApproval(),
						client,
						actual.login()
				)
		);
		groups.add(
				new OrgActionsPoliciesDriftGroup(
						desired,
						actual.optIns().actionsPolicies(),
						repositoryIds,
						client,
						actual.login()
				)
		);
		groups.add(
				new OrgArtifactAndLogRetentionDriftGroup(
						desired.artifactAndLogRetentionDays,
						actual.optIns().artifactAndLogRetention(),
						client,
						actual.login()
				)
		);
		groups.add(
				new OrgPrivateForkPullRequestWorkflowsDriftGroup(
						desired.privateForkPullRequestWorkflows,
						actual.optIns().privateForkPullRequestWorkflows(),
						client,
						actual.login()
				)
		);
		groups.add(
				new OrgSelfHostedRunnersDriftGroup(
						desired.selfHostedRunners,
						actual.optIns().selfHostedRunners(),
						repositoryIds,
						client,
						actual.login()
				)
		);
		groups.add(
				new OrgAiScanDriftGroup(
						desired.aiScan,
						actual.optIns().aiScan(),
						client,
						actual.login(),
						written -> aiScans.put(actual.login(), written)
				)
		);
		groups.add(
				new OrgImmutableReleasesDriftGroup(
						desired.immutableReleases,
						actual.optIns().immutableReleases(),
						repositoryIds,
						client,
						actual.login()
				)
		);
		groups.add(
				new OrgOidcSubjectClaimDriftGroup(
						desired.oidcSubjectClaim,
						actual.optIns().oidcSubjectClaim(),
						client,
						actual.login()
				)
		);
		// After the definitions: GitHub refuses a property that has none.
		groups.add(
				new OrgOidcCustomPropertiesDriftGroup(
						desired.oidcCustomProperties,
						actual.optIns().oidcCustomProperties(),
						client,
						actual.login()
				)
		);
		groups.add(
				new OrgActionsCacheLimitsDriftGroup(
						desired.actionsCacheLimits,
						actual.optIns().actionsCacheRetentionDays(),
						actual.optIns().actionsCacheSizeGb(),
						client,
						actual.login()
				)
		);
		groups.add(
				new OrgSecretsDriftGroup(
						SecretStore.DEPENDABOT,
						desired.dependabotSecrets,
						actual.optIns().dependabotSecrets(),
						repositoryIds,
						githubSecrets,
						state,
						client,
						actual.login()
				)
		);
		groups.add(
				new OrgSecretsDriftGroup(
						SecretStore.CODESPACES,
						desired.codespacesSecrets,
						actual.optIns().codespacesSecrets(),
						repositoryIds,
						githubSecrets,
						state,
						client,
						actual.login()
				)
		);
		groups.add(
				new OrgSecretsDriftGroup(
						SecretStore.AGENTS,
						desired.agentsSecrets,
						actual.optIns().agentsSecrets(),
						repositoryIds,
						githubSecrets,
						state,
						client,
						actual.login()
				)
		);
		groups.add(
				new OrgVariablesDriftGroup(
						SecretStore.AGENTS,
						desired.agentsVariables,
						actual.optIns().agentsVariables(),
						repositoryIds,
						client,
						actual.login()
				)
		);
		groups.add(
				new OrgDependabotRepositoryAccessDriftGroup(
						desired.dependabotRepositoryAccess,
						actual.optIns().dependabotRepositoryAccess(),
						repositoryIds,
						client,
						actual.login()
				)
		);
		// After the teams: a role can go only to one that is there, and only
		// once its people are the declared ones.
		groups.add(
				new OrgRolesDriftGroup(
						desired.organizationRoles,
						actual.optIns().organizationRoles(),
						managed.manages(Drifty.OrgGroupName.ORG_TEAMS)
								? desired.teams
								: Map.of(),
						actual.teams(),
						undeclaredMembers(desired, actual, managed),
						teamsUnread ? Drifty.OrgGroupName.ORG_TEAMS
								: membersUnread
										? Drifty.OrgGroupName.ORG_MEMBERS
										: null,
						client,
						actual.login()
				)
		);
		groups.add(
				new OrgPullRequestLimitDriftGroup(
						desired.pullRequestLimit,
						actual.optIns().pullRequestLimit(),
						client,
						actual.login()
				)
		);
		groups.add(
				new OrgIssueTypesDriftGroup(
						desired.issueTypes,
						actual.optIns().issueTypes(),
						client,
						actual.login()
				)
		);
		groups.add(
				new OrgIssueFieldsDriftGroup(
						desired.issueFields,
						actual.optIns().issueFields(),
						client,
						actual.login()
				)
		);
		groups.add(
				new OrgCopilotCodeReviewDriftGroup(
						desired.copilotCodeReview,
						actual.optIns().copilotReviewPolicy(),
						actual.optIns().copilotReviewEffort(),
						client,
						actual.login()
				)
		);
		groups.add(
				new OrgCopilotCloudAgentDriftGroup(
						desired.copilotCloudAgent,
						actual.optIns().copilotCloudAgent(),
						repositoryIds,
						client,
						actual.login()
				)
		);
		groups.add(
				new OrgCopilotContentExclusionDriftGroup(
						desired.copilotContentExclusion,
						actual.optIns().copilotContentExclusion(),
						client,
						actual.login()
				)
		);
		groups.add(
				new OrgPrivateRegistriesDriftGroup(
						desired.privateRegistries,
						actual.optIns().privateRegistries(),
						repositoryIds,
						githubSecrets,
						state,
						client,
						actual.login()
				)
		);
		groups.add(
				new OrgBudgetsDriftGroup(
						desired.budgets,
						actual.optIns().budgets(),
						client,
						actual.login()
				)
		);
		// After the runner groups: a runner may go to one the same run creates.
		groups.add(
				new OrgLargerRunnersDriftGroup(
						desired.largerRunners,
						actual.optIns().largerRunners(),
						managed.manages(Drifty.OrgGroupName.ORG_RUNNER_GROUPS)
								? desired.runnerGroups
								: Map.of(),
						client,
						actual.login()
				)
		);
		// One filter over the finished list, so a group added later is filtered
		// without its author having to know this feature exists.
		return groups.stream()
				.filter(group -> managed.manages(group.name()))
				.toList();
	}

	/**
	 * Whom the run reports under {@code members}: everybody, if the config
	 * manages it and names nobody.
	 */
	private static List<String> largerRunnerGroups(
			Drifty.Organization desired
	) {
		var runners = desired.largerRunners;
		return runners == null ? List.of()
				: runners.values()
						.stream()
						.map(runner -> runner.group)
						.toList();
	}

	private static Set<String> undeclaredMembers(
			Drifty.Organization desired,
			OrganizationState actual,
			ManagedGroups<Drifty.OrgGroupName> managed
	) {
		return managed.manages(Drifty.OrgGroupName.ORG_MEMBERS) ? Names.without(
				actual.members().stream().map(ActualOrgMember::login).toList(),
				desired.members.keySet()
		) : Set.of();
	}

}
