package io.github.arlol.githubcheck;

import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import io.github.arlol.githubcheck.actual.ActualActionsPolicy;
import io.github.arlol.githubcheck.actual.ActualAiScan;
import io.github.arlol.githubcheck.actual.ActualArtifactAndLogRetention;
import io.github.arlol.githubcheck.actual.ActualBudget;
import io.github.arlol.githubcheck.actual.ActualCodeSecurityConfiguration;
import io.github.arlol.githubcheck.actual.ActualCopilotContentExclusion;
import io.github.arlol.githubcheck.actual.ActualCustomProperty;
import io.github.arlol.githubcheck.actual.ActualDependabotRepositoryAccess;
import io.github.arlol.githubcheck.actual.ActualIssueField;
import io.github.arlol.githubcheck.actual.ActualIssueType;
import io.github.arlol.githubcheck.actual.ActualLargerRunner;
import io.github.arlol.githubcheck.actual.ActualOidcCustomProperties;
import io.github.arlol.githubcheck.actual.ActualGitHubCodeSecurityConfiguration;
import io.github.arlol.githubcheck.actual.ActualOrgActionsPermissions;
import io.github.arlol.githubcheck.actual.ActualOrganization;
import io.github.arlol.githubcheck.actual.ActualOrgCopilotReviewEffort;
import io.github.arlol.githubcheck.actual.ActualOrgCopilotReviewPolicy;
import io.github.arlol.githubcheck.actual.ActualOrgActionsPolicies;
import io.github.arlol.githubcheck.actual.ActualOrgMember;
import io.github.arlol.githubcheck.actual.ActualOrgSecret;
import io.github.arlol.githubcheck.actual.ActualOrgVariable;
import io.github.arlol.githubcheck.actual.ActualPushProtectionPatterns;
import io.github.arlol.githubcheck.actual.ActualPrivateRegistry;
import io.github.arlol.githubcheck.actual.ActualRuleset;
import io.github.arlol.githubcheck.actual.PrivateRegistryAddresses;
import io.github.arlol.githubcheck.actual.ActualRunnerGroup;
import io.github.arlol.githubcheck.actual.ActualTeam;
import io.github.arlol.githubcheck.actual.ActualWebhook;
import io.github.arlol.githubcheck.actual.ActualWorkflowPermissions;
import io.github.arlol.githubcheck.client.ActionsEnabledRepositories;
import io.github.arlol.githubcheck.client.AllowedActions;
import io.github.arlol.githubcheck.client.CodeSecurityConfigurationResponse;
import io.github.arlol.githubcheck.client.CodeSecurityDefaultResponse;
import io.github.arlol.githubcheck.client.CodeSecurityRepositoryResponse;
import io.github.arlol.githubcheck.client.FeatureUnavailableException;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.ForkPullRequestApproval;
import io.github.arlol.githubcheck.client.PrivateRegistryResponse;
import io.github.arlol.githubcheck.client.ReadRefusedException;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.actual.ActualOrgImmutableReleases;
import io.github.arlol.githubcheck.actual.ActualOrgOidcSubjectClaim;
import io.github.arlol.githubcheck.actual.ActualOrgOptIns;
import io.github.arlol.githubcheck.actual.ActualOrganizationRole;
import io.github.arlol.githubcheck.actual.ActualPrivateForkPullRequestWorkflows;
import io.github.arlol.githubcheck.actual.ActualPullRequestLimit;
import io.github.arlol.githubcheck.actual.ActualRepositorySelection;
import io.github.arlol.githubcheck.client.OrgSecretResponse;
import io.github.arlol.githubcheck.client.OrgVariableResponse;
import io.github.arlol.githubcheck.client.RepositorySummaryResponse;
import io.github.arlol.githubcheck.client.RepositoryVisibility;
import io.github.arlol.githubcheck.client.RulesetSourceType;
import io.github.arlol.githubcheck.client.RulesetSummaryResponse;
import io.github.arlol.githubcheck.client.RunnerGroupResponse;
import io.github.arlol.githubcheck.client.SecretStore;
import io.github.arlol.githubcheck.client.SecretVisibility;
import io.github.arlol.githubcheck.client.SelectedActions;
import io.github.arlol.githubcheck.client.SelectedRepositoriesResponse;
import io.github.arlol.githubcheck.client.SimpleUser;
import io.github.arlol.githubcheck.client.WebhookResponse;
import io.github.arlol.githubcheck.drift.ManagedGroups;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Reads one organization's actual state from GitHub. The org-level counterpart
 * of {@link RepositoryStateReader}, split from {@link OrganizationChecker} for
 * the same reason: an export reads without comparing.
 */
public final class OrganizationStateReader {

	private final GitHubClient client;
	private final FetchFailures failures;
	private final Function<List<ActualRunnerGroup>, Set<Long>> deletedRunnerGroups;

	public OrganizationStateReader(
			GitHubClient client,
			FetchFailures failures
	) {
		this(client, failures, _ -> Set.of());
	}

	/**
	 * @param deletedRunnerGroups the ids of those a {@code --fix} would delete,
	 *                            whose self-hosted runners are read too
	 */
	OrganizationStateReader(
			GitHubClient client,
			FetchFailures failures,
			Function<List<ActualRunnerGroup>, Set<Long>> deletedRunnerGroups
	) {
		this.client = client;
		this.failures = failures;
		this.deletedRunnerGroups = deletedRunnerGroups;
	}

	/**
	 * Everything of the managed groups, but no names for the repositories a
	 * ruleset selects by id.
	 */
	OrganizationState fetchState(
			String login,
			ManagedGroups<Drifty.OrgGroupName> managed
	) {
		return fetchState(login, managed, List.of(), OrgOptInReads.ALL);
	}

	/**
	 * One organization's actual state, with every request that can be in flight
	 * at once in flight at once.
	 * <p>
	 * Three levels, one more than {@code RepositoryStateReader.fetchState}
	 * needs, and the extra one is {@code GET /orgs/{org}}: it is how this
	 * learns the organization exists — a 404 there is what makes the entry
	 * {@code MISSING} — so every group below it waits on it rather than firing
	 * forty requests at a login GitHub has never heard of. Below that, each
	 * group's listing starts at once and each read that names something a
	 * listing returned waits one round trip: a ruleset's rules, a team's
	 * members, a code security configuration's repositories, the repositories
	 * behind a {@code selected} secret, variable, runner group or private
	 * registry, the allow-list and repository selection behind {@code selected}
	 * Actions permissions, the repositories that may have runners of their own
	 * or have immutable releases enforced, and who has an organization role.
	 * <p>
	 * It used to send all of them one after another, which for an organization
	 * with a few teams and rulesets is forty round trips before the first
	 * repository is looked at — {@code GitHubCheck.check} runs an organization
	 * before its repositories, so that time is the head of the whole run.
	 *
	 * @param repos the organization's repositories as GitHub listed them, which
	 *              name the ones a ruleset or a private registry selects by id
	 * @param optIn which settings to read of those compared only when declared
	 */
	OrganizationState fetchState(
			String login,
			ManagedGroups<Drifty.OrgGroupName> managed,
			List<RepositorySummaryResponse> repos,
			OrgOptInReads optIn
	) {
		return fetchState(login, managed, repos, optIn, _ -> {
		});
	}

	/**
	 * @param seen gets the organization's own settings as soon as they are
	 *             read, so also where a later read fails
	 */
	OrganizationState fetchState(
			String login,
			ManagedGroups<Drifty.OrgGroupName> managed,
			List<RepositorySummaryResponse> repos,
			OrgOptInReads optIn,
			Consumer<ActualOrganization> seen
	) {
		var organization = client.getOrganization(login);
		if (organization.isEmpty()) {
			return new OrganizationState(login, null, null, null, List.of());
		}
		var settings = ActualTypes.organization(
				organization.orElseThrow(),
				permission -> failures.declarable(
						Drifty.OrgGroupName.ORG_SETTINGS,
						"default repository permission",
						List.of(Drifty.RepositoryPermission.values()),
						permission
				)
		);
		seen.accept(settings);
		if (!settings.showsMemberSettings()) {
			failures.incomplete(
					Drifty.OrgGroupName.ORG_SETTINGS,
					"GitHub shows what members may do only to an owner of the organization"
			);
		}

		try (var fanout = new Fanout<>(failures, managed)) {
			Supplier<@Nullable ActualOrgActionsPermissions> permissions = optIn
					.actionsPermissions()
							? fanout.readDeclared(
									Drifty.OrgGroupName.ORG_ACTIONS_PERMISSIONS,
									() -> actionsPermissions(
											fanout,
											login,
											optIn
									),
									null
							)
							: () -> null;

			Supplier<@Nullable ActualWorkflowPermissions> workflowPermissions = fanout
					.read(
							Drifty.OrgGroupName.ORG_WORKFLOW_PERMISSIONS,
							() -> ActualTypes.workflowPermissions(
									client.getOrgWorkflowPermissions(login)
							),
							null
					);

			Supplier<List<ActualOrgSecret>> secrets = fanout.read(
					Drifty.OrgGroupName.ORG_ACTION_SECRETS,
					() -> orgSecrets(fanout, login, SecretStore.ACTIONS),
					List.of()
			);

			Supplier<List<ActualOrgVariable>> variables = fanout.read(
					Drifty.OrgGroupName.ORG_ACTION_VARIABLES,
					() -> orgVariables(fanout, login, SecretStore.ACTIONS),
					List.of()
			);

			Supplier<List<ActualWebhook>> webhooks = fanout.read(
					Drifty.OrgGroupName.ORG_WEBHOOKS,
					() -> webhooks(client.getOrgWebhooks(login)),
					List.of()
			);

			Supplier<List<ActualCustomProperty>> customProperties = fanout.read(
					Drifty.OrgGroupName.ORG_CUSTOM_PROPERTIES,
					() -> customProperties(login),
					List.of()
			);

			Supplier<Rulesets> rulesets = fanout.read(
					Drifty.OrgGroupName.ORG_RULESETS,
					() -> orgRulesets(fanout, login, repos),
					new Rulesets(List.of(), null)
			);

			Supplier<CodeSecurityConfigurations> codeSecurityConfigurations = fanout
					.read(
							Drifty.OrgGroupName.ORG_CODE_SECURITY_CONFIGURATIONS,
							() -> codeSecurityConfigurations(
									fanout,
									login,
									optIn
							),
							new CodeSecurityConfigurations(List.of(), List.of())
					);

			Supplier<@Nullable ActualPushProtectionPatterns> pushProtectionPatterns = optIn
					.pushProtectionPatterns()
							? fanout.read(
									Drifty.OrgGroupName.ORG_PUSH_PROTECTION_PATTERNS,
									() -> pushProtectionPatterns(login),
									null
							)
							: () -> null;

			// Sent once for the two groups that need it.
			Supplier<List<SimpleUser>> owners = managed.manages(
					Drifty.OrgGroupName.ORG_TEAMS
			) || managed.manages(Drifty.OrgGroupName.ORG_MEMBERS)
					? fanout.start(() -> client.listOrgMembers(login, "admin"))
					: List::of;

			Supplier<Teams> teams = fanout.read(
					Drifty.OrgGroupName.ORG_TEAMS,
					() -> teams(fanout, login, owners),
					new Teams(List.of(), Set.of())
			);

			// Two listings, one per role, neither waiting on the other.
			Supplier<List<ActualOrgMember>> members = fanout.read(
					Drifty.OrgGroupName.ORG_MEMBERS,
					() -> orgMembers(fanout, login, owners),
					List.of()
			);

			// Sent once for the two groups that need it.
			Supplier<List<RunnerGroupResponse>> runnerGroupListing = managed
					.manages(Drifty.OrgGroupName.ORG_RUNNER_GROUPS)
					|| optIn.largerRunners() && managed
							.manages(Drifty.OrgGroupName.ORG_LARGER_RUNNERS)
									? fanout.start(
											() -> client.listRunnerGroups(login)
									) : List::of;

			Supplier<RunnerGroups> runnerGroups = fanout.read(
					Drifty.OrgGroupName.ORG_RUNNER_GROUPS,
					() -> runnerGroups(fanout, login, runnerGroupListing),
					new RunnerGroups(List.of(), List.of())
			);

			Supplier<@Nullable Reading<ForkPullRequestApproval.Policy>> forkPullRequestApproval = optIn(
					fanout,
					optIn.forkPullRequestApproval(),
					Drifty.OrgGroupName.ORG_FORK_PULL_REQUEST_APPROVAL,
					() -> client.getOrgForkPullRequestApproval(login)
							.approvalPolicy()
			);

			Supplier<@Nullable Reading<ActualOrgActionsPolicies>> actionsPolicies = optIn(
					fanout,
					optIn.actionsPolicies(),
					Drifty.OrgGroupName.ORG_ACTIONS_POLICIES,
					() -> actionsPolicies(fanout, login, repos)
			);

			Supplier<@Nullable Reading<ActualArtifactAndLogRetention>> artifactAndLogRetention = optIn(
					fanout,
					optIn.artifactAndLogRetention(),
					Drifty.OrgGroupName.ORG_ARTIFACT_AND_LOG_RETENTION,
					() -> ActualTypes.artifactAndLogRetention(
							client.getOrgArtifactAndLogRetention(login)
					)
			);

			Supplier<@Nullable Reading<ActualPrivateForkPullRequestWorkflows>> privateForkPullRequestWorkflows = optIn(
					fanout,
					optIn.privateForkPullRequestWorkflows(),
					Drifty.OrgGroupName.ORG_PRIVATE_FORK_PULL_REQUEST_WORKFLOWS,
					() -> ActualTypes.privateForkPullRequestWorkflows(
							client.getOrgPrivateForkPullRequestWorkflows(login)
					)
			);

			Supplier<@Nullable Reading<ActualRepositorySelection>> selfHostedRunners = optIn(
					fanout,
					optIn.selfHostedRunners(),
					Drifty.OrgGroupName.ORG_SELF_HOSTED_RUNNERS,
					() -> repositorySelection(
							client.getOrgSelfHostedRunners(login)
									.enabledRepositories(),
							optIn.selfHostedRunnersRepositories(),
							() -> client
									.getOrgSelfHostedRunnersRepositories(login)
					)
			);

			boolean aiScanDeclared = optIn.aiScan()
					&& managed.manages(Drifty.OrgGroupName.ORG_AI_SCAN);
			Supplier<@Nullable Reading<ActualAiScan>> aiScan = !aiScanDeclared
					&& optIn.aiScanOfRepositories()
							? fanout.start(() -> aiScanLimit(login))
							: optIn(
									fanout,
									optIn.aiScan(),
									Drifty.OrgGroupName.ORG_AI_SCAN,
									() -> ActualTypes
											.aiScan(client.getOrgAiScan(login))
							);

			Supplier<@Nullable Reading<ActualOrgImmutableReleases>> immutableReleases = optIn(
					fanout,
					optIn.immutableReleases(),
					Drifty.OrgGroupName.ORG_IMMUTABLE_RELEASES,
					() -> immutableReleases(login, optIn)
			);

			Supplier<@Nullable Reading<ActualOrgOidcSubjectClaim>> oidcSubjectClaim = optIn(
					fanout,
					optIn.oidcSubjectClaim(),
					Drifty.OrgGroupName.ORG_OIDC_SUBJECT_CLAIM,
					() -> ActualTypes.orgOidcSubjectClaim(
							client.getOrgOidcSubjectClaim(login)
					)
			);

			Supplier<@Nullable Reading<ActualOidcCustomProperties>> oidcCustomProperties = optIn(
					fanout,
					optIn.oidcCustomProperties(),
					Drifty.OrgGroupName.ORG_OIDC_CUSTOM_PROPERTIES,
					() -> ActualTypes.oidcCustomProperties(
							client.getOrgOidcCustomProperties(login)
					)
			);

			Supplier<@Nullable Reading<Long>> actionsCacheRetention = optIn(
					fanout,
					optIn.actionsCacheRetention(),
					Drifty.OrgGroupName.ORG_ACTIONS_CACHE_LIMITS,
					() -> ActualTypes.actionsCacheRetention(
							client.getOrgActionsCacheRetention(login)
					)
			);

			Supplier<@Nullable Reading<Long>> actionsCacheSize = optIn(
					fanout,
					optIn.actionsCacheSize(),
					Drifty.OrgGroupName.ORG_ACTIONS_CACHE_LIMITS,
					() -> ActualTypes.actionsCacheStorage(
							client.getOrgActionsCacheStorage(login)
					)
			);

			Supplier<@Nullable Reading<List<ActualOrgSecret>>> dependabotSecrets = optIn(
					fanout,
					optIn.dependabotSecrets(),
					Drifty.OrgGroupName.ORG_DEPENDABOT_SECRETS,
					() -> orgSecrets(fanout, login, SecretStore.DEPENDABOT)
			);

			Supplier<@Nullable Reading<List<ActualOrgSecret>>> codespacesSecrets = optIn(
					fanout,
					optIn.codespacesSecrets(),
					Drifty.OrgGroupName.ORG_CODESPACES_SECRETS,
					() -> orgSecrets(fanout, login, SecretStore.CODESPACES)
			);

			Supplier<@Nullable Reading<List<ActualOrgSecret>>> agentsSecrets = optIn(
					fanout,
					optIn.agentsSecrets(),
					Drifty.OrgGroupName.ORG_AGENTS_SECRETS,
					() -> orgSecrets(fanout, login, SecretStore.AGENTS)
			);

			Supplier<@Nullable Reading<List<ActualOrgVariable>>> agentsVariables = optIn(
					fanout,
					optIn.agentsVariables(),
					Drifty.OrgGroupName.ORG_AGENTS_VARIABLES,
					() -> orgVariables(fanout, login, SecretStore.AGENTS)
			);

			Supplier<@Nullable Reading<ActualDependabotRepositoryAccess>> dependabotRepositoryAccess = optIn(
					fanout,
					optIn.dependabotRepositoryAccess(),
					Drifty.OrgGroupName.ORG_DEPENDABOT_REPOSITORY_ACCESS,
					() -> dependabotRepositoryAccess(login)
			);

			Supplier<@Nullable Reading<List<ActualOrganizationRole>>> organizationRoles = optIn(
					fanout,
					optIn.organizationRoles(),
					Drifty.OrgGroupName.ORG_ROLES,
					() -> organizationRoles(fanout, login)
			);

			Supplier<@Nullable Reading<ActualPullRequestLimit.Cap>> pullRequestLimit = optIn(
					fanout,
					optIn.pullRequestLimit(),
					Drifty.OrgGroupName.ORG_PULL_REQUEST_LIMIT,
					() -> ActualTypes.pullRequestCap(
							client.getOrgPullRequestCreationCap(login)
					)
			);

			Supplier<@Nullable Reading<List<ActualIssueType>>> issueTypes = optIn(
					fanout,
					optIn.issueTypes(),
					Drifty.OrgGroupName.ORG_ISSUE_TYPES,
					() -> client.getIssueTypes(login)
							.stream()
							.map(ActualTypes::issueType)
							.toList()
			);

			Supplier<@Nullable Reading<List<ActualIssueField>>> issueFields = optIn(
					fanout,
					optIn.issueFields(),
					Drifty.OrgGroupName.ORG_ISSUE_FIELDS,
					() -> client.getIssueFields(login)
							.stream()
							.map(ActualTypes::issueField)
							.toList()
			);

			Supplier<@Nullable Reading<ActualOrgCopilotReviewPolicy>> copilotReviewPolicy = optIn(
					fanout,
					optIn.copilotReviewPolicy(),
					Drifty.OrgGroupName.ORG_COPILOT_CODE_REVIEW,
					() -> ActualTypes.copilotReviewPolicy(
							client.getOrgCopilotCodeReviewPolicy(login)
					)
			);

			Supplier<@Nullable Reading<ActualOrgCopilotReviewEffort>> copilotReviewEffort = optIn(
					fanout,
					optIn.copilotReviewEffort(),
					Drifty.OrgGroupName.ORG_COPILOT_CODE_REVIEW,
					() -> ActualTypes.copilotReviewEffort(
							client.getOrgCopilotCodeReviewSettings(login)
					)
			);

			Supplier<@Nullable Reading<ActualRepositorySelection>> copilotCloudAgent = optIn(
					fanout,
					optIn.copilotCloudAgent(),
					Drifty.OrgGroupName.ORG_COPILOT_CLOUD_AGENT,
					() -> repositorySelection(
							client.getOrgCopilotCloudAgent(login)
									.enabledRepositories(),
							optIn.copilotCloudAgentRepositories(),
							() -> client
									.getOrgCopilotCloudAgentRepositories(login)
					)
			);

			Supplier<@Nullable Reading<ActualCopilotContentExclusion>> copilotContentExclusion = optIn(
					fanout,
					optIn.copilotContentExclusion(),
					Drifty.OrgGroupName.ORG_COPILOT_CONTENT_EXCLUSION,
					() -> copilotContentExclusion(login)
			);

			Supplier<@Nullable Reading<List<ActualPrivateRegistry>>> privateRegistries = optIn(
					fanout,
					optIn.privateRegistries(),
					Drifty.OrgGroupName.ORG_PRIVATE_REGISTRIES,
					() -> privateRegistries(fanout, login, repos)
			);

			Supplier<@Nullable Reading<List<ActualBudget>>> budgets = optIn(
					fanout,
					optIn.budgets(),
					Drifty.OrgGroupName.ORG_BUDGETS,
					() -> budgets(login)
			);

			Supplier<@Nullable Reading<List<ActualLargerRunner>>> largerRunners = optIn(
					fanout,
					optIn.largerRunners(),
					Drifty.OrgGroupName.ORG_LARGER_RUNNERS,
					() -> largerRunners(login, runnerGroupListing)
			);

			return new OrganizationState(
					login,
					settings,
					permissions.get(),
					workflowPermissions.get(),
					secrets.get(),
					variables.get(),
					webhooks.get(),
					customProperties.get(),
					rulesets.get().readable(),
					rulesets.get().unavailable(),
					codeSecurityConfigurations.get().own(),
					codeSecurityConfigurations.get().github(),
					pushProtectionPatterns.get(),
					teams.get().own(),
					members.get(),
					runnerGroups.get().own(),
					runnerGroups.get().inherited(),
					new ActualOrgOptIns(
							forkPullRequestApproval.get(),
							actionsPolicies.get(),
							artifactAndLogRetention.get(),
							privateForkPullRequestWorkflows.get(),
							selfHostedRunners.get(),
							aiScan.get(),
							immutableReleases.get(),
							oidcSubjectClaim.get(),
							oidcCustomProperties.get(),
							actionsCacheRetention.get(),
							actionsCacheSize.get(),
							dependabotSecrets.get(),
							codespacesSecrets.get(),
							agentsSecrets.get(),
							agentsVariables.get(),
							dependabotRepositoryAccess.get(),
							organizationRoles.get(),
							pullRequestLimit.get(),
							issueTypes.get(),
							issueFields.get(),
							copilotReviewPolicy.get(),
							copilotReviewEffort.get(),
							copilotCloudAgent.get(),
							copilotContentExclusion.get(),
							privateRegistries.get(),
							budgets.get(),
							largerRunners.get()
					),
					teams.get().owners()
			);
		}
	}

	/**
	 * For what the repositories can have. Nothing of the organization is
	 * compared with it, so a failure leaves it unknown.
	 */
	private Reading<ActualAiScan> aiScanLimit(String login) {
		try {
			return Reading.of(ActualTypes.aiScan(client.getOrgAiScan(login)));
		} catch (GitHubApiException e) {
			return Reading.refused(String.valueOf(e.getMessage()));
		}
	}

	/**
	 * A setting compared only when declared, whose refusal is an answer too: a
	 * check reports it on this setting and goes on, an export notes it.
	 */
	private <T> Supplier<@Nullable Reading<T>> optIn(
			Fanout<Drifty.OrgGroupName> fanout,
			boolean wanted,
			Drifty.OrgGroupName group,
			Supplier<T> read
	) {
		if (!wanted) {
			return () -> null;
		}
		return fanout.<@Nullable Reading<T>>read(group, () -> {
			try {
				return Reading.of(read.get());
			} catch (ReadRefusedException e) {
				String reason = String.valueOf(e.getMessage());
				return failures
						.declarable(group, Reading.<T>refused(reason), reason);
			}
		}, null);
	}

	/**
	 * The allow-list and the repository selection only exist in
	 * {@code selected} mode — asking for either in any other mode is a 404 — so
	 * both wait on the response that says which mode it is, and then go out
	 * together.
	 */
	private ActualOrgActionsPermissions actionsPermissions(
			Fanout<Drifty.OrgGroupName> fanout,
			String login,
			OrgOptInReads optIn
	) {
		var response = client.getOrgActionsPermissions(login);
		Supplier<SelectedActions> selected = optIn.selectedActions() && response
				.enabledRepositories() != ActionsEnabledRepositories.NONE
				&& response.allowedActions() == AllowedActions.SELECTED
						? fanout.start(
								() -> client.getOrgSelectedActions(login)
						)
						: () -> null;
		Supplier<List<String>> selectedRepositories = optIn
				.selectedRepositories()
				&& response
						.enabledRepositories() == ActionsEnabledRepositories.SELECTED
								? fanout.start(
										() -> client
												.getOrgActionsPermissionsRepositories(
														login
												)
												.stream()
												.map(
														SelectedRepositoriesResponse.Repository::name
												)
												.toList()
								)
								: List::of;
		return ActualTypes.orgActionsPermissions(
				response,
				selected.get(),
				selectedRepositories.get()
		);
	}

	/** The list applies, and is read, only under {@code selected}. */
	private static ActualRepositorySelection repositorySelection(
			ActionsEnabledRepositories enabled,
			boolean listDeclared,
			Supplier<List<SelectedRepositoriesResponse.Repository>> list
	) {
		return new ActualRepositorySelection(
				enabled,
				listDeclared && enabled == ActionsEnabledRepositories.SELECTED
						? names(list.get())
						: null
		);
	}

	/** An export leaves out rules it could only write in part. */
	private ActualCopilotContentExclusion copilotContentExclusion(
			String login
	) {
		var exclusion = ActualTypes.copilotContentExclusion(
				client.getOrgCopilotContentExclusion(login)
		);
		return Objects.requireNonNullElseGet(
				failures.declarable(
						Drifty.OrgGroupName.ORG_COPILOT_CONTENT_EXCLUSION,
						exclusion,
						exclusion.undeclarable()
				),
				() -> new ActualCopilotContentExclusion(Map.of(), List.of())
		);
	}

	/** As with {@link #budgets}. */
	private List<ActualLargerRunner> largerRunners(
			String login,
			Supplier<List<RunnerGroupResponse>> groups
	) {
		var listed = client.listHostedRunners(login);
		var names = groups.get()
				.stream()
				.collect(
						Collectors.toMap(
								RunnerGroupResponse::id,
								RunnerGroupResponse::name
						)
				);
		var runners = listed.stream()
				.map(runner -> ActualTypes.largerRunner(runner, names))
				.toList();
		return Objects.requireNonNullElse(
				failures.declarable(
						Drifty.OrgGroupName.ORG_LARGER_RUNNERS,
						runners,
						ActualLargerRunner.undeclarable(runners)
				),
				List.of()
		);
	}

	/** An export leaves out all of them if it can only write some. */
	private List<ActualBudget> budgets(String login) {
		var budgets = ActualTypes.budgets(login, client.getOrgBudgets(login));
		return Objects.requireNonNullElse(
				failures.declarable(
						Drifty.OrgGroupName.ORG_BUDGETS,
						budgets,
						ActualBudget.undeclarable(budgets)
				),
				List.of()
		);
	}

	/** As with {@link #repositorySelection}. */
	private @Nullable ActualDependabotRepositoryAccess dependabotRepositoryAccess(
			String login
	) {
		var access = ActualTypes.dependabotRepositoryAccess(
				login,
				client.getOrgDependabotRepositoryAccess(login)
		);
		return failures.declarable(
				Drifty.OrgGroupName.ORG_DEPENDABOT_REPOSITORY_ACCESS,
				access,
				access.unnamed() == 0 ? null : access.unnamedReason()
		);
	}

	/** As with {@link #repositorySelection}. */
	private ActualOrgImmutableReleases immutableReleases(
			String login,
			OrgOptInReads optIn
	) {
		var enforced = client.getOrgImmutableReleases(login)
				.enforcedRepositories();
		return new ActualOrgImmutableReleases(
				enforced,
				optIn.immutableReleasesRepositories()
						&& enforced == ActionsEnabledRepositories.SELECTED
								? names(
										client.getOrgImmutableReleasesRepositories(
												login
										)
								)
								: null
		);
	}

	/** Who has each role, two listings per role and all in flight together. */
	private List<ActualOrganizationRole> organizationRoles(
			Fanout<Drifty.OrgGroupName> fanout,
			String login
	) {
		List<Supplier<ActualOrganizationRole>> roles = client
				.getOrganizationRoles(login)
				.stream()
				.map(role -> {
					var teams = fanout.start(
							() -> client
									.getOrganizationRoleTeams(login, role.id())
					);
					var users = fanout.start(
							() -> client
									.getOrganizationRoleUsers(login, role.id())
					);
					return (Supplier<ActualOrganizationRole>) () -> ActualTypes
							.organizationRole(role, teams.get(), users.get());
				})
				.toList();
		return roles.stream().map(Supplier::get).toList();
	}

	/** One listing per role, both in flight together. */
	private List<ActualOrgMember> orgMembers(
			Fanout<Drifty.OrgGroupName> fanout,
			String login,
			Supplier<List<SimpleUser>> owners
	) {
		Supplier<List<SimpleUser>> members = fanout
				.start(() -> client.listOrgMembers(login, "member"));
		return ActualTypes.orgMembers(owners.get(), members.get());
	}

	/**
	 * The repositories of a group cost one request each and only exist under
	 * {@code selected} visibility, so they are read for those groups alone —
	 * and, once the listing has answered, all at once. With them go the
	 * self-hosted runners of the groups a fix would delete. A group inherited
	 * from the enterprise is not the organization's to change, so only its name
	 * is kept.
	 */
	private RunnerGroups runnerGroups(
			Fanout<Drifty.OrgGroupName> fanout,
			String login,
			Supplier<List<RunnerGroupResponse>> listing
	) {
		List<RunnerGroupResponse> groups = listing.get();
		List<RunnerGroupResponse> own = groups.stream()
				.filter(group -> !isInherited(group))
				.toList();
		Set<Long> deleted = deletedRunnerGroups.apply(
				own.stream()
						.map(
								group -> ActualTypes
										.runnerGroup(group, List.of(), null)
						)
						.toList()
		);
		List<Supplier<ActualRunnerGroup>> reads = own.stream().map(group -> {
			var repositories = runnerGroupRepositories(fanout, login, group);
			Supplier<@Nullable Reading<List<String>>> runners = deleted
					.contains(group.id())
							? fanout.start(
									() -> selfHostedRunners(login, group.id())
							)
							: () -> null;
			return (Supplier<ActualRunnerGroup>) () -> ActualTypes
					.runnerGroup(group, repositories.get(), runners.get());
		}).toList();
		return new RunnerGroups(
				reads.stream().map(Supplier::get).toList(),
				groups.stream()
						.filter(OrganizationStateReader::isInherited)
						.map(RunnerGroupResponse::name)
						.toList()
		);
	}

	/** A failed read costs the deletion, not the group. */
	private Reading<List<String>> selfHostedRunners(
			String login,
			long groupId
	) {
		try {
			return Reading.of(client.listSelfHostedRunnerNames(login, groupId));
		} catch (GitHubApiException e) {
			return Reading.refused(String.valueOf(e.getMessage()));
		}
	}

	private static boolean isInherited(RunnerGroupResponse group) {
		return Boolean.TRUE.equals(group.inherited());
	}

	private record RunnerGroups(
			List<ActualRunnerGroup> own,
			List<String> inherited
	) {
	}

	private Supplier<List<String>> runnerGroupRepositories(
			Fanout<Drifty.OrgGroupName> fanout,
			String login,
			RunnerGroupResponse group
	) {
		if (!"selected".equals(group.visibility())) {
			return List::of;
		}
		return fanout.start(
				() -> names(
						client.getRunnerGroupRepositories(login, group.id())
				)
		);
	}

	/**
	 * One request per team for its members after the one that lists the teams,
	 * all of them in flight together. Enterprise teams are not the
	 * organization's to change and are dropped.
	 */
	private Teams teams(
			Fanout<Drifty.OrgGroupName> fanout,
			String login,
			Supplier<List<SimpleUser>> owners
	) {
		List<ActualTeam> own = client.listOrgTeams(login)
				.stream()
				.filter(t -> !"enterprise".equals(t.type()))
				.map(
						team -> Map.entry(
								team,
								fanout.start(
										() -> client.getTeamMembers(
												login,
												team.slug()
										)
								)
						)
				)
				.toList()
				.stream()
				.map(
						entry -> ActualTypes
								.team(entry.getKey(), entry.getValue().get())
				)
				.toList();
		return new Teams(
				own,
				owners.get()
						.stream()
						.map(SimpleUser::login)
						.collect(Collectors.toSet())
		);
	}

	private record Teams(
			List<ActualTeam> own,
			Set<String> owners
	) {
	}

	/**
	 * The organization's own configurations, with the defaults listing and each
	 * configuration's attached repositories read together once the
	 * configuration listing answers, and what a config asks about GitHub's own.
	 * An enterprise's are not the organization's to change and are dropped.
	 * <p>
	 * The defaults listing does not start before it: it is wanted only if there
	 * is a configuration to attribute one to, and an organization with none
	 * would otherwise spend a request finding that out — and, on a token that
	 * cannot read it, fail the group it had nothing to say about.
	 */
	private CodeSecurityConfigurations codeSecurityConfigurations(
			Fanout<Drifty.OrgGroupName> fanout,
			String login,
			OrgOptInReads optIn
	) {
		var listed = client.getCodeSecurityConfigurations(login);
		var configurations = listed.stream()
				.filter(c -> "organization".equals(c.targetType()))
				.toList();
		var github = listed.stream()
				.filter(c -> "global".equals(c.targetType()))
				.toList();
		boolean githubDefaults = optIn.githubConfigurationDefaults()
				&& !github.isEmpty();
		Supplier<List<CodeSecurityDefaultResponse>> pendingDefaults = githubDefaults
				|| !configurations.isEmpty()
						? fanout.start(
								() -> client.getCodeSecurityDefaults(login)
						)
						: List::of;
		var pending = configurations.stream()
				.map(
						c -> Map.entry(
								c,
								configurationRepositories(fanout, login, c)
						)
				)
				.toList();
		var pendingGithub = github.stream()
				.map(
						c -> Map.entry(
								c,
								optIn.githubConfigurationRepositories()
										? Optional.of(
												configurationRepositories(
														fanout,
														login,
														c
												)
										)
										: Optional
												.<Supplier<List<CodeSecurityRepositoryResponse>>>empty()
						)
				)
				.toList();
		Map<Long, String> defaults = new HashMap<>();
		for (CodeSecurityDefaultResponse d : pendingDefaults.get()) {
			if (d.configuration() != null) {
				defaults.put(d.configuration().id(), d.defaultForNewRepos());
			}
		}
		var read = pending.stream()
				.map(
						entry -> ActualTypes.codeSecurityConfiguration(
								entry.getKey(),
								defaults.get(entry.getKey().id()),
								entry.getValue().get()
						)
				)
				.toList();
		for (var configuration : read) {
			String reason = configuration.undeclarable();
			if (reason != null) {
				failures.incomplete(
						Drifty.OrgGroupName.ORG_CODE_SECURITY_CONFIGURATIONS,
						"left out the code security configuration "
								+ configuration.name() + ": " + reason
				);
			}
		}
		var readGithub = failures.readOptIn(
				Drifty.OrgGroupName.ORG_CODE_SECURITY_CONFIGURATIONS,
				"githubCodeSecurityConfigurations",
				() -> pendingGithub.stream()
						.map(
								entry -> ActualTypes
										.githubCodeSecurityConfiguration(
												entry.getKey(),
												githubDefaults
														? defaults.getOrDefault(
																entry.getKey()
																		.id(),
																"none"
														) : null,
												entry.getValue()
														.map(Supplier::get)
														.orElse(null)
										)
						)
						.toList()
		);
		List<ActualGitHubCodeSecurityConfiguration> theirs = readGithub == null
				? List.of()
				: readGithub;
		var twice = ActualTypes.attachedTwice(read, theirs);
		if (!twice.isEmpty()) {
			failures.incomplete(
					Drifty.OrgGroupName.ORG_CODE_SECURITY_CONFIGURATIONS,
					"left out the repositories attached to a configuration of GitHub's and to one of the organization's own: "
							+ twice
			);
		}
		return new CodeSecurityConfigurations(read, theirs);
	}

	private Supplier<List<CodeSecurityRepositoryResponse>> configurationRepositories(
			Fanout<Drifty.OrgGroupName> fanout,
			String login,
			CodeSecurityConfigurationResponse configuration
	) {
		return fanout.start(
				() -> client.getCodeSecurityConfigurationRepositories(
						login,
						configuration.id()
				)
		);
	}

	private record CodeSecurityConfigurations(
			List<ActualCodeSecurityConfiguration> own,
			List<ActualGitHubCodeSecurityConfiguration> github
	) {
	}

	private static Map<Long, String> namesById(
			List<RepositorySummaryResponse> repos
	) {
		var names = new HashMap<Long, String>();
		for (RepositorySummaryResponse repo : repos) {
			if (repo.id() != null) {
				names.put(repo.id(), repo.name());
			}
		}
		return names;
	}

	/** One request per policy after the listing, which leaves out the rules. */
	private ActualOrgActionsPolicies actionsPolicies(
			Fanout<Drifty.OrgGroupName> fanout,
			String login,
			List<RepositorySummaryResponse> repos
	) {
		var names = namesById(repos);
		List<ActualActionsPolicy> policies = client
				.listOrgActionsPolicies(login)
				.stream()
				.filter(
						policy -> policy
								.sourceType() == RulesetSourceType.ORGANIZATION
				)
				.map(
						policy -> fanout.start(
								() -> client
										.getOrgActionsPolicy(login, policy.id())
						)
				)
				.toList()
				.stream()
				.map(Supplier::get)
				.map(policy -> ActualTypes.orgActionsPolicy(policy, names))
				.toList();
		for (ActualActionsPolicy policy : policies) {
			String reason = policy.undeclarable();
			if (reason != null) {
				failures.incomplete(
						Drifty.OrgGroupName.ORG_ACTIONS_POLICIES,
						"the policy " + policy.name()
								+ " cannot be declared in a config: " + reason
								+ ". Drop org_actions_policies from managed to have drifty manage the others"
				);
			}
		}
		List<RepositorySummaryResponse> open = repos.stream()
				.filter(
						repo -> repo.visibility() == RepositoryVisibility.PUBLIC
				)
				.toList();
		return new ActualOrgActionsPolicies(
				policies,
				open.stream()
						.map(RepositorySummaryResponse::name)
						.collect(Collectors.toSet()),
				open.stream()
						.filter(RepositorySummaryResponse::archived)
						.map(RepositorySummaryResponse::name)
						.collect(Collectors.toSet())
		);
	}

	/**
	 * One request per ruleset after the listing, as on the repository side: the
	 * listing carries no rules or conditions. Enterprise rulesets arrive in the
	 * listing and are dropped — the organization cannot change them.
	 */
	private Rulesets orgRulesets(
			Fanout<Drifty.OrgGroupName> fanout,
			String login,
			List<RepositorySummaryResponse> repos
	) {
		var names = namesById(repos);
		List<RulesetSummaryResponse> listed;
		try {
			listed = client.listOrgRulesets(login);
		} catch (FeatureUnavailableException e) {
			return new Rulesets(List.of(), e.getMessage());
		}
		List<ActualRuleset> rulesets = listed.stream()
				.filter(rs -> rs.sourceType() != RulesetSourceType.ENTERPRISE)
				.map(
						rs -> fanout.start(
								() -> client.getOrgRuleset(login, rs.id())
						)
				)
				.toList()
				.stream()
				.map(Supplier::get)
				.map(ruleset -> ActualTypes.ruleset(ruleset, names))
				.toList();
		ActualTypes.unreadParts(rulesets)
				.forEach(
						reason -> failures.incomplete(
								Drifty.OrgGroupName.ORG_RULESETS,
								reason
						)
				);
		ActualTypes.undeclarableRulesets(rulesets)
				.forEach(
						reason -> failures.incomplete(
								Drifty.OrgGroupName.ORG_RULESETS,
								reason
						)
				);
		return new Rulesets(rulesets, null);
	}

	private record Rulesets(
			List<ActualRuleset> readable,
			@Nullable String unavailable
	) {
	}

	private @Nullable ActualPushProtectionPatterns pushProtectionPatterns(
			String login
	) {
		try {
			return ActualTypes.pushProtectionPatterns(
					client.getPatternConfigurations(login)
			);
		} catch (FeatureUnavailableException e) {
			return ActualPushProtectionPatterns
					.unavailable(String.valueOf(e.getMessage()));
		} catch (ReadRefusedException e) {
			String reason = String.valueOf(e.getMessage());
			return failures.declarable(
					Drifty.OrgGroupName.ORG_PUSH_PROTECTION_PATTERNS,
					ActualPushProtectionPatterns.unavailable(reason),
					reason
			);
		}
	}

	/**
	 * The organization's own definitions. An enterprise-owned one is not the
	 * organization's to change, so it is dropped here rather than reported as
	 * extra with a fix that always fails.
	 */
	private List<ActualCustomProperty> customProperties(String login) {
		return client.getOrgCustomProperties(login)
				.stream()
				.filter(p -> !"enterprise".equals(p.sourceType()))
				.map(ActualTypes::customProperty)
				.toList();
	}

	private List<ActualOrgVariable> orgVariables(
			Fanout<Drifty.OrgGroupName> fanout,
			String login,
			SecretStore store
	) {
		return client.getOrgVariables(login, store)
				.stream()
				.map(
						variable -> Map.entry(
								variable,
								variableRepositories(
										fanout,
										login,
										store,
										variable
								)
						)
				)
				.toList()
				.stream()
				.map(
						entry -> ActualTypes.orgVariable(
								entry.getKey(),
								entry.getValue().get()
						)
				)
				.toList();
	}

	/**
	 * The repository names behind a {@code selected} variable, read the way
	 * {@link #secretRepositories} reads a secret's.
	 */
	private Supplier<List<String>> variableRepositories(
			Fanout<Drifty.OrgGroupName> fanout,
			String login,
			SecretStore store,
			OrgVariableResponse variable
	) {
		if (variable.visibility() != SecretVisibility.SELECTED) {
			return List::of;
		}
		return fanout.start(
				() -> names(
						client.getOrgVariableRepositories(
								login,
								store,
								variable.name()
						)
				)
		);
	}

	private List<ActualOrgSecret> orgSecrets(
			Fanout<Drifty.OrgGroupName> fanout,
			String login,
			SecretStore store
	) {
		return client.getOrgSecrets(login, store)
				.stream()
				.map(
						secret -> Map.entry(
								secret,
								secretRepositories(fanout, login, store, secret)
						)
				)
				.toList()
				.stream()
				.map(
						entry -> ActualTypes.orgSecret(
								entry.getKey(),
								entry.getValue().get()
						)
				)
				.toList();
	}

	/**
	 * The repository names behind a {@code selected} secret cost one request
	 * each, so they are read only for the secrets that have them — the other
	 * visibilities name no repositories at all.
	 */
	private Supplier<List<String>> secretRepositories(
			Fanout<Drifty.OrgGroupName> fanout,
			String login,
			SecretStore store,
			OrgSecretResponse secret
	) {
		if (secret.visibility() != SecretVisibility.SELECTED) {
			return List::of;
		}
		return fanout.start(
				() -> names(
						client.getOrgSecretRepositories(
								login,
								store,
								secret.name()
						)
				)
		);
	}

	/**
	 * Only a request for the one registry shows the repositories of a
	 * {@code selected} one. An export leaves the group unmanaged where a config
	 * cannot say what GitHub has.
	 */
	private List<ActualPrivateRegistry> privateRegistries(
			Fanout<Drifty.OrgGroupName> fanout,
			String login,
			List<RepositorySummaryResponse> repos
	) {
		Map<Long, String> repositoryNames = new HashMap<>();
		for (var repo : repos) {
			if (repo.id() != null) {
				repositoryNames.put(repo.id(), repo.name());
			}
		}
		List<ActualPrivateRegistry> registries = client
				.getOrgPrivateRegistries(login)
				.stream()
				.map(
						registry -> registry
								.visibility() == SecretVisibility.SELECTED
										? fanout.start(
												() -> client
														.getOrgPrivateRegistry(
																login,
																registry.name()
														)
										)
										: (Supplier<PrivateRegistryResponse>) () -> registry
				)
				.toList()
				.stream()
				.map(Supplier::get)
				.map(
						registry -> ActualTypes
								.privateRegistry(registry, repositoryNames)
				)
				.toList();
		var addresses = PrivateRegistryAddresses.of(registries);
		for (var registry : registries) {
			String reason = addresses.undeclarable(registry);
			if (reason != null) {
				failures.incomplete(
						Drifty.OrgGroupName.ORG_PRIVATE_REGISTRIES,
						reason
				);
			}
			if (!registry.unseenRepositoryIds().isEmpty()) {
				failures.incomplete(
						Drifty.OrgGroupName.ORG_PRIVATE_REGISTRIES,
						registry.name() + " is shared with repository ids "
								+ registry.unseenRepositoryIds()
								+ ", which are not among the repositories this token can see"
				);
			}
		}
		return registries;
	}

	private static List<String> names(
			List<SelectedRepositoriesResponse.Repository> repositories
	) {
		return repositories.stream()
				.map(SelectedRepositoriesResponse.Repository::name)
				.toList();
	}

	/**
	 * The groups {@link #fetchState} could not read, for the exporter to note.
	 */
	List<FetchFailures.Failure> fetchFailures() {
		return failures.failures();
	}

	private List<ActualWebhook> webhooks(List<WebhookResponse> responses) {
		List<ActualWebhook> webhooks = responses.stream()
				.map(ActualTypes::webhook)
				.toList();
		String reason = ActualTypes.withoutEvents(webhooks);
		if (reason != null) {
			failures.incomplete(Drifty.OrgGroupName.ORG_WEBHOOKS, reason);
		}
		return webhooks;
	}

}
