package io.github.arlol.githubcheck;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

import io.github.arlol.githubcheck.actual.ActualActionsCache;
import io.github.arlol.githubcheck.actual.ActualArtifactAndLogRetention;
import io.github.arlol.githubcheck.actual.ActualActionsPolicy;
import io.github.arlol.githubcheck.actual.ActualAutolink;
import io.github.arlol.githubcheck.actual.ActualBranchProtection;
import io.github.arlol.githubcheck.actual.ActualCodeQuality;
import io.github.arlol.githubcheck.actual.ActualCodeScanningDefaultSetupOptions;
import io.github.arlol.githubcheck.actual.ActualCollaborators;
import io.github.arlol.githubcheck.actual.ActualCopilotCodeReview;
import io.github.arlol.githubcheck.actual.ActualCustomPropertyValue;
import io.github.arlol.githubcheck.actual.ActualDependabotRunner;
import io.github.arlol.githubcheck.actual.ActualDeployKey;
import io.github.arlol.githubcheck.actual.ActualEnvironment;
import io.github.arlol.githubcheck.actual.ActualIssueCreationPolicy;
import io.github.arlol.githubcheck.actual.ActualLabel;
import io.github.arlol.githubcheck.actual.ActualOidcSubjectClaim;
import io.github.arlol.githubcheck.actual.ActualPrivateForkPullRequestWorkflows;
import io.github.arlol.githubcheck.actual.ActualPullRequestLimit;
import io.github.arlol.githubcheck.actual.ActualRepository;
import io.github.arlol.githubcheck.actual.ActualRepositoryActionsPermissions;
import io.github.arlol.githubcheck.actual.ActualRepositoryAiScan;
import io.github.arlol.githubcheck.actual.ActualRuleset;
import io.github.arlol.githubcheck.actual.ActualSecret;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.actual.StatusCheck;
import io.github.arlol.githubcheck.actual.ActualSponsorships;
import io.github.arlol.githubcheck.actual.ActualVariable;
import io.github.arlol.githubcheck.actual.ActualWebhook;
import io.github.arlol.githubcheck.actual.ActualWorkflow;
import io.github.arlol.githubcheck.actual.ActualWorkflowPermissions;
import io.github.arlol.githubcheck.actual.UnavailableFeatures;
import io.github.arlol.githubcheck.client.ActionsAccessLevel;
import io.github.arlol.githubcheck.client.AllowedActions;
import io.github.arlol.githubcheck.client.BranchPattern;
import io.github.arlol.githubcheck.client.CodeScanningDefaultSetupResponse;
import io.github.arlol.githubcheck.client.ActionsPolicyResponse;
import io.github.arlol.githubcheck.client.CollaboratorResponse;
import io.github.arlol.githubcheck.client.DeploymentBranchPolicyResponse;
import io.github.arlol.githubcheck.client.EnvironmentDetailsResponse;
import io.github.arlol.githubcheck.client.FeatureUnavailableException;
import io.github.arlol.githubcheck.client.ForkPullRequestApproval;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.GraphQlBranchRules;
import io.github.arlol.githubcheck.client.GraphQlRepositoryResponse;
import io.github.arlol.githubcheck.client.GraphQlSetting;
import io.github.arlol.githubcheck.client.ImmutableReleasesResponse;
import io.github.arlol.githubcheck.client.PagesResponse;
import io.github.arlol.githubcheck.client.ReadRefusedException;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.RepoTeamResponse;
import io.github.arlol.githubcheck.client.RepositoryDetailsResponse;
import io.github.arlol.githubcheck.client.RepositorySummaryResponse;
import io.github.arlol.githubcheck.client.RepositoryVisibility;
import io.github.arlol.githubcheck.client.Rule;
import io.github.arlol.githubcheck.client.RulesetDetailsResponse;
import io.github.arlol.githubcheck.client.RulesetSourceType;
import io.github.arlol.githubcheck.client.Secret;
import io.github.arlol.githubcheck.client.SecretStore;
import io.github.arlol.githubcheck.client.UnreadableAnswerException;
import io.github.arlol.githubcheck.client.VariableResponse;
import io.github.arlol.githubcheck.client.WebhookResponse;
import io.github.arlol.githubcheck.client.WorkflowState;
import io.github.arlol.githubcheck.drift.ManagedGroups;
import io.github.arlol.githubcheck.drift.RepoSettingsDriftGroup;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Reads one repository's actual state from GitHub.
 * <p>
 * Split from {@link RepositoryChecker} because reading and comparing have
 * different consumers: a check does both, an export only reads. Building a
 * whole checker to reach this half meant passing three arguments chosen to
 * neutralise the other one — {@code fix} false, no secrets, a throwaway state —
 * and left the export unable to say, in a type, that reading was all it wanted.
 * <p>
 * {@link FetchFailures} is the reader's own choice, not the checker's: it is
 * what decides whether a group's 403 ends the entry
 * ({@link FetchFailures#checking()}, for a check) or becomes a note in the
 * exported file ({@link FetchFailures#collecting()}).
 */
public final class RepositoryStateReader {

	/**
	 * All the state a repository nobody will compare needs.
	 * <p>
	 * {@code RepositoryExporter.entry} renders no group's section once a
	 * repository <em>is</em> archived, so {@code ExportRunner} narrows what it
	 * asks {@code fetchState} for to this: every other group's requests were
	 * sent and the answers dropped, 49 archived repositories of one
	 * 101-repository account spending 343 of its 1152 requests that way on
	 * endpoints GitHub rejects every write to. {@code collectMissingSecrets}
	 * narrows the same way, so {@code --fix} is not aborted over a secret value
	 * nothing will write.
	 * <p>
	 * The check side no longer narrows — it fetches nothing. A repository the
	 * config wants archived is compared on {@code archived} alone and
	 * {@code checkOne} has that off the account listing, so there is no request
	 * left to narrow. The export cannot do the same: it writes the repository's
	 * settings down whether or not it compares them, and the listing does not
	 * carry the merge fields.
	 * <p>
	 * {@code fetchState} guards nothing on {@code ARCHIVED} itself: the group
	 * compares {@code archived} off the repository details request, which is
	 * sent whatever this says.
	 */
	static final Set<Drifty.GroupName> ARCHIVED_ONLY = Set
			.of(Drifty.GroupName.ARCHIVED);

	/** The groups one GraphQL query answers — see {@code fetchState}. */
	private static final Set<Drifty.GroupName> GRAPHQL_GROUPS = Set.of(
			Drifty.GroupName.RULESETS,
			Drifty.GroupName.BRANCH_PROTECTION,
			Drifty.GroupName.COLLABORATORS,
			Drifty.GroupName.VULNERABILITY_ALERTS
	);

	/** The ones of them that are compared without being declared. */
	private static final Set<Drifty.GroupName> GRAPHQL_GROUPS_BUT_ALERTS = Set
			.of(
					Drifty.GroupName.RULESETS,
					Drifty.GroupName.BRANCH_PROTECTION,
					Drifty.GroupName.COLLABORATORS
			);

	/** What a 404 on a repository's immutable releases says. */
	private static final ImmutableReleasesResponse IMMUTABLE_RELEASES_OFF = new ImmutableReleasesResponse(
			false,
			false
	);

	private final GitHubClient client;
	private final FetchFailures failures;
	private final AccountPlans plans;
	private final Function<List<ActualRuleset>, Set<Long>> writtenRulesets;

	public RepositoryStateReader(GitHubClient client, FetchFailures failures) {
		this(client, failures, new AccountPlans(client), found -> Set.of());
	}

	/**
	 * @param plans           shared, so that a run asks once for each account
	 * @param writtenRulesets the ids of those a {@code --fix} would write,
	 *                        which are read over REST too
	 */
	RepositoryStateReader(
			GitHubClient client,
			FetchFailures failures,
			AccountPlans plans,
			Function<List<ActualRuleset>, Set<Long>> writtenRulesets
	) {
		this.client = client;
		this.failures = failures;
		this.plans = plans;
		this.writtenRulesets = writtenRulesets;
	}

	/**
	 * One repository's actual state, with every request that can be in flight
	 * at once in flight at once.
	 * <p>
	 * The fan-out is two levels deep and never deeper. Everything that needs
	 * nothing starts immediately; only a few reads wait, and each waits on the
	 * one response that names what it asks for — a branch's protection and a
	 * ruleset's rules on the listing they were named in, an environment's
	 * policies, secrets and variables on the environment listing, the Actions
	 * allow-list on the policy that says there is one, and the repository's
	 * teams and custom property values on {@code GET /repos/{owner}/{repo}},
	 * which is what says whether an organization owns it. Sending them one
	 * after another instead made the deepest single repository the floor on the
	 * whole run: one repository of 101 took 24 requests and 6.6s of the 9.5s a
	 * check of that account spent, while the semaphore in {@link GitHubClient}
	 * sat far below its limit throughout.
	 * <p>
	 * Two consequences of running them together, both deliberate.
	 * {@link FetchFailures#checking()} does not stop the reads after it — they
	 * are already sent — so a repository whose read fails now costs the
	 * requests the sequential version would have skipped, and when several fail
	 * the one that is reported is the first in join order rather than the first
	 * in request order. Join order is fixed, so the entry is still the same on
	 * every run; it is only no longer the same one the sequential version
	 * named. And {@link FetchFailures.Collecting} is written to from several
	 * threads, which is why it synchronizes and sorts.
	 */
	RepositoryState fetchState(
			RepoRef ref,
			RepositorySummaryResponse summary,
			ManagedGroups<Drifty.GroupName> managed
	) throws IOException, InterruptedException {
		return fetchState(
				ref,
				managed,
				summary.archived(),
				Set.of(),
				false,
				OptInReads.ALL
		);
	}

	/**
	 * @param declaredBranches       the branches the config declares a
	 *                               protection for. On a private repository
	 *                               that is one of the reasons to read the
	 *                               owner's plan, and a branch that a list
	 *                               GitHub cut off may hide is asked about.
	 * @param namesDisabledWorkflows whether the config names a workflow that
	 *                               should be off, which is one of the two
	 *                               reasons to ask which have a file
	 * @param optIn                  which settings to read of those compared
	 *                               only when declared; one left out costs no
	 *                               request
	 */
	RepositoryState fetchState(
			RepoRef ref,
			ManagedGroups<Drifty.GroupName> managed,
			boolean archived,
			Set<String> declaredBranches,
			boolean namesDisabledWorkflows,
			OptInReads optIn
	) throws IOException, InterruptedException {
		String org = ref.owner();
		String name = ref.name();

		try (var fanout = new Fanout<>(failures, managed)) {
			Supplier<RepositoryDetailsResponse> details = fanout
					.start(() -> client.getRepo(org, name));

			// One query for four groups: the rulesets and their rules, the
			// branch protections, the collaborators and the vulnerability
			// alerts flag — six requests and both of the repository's
			// two-level chains, in one round trip. Each group still fails on
			// its own, because each is its own aliased selection. The
			// workflow files come along for WORKFLOW_STATE.
			//
			// Not sent at all when none of the four is wanted, the way each
			// group's own request was not: an account someone else
			// administers is where these answer 403.
			//
			// The settings only GraphQL has join it where the config declares
			// them, and are asked for alone where nothing else sends it.
			boolean sendsGraph = managed.managesAny(
					optIn.vulnerabilityAlerts() ? GRAPHQL_GROUPS
							: GRAPHQL_GROUPS_BUT_ALERTS
			);
			Set<GraphQlSetting> graphSettings = graphQlSettings(managed, optIn);
			Supplier<GraphQlRepositoryResponse> graph = sendsGraph
					? fanout.start(
							() -> client
									.graphqlRepository(org, name, graphSettings)
					) : () -> {
						throw new GitHubApiException(
								"No GraphQL query was sent for " + org + "/"
										+ name
						);
					};

			Supplier<GraphQlRepositoryResponse> settingsGraph = sendsGraph
					|| graphSettings.isEmpty()
							? graph
							: fanout.start(
									() -> client.graphqlSettings(
											org,
											name,
											graphSettings
									)
							);

			Supplier<@Nullable ActualIssueCreationPolicy> issueCreationPolicy = graphSettings
					.contains(GraphQlSetting.ISSUE_CREATION_POLICY)
							? fanout.readDeclared(
									Drifty.GroupName.ISSUE_CREATION_POLICY,
									() -> issueCreationPolicy(
											settingsGraph.get()
									),
									null
							)
							: () -> null;

			Supplier<@Nullable ActualSponsorships> sponsorships = graphSettings
					.contains(GraphQlSetting.SPONSORSHIPS)
							? fanout.readDeclared(
									Drifty.GroupName.SPONSORSHIPS,
									() -> ActualTypes.sponsorships(
											settingsGraph.get().sponsorships()
									),
									null
							)
							: () -> null;

			Supplier<SecurityFlags> security = archived
					? () -> SecurityFlags.NONE
					: fetchSecurityFlags(fanout, graph, optIn, org, name);

			// The endpoint answers the bit the details response carries as
			// security_and_analysis.dependabot_security_updates, so it is
			// asked only where GitHub omits that section: it does so entirely
			// on a repository whose account has none of the security features
			// — every private repository of a Free-plan organization, whatever
			// the token can do — and an absent section read as false reported
			// drift on four such repositories that had the setting on, which
			// no --fix could clear. An account that carries the section spends
			// no request here, and this is the last level of the fan-out, so
			// the wait on the details costs nothing.
			Supplier<@Nullable Boolean> securityFixesEndpoint = optIn
					.automatedSecurityFixes()
							? fanout.readDeclared(
									Drifty.GroupName.AUTOMATED_SECURITY_FIXES,
									() -> details.get()
											.securityAndAnalysis() == null
											&& client.getAutomatedSecurityFixes(
													org,
													name
											),
									null
							)
							: notRead();

			// The owner's plan is asked only for a private repository whose
			// wiki is off, as it always is on a Free account. A public
			// repository or one with its wiki on sends nothing, and an
			// account's repositories share one read. It waits on the details
			// the way /pages does, at the last level.
			Supplier<@Nullable String> paidSettings = archived ? () -> null
					: fanout.read(
							Drifty.GroupName.REPO_SETTINGS,
							() -> planUnavailable(details.get(), ref),
							null
					);
			Supplier<@Nullable String> paidRulesets = archived ? () -> null
					: fanout.read(
							Drifty.GroupName.RULESETS,
							() -> planUnavailable(details.get(), ref),
							null
					);

			Supplier<GraphQlBranchRules> hiddenRules = archived
					|| declaredBranches.isEmpty()
					|| !managed.manages(Drifty.GroupName.BRANCH_PROTECTION)
							? () -> GraphQlBranchRules.NONE
							: fanout.start(
									() -> hiddenRules(
											graph.get(),
											declaredBranches,
											org,
											name
									)
							);

			Supplier<Map<String, Supplier<Set<StatusCheck>>>> openChecks = archived
					|| !managed.manages(Drifty.GroupName.BRANCH_PROTECTION)
							? Map::of
							: fanout.start(
									() -> openChecks(fanout, graph.get(), ref)
							);

			Supplier<BranchProtections> branchProtections = archived
					? () -> BranchProtections.NONE
					: fanout.read(
							Drifty.GroupName.BRANCH_PROTECTION,
							() -> namingApps(
									notingPatternRules(
											branchProtections(
													graph,
													details.get(),
													ref,
													declaredBranches
											),
											hiddenRules
									),
									openChecks
							),
							BranchProtections.NONE
					);

			Supplier<List<ActualSecret>> secrets = fanout.read(
					Drifty.GroupName.ACTION_SECRETS,
					() -> secrets(client.getActionSecrets(org, name)),
					List.of()
			);

			Supplier<List<ActualSecret>> dependabotSecrets = fanout.read(
					Drifty.GroupName.DEPENDABOT_SECRETS,
					() -> secrets(
							client.getSecrets(ref, SecretStore.DEPENDABOT)
					),
					List.of()
			);

			Supplier<List<ActualVariable>> variables = fanout.read(
					Drifty.GroupName.ACTION_VARIABLES,
					() -> variables(client.getActionVariables(org, name)),
					List.of()
			);

			Supplier<Environments> environments = fetchEnvironments(
					fanout,
					org,
					name,
					managed
			);

			Supplier<@Nullable ActualWorkflowPermissions> workflowPermissions = fanout
					.read(
							Drifty.GroupName.WORKFLOW_PERMISSIONS,
							() -> ActualTypes.workflowPermissions(
									client.getWorkflowPermissions(org, name)
							),
							null
					);

			Supplier<List<ActualWorkflow>> workflows = archived ? List::of
					: fanout.read(
							Drifty.GroupName.WORKFLOW_STATE,
							() -> workflows(
									ref,
									namesDisabledWorkflows,
									sendsGraph
											? () -> graph.get().workflowFiles()
											: () -> client
													.getWorkflowFiles(org, name)
							),
							List.of()
					);

			Supplier<@Nullable ActualRepositoryActionsPermissions> actionsPermissions = optIn
					.actionsPermissions()
							? fanout.readDeclared(
									Drifty.GroupName.ACTIONS_PERMISSIONS,
									() -> actionsPermissions(ref, optIn),
									null
							)
							: () -> null;

			// Waits on the details, which say whether the repository is
			// public: GitHub has no such approval on any other.
			Supplier<ForkPullRequestApproval.@Nullable Policy> forkPullRequestApproval = optIn
					.forkPullRequestApproval()
							? fanout.readDeclared(
									Drifty.GroupName.FORK_PULL_REQUEST_APPROVAL,
									() -> forkPullRequestApproval(
											details.get(),
											ref
									),
									null
							)
							: () -> null;

			Supplier<@Nullable ActualArtifactAndLogRetention> artifactAndLogRetention = optIn
					.artifactAndLogRetention()
							? fanout.readDeclared(
									Drifty.GroupName.ARTIFACT_AND_LOG_RETENTION,
									() -> ActualTypes.artifactAndLogRetention(
											client.getArtifactAndLogRetention(
													ref
											)
									),
									null
							)
							: () -> null;

			// These two wait on the details as well: GitHub answers 422 for
			// both on a public repository.
			Supplier<ActionsAccessLevel.@Nullable Level> actionsAccessLevel = optIn
					.actionsAccessLevel()
							? fanout.readDeclared(
									Drifty.GroupName.ACTIONS_ACCESS_LEVEL,
									() -> actionsAccessLevel(
											details.get(),
											ref
									),
									null
							)
							: () -> null;

			Supplier<@Nullable ActualPrivateForkPullRequestWorkflows> privateForkPullRequestWorkflows = optIn
					.privateForkPullRequestWorkflows()
							? fanout.readDeclared(
									Drifty.GroupName.PRIVATE_FORK_PULL_REQUEST_WORKFLOWS,
									() -> privateForkPullRequestWorkflows(
											details.get(),
											ref
									),
									null
							)
							: () -> null;

			Supplier<List<ActualRuleset>> rulesets = archived ? List::of
					: fanout.read(
							Drifty.GroupName.RULESETS,
							() -> rulesets(fanout, graph.get(), org, name),
							List.of()
					);

			// has_pages answers what GET .../pages answers with a 404,
			// without spending the round trip on it: 37 of one account's 45
			// active repositories had no site. It is read off the details
			// response rather than off the account listing, which is what
			// keeps the listing off the critical path — the wait costs
			// nothing, because this is the last level of the fan-out and has
			// nothing below it.
			Supplier<Optional<PagesResponse>> pages = archived ? Optional::empty
					: fanout.read(
							Drifty.GroupName.PAGES,
							() -> details.get().hasPages()
									? client.getPages(org, name)
									: Optional.empty(),
							Optional.empty()
					);

			Supplier<List<ActualWebhook>> webhooks = fanout.read(
					Drifty.GroupName.WEBHOOKS,
					() -> webhooks(client.getRepoWebhooks(org, name)),
					List.of()
			);

			Supplier<@Nullable List<ActualAutolink>> autolinks = optIn
					.autolinks()
							? fanout.readDeclared(
									Drifty.GroupName.AUTOLINKS,
									() -> fetchAutolinks(ref),
									null
							)
							: () -> null;

			Supplier<@Nullable List<ActualActionsPolicy>> actionsPolicies = optIn
					.actionsPolicies()
							? fanout.readDeclared(
									Drifty.GroupName.ACTIONS_POLICIES,
									() -> actionsPolicies(fanout, ref),
									null
							)
							: () -> null;

			Supplier<@Nullable List<ActualLabel>> labels = optIn.labels()
					? fanout.readDeclared(
							Drifty.GroupName.LABELS,
							() -> client.getLabels(ref)
									.stream()
									.map(ActualTypes::label)
									.toList(),
							null
					)
					: () -> null;

			Supplier<@Nullable ActualOidcSubjectClaim> oidcSubjectClaim = optIn
					.oidcSubjectClaim()
							? fanout.readDeclared(
									Drifty.GroupName.OIDC_SUBJECT_CLAIM,
									() -> ActualTypes.oidcSubjectClaim(
											client.getOidcSubjectClaim(ref)
									),
									null
							)
							: () -> null;

			Supplier<@Nullable ActualActionsCache> actionsCache = actionsCache(
					fanout,
					ref,
					managed,
					optIn
			);

			Supplier<@Nullable ActualPullRequestLimit> pullRequestLimit = pullRequestLimit(
					fanout,
					ref,
					managed,
					optIn,
					details
			);

			Supplier<@Nullable List<ActualDeployKey>> deployKeys = optIn
					.deployKeys()
							? fanout.readDeclared(
									Drifty.GroupName.DEPLOY_KEYS,
									() -> fetchDeployKeys(ref),
									null
							)
							: () -> null;

			Supplier<@Nullable List<ActualSecret>> codespacesSecrets = optIn
					.codespacesSecrets()
							? fanout.readDeclared(
									Drifty.GroupName.CODESPACES_SECRETS,
									() -> secrets(
											client.getSecrets(
													ref,
													SecretStore.CODESPACES
											)
									),
									null
							)
							: () -> null;

			Supplier<@Nullable List<ActualSecret>> agentsSecrets = optIn
					.agentsSecrets()
							? fanout.readDeclared(
									Drifty.GroupName.AGENTS_SECRETS,
									() -> secrets(
											client.getSecrets(
													ref,
													SecretStore.AGENTS
											)
									),
									null
							)
							: () -> null;

			Supplier<@Nullable List<ActualVariable>> agentsVariables = optIn
					.agentsVariables()
							? fanout.readDeclared(
									Drifty.GroupName.AGENTS_VARIABLES,
									() -> variables(
											client.getAgentsVariables(ref)
									),
									null
							)
							: () -> null;

			// Waits on the details: GitHub ignores a labeled runner on a public
			// repository.
			Supplier<@Nullable ActualDependabotRunner> dependabotRunner = optIn
					.dependabotRunner()
							? fanout.readDeclared(
									Drifty.GroupName.DEPENDABOT_RUNNER,
									() -> dependabotRunner(details.get(), ref),
									null
							)
							: () -> null;

			Supplier<@Nullable ActualCopilotCodeReview> copilotCodeReview = optIn
					.copilotCodeReview()
							? fanout.readDeclared(
									Drifty.GroupName.COPILOT_CODE_REVIEW,
									() -> fetchCopilotCodeReview(ref),
									null
							)
							: () -> null;

			Supplier<@Nullable ActualCodeQuality> codeQuality = optIn
					.codeQuality()
							? fanout.readDeclared(
									Drifty.GroupName.CODE_QUALITY,
									() -> fetchCodeQuality(ref),
									null
							)
							: () -> null;

			Supplier<@Nullable Reading<ActualRepositoryAiScan>> aiScan = optIn
					.aiScan()
							? fanout.read(
									Drifty.GroupName.AI_SCAN,
									() -> fetchAiScan(ref),
									null
							)
							: () -> null;

			Supplier<List<ActualCustomPropertyValue>> customPropertyValues = fetchCustomPropertyValues(
					fanout,
					org,
					name,
					managed,
					details
			);

			// Teams only exist under an organization; that endpoint 404s on a
			// personal account's repository too. The two reads are one group,
			// so they are started apart and joined inside one
			// FetchFailures.read: either failing leaves collaborators null and
			// records one failure, the way the single sequential read did.
			boolean wantCollaborators = managed
					.manages(Drifty.GroupName.COLLABORATORS);
			Supplier<Listed> collaboratorList = wantCollaborators
					? fanout.start(
							() -> collaboratorList(
									graph.get(),
									ref,
									() -> !archived
											&& optIn.collaboratorCustomRoles()
											&& organizationOwned(details)
							)
					) : () -> new Listed(List.of(), null);
			Supplier<List<RepoTeamResponse>> teams = wantCollaborators
					? fanout.start(
							() -> organizationOwned(details)
									? client.getRepoTeams(org, name)
									: List.of()
					) : List::of;
			// The listing documents no value for a custom role.
			Map<String, Supplier<Reading<Optional<String>>>> teamRoles = new TreeMap<>();
			if (wantCollaborators && !archived) {
				for (String slug : optIn.teamCustomRoles()) {
					teamRoles
							.put(
									slug,
									fanout.start(
											() -> failures.reading(
													() -> organizationOwned(
															details
													) ? Optional.ofNullable(client.getTeamRepositoryRole(slug, ref)) : Optional.<String>empty()
											)
									)
							);
				}
			}

			Supplier<ActualCollaborators> collaborators = wantCollaborators
					? () -> failures.read(
							Drifty.GroupName.COLLABORATORS,
							() -> collaborators(
									collaboratorList.get(),
									teams.get(),
									teamRoles,
									org,
									organizationOwned(details)
							),
							null
					)
					: () -> null;

			// Joined first, and outside every FetchFailures.read: a repository
			// whose own details cannot be read has no state to compare, and
			// the reads that wait on it would otherwise report its failure
			// under their own group's name. Everything else is joined below,
			// in the order the state's own fields are declared.
			RepositoryDetailsResponse repoDetails = details.get();
			SecurityFlags flags = security.get();
			Environments envs = environments.get();
			BranchProtections protections = branchProtections.get();
			ActualRepository repository = ActualTypes.repository(repoDetails);
			if (repository.mergeSettingsWithheld()) {
				failures.incomplete(
						Drifty.GroupName.REPO_SETTINGS,
						RepoSettingsDriftGroup.MERGE_SETTINGS_WITHHELD
				);
			}

			return new RepositoryState(
					ref,
					repository,
					ActualTypes.securityAndAnalysis(repoDetails),
					flags.vulnAlerts(),
					repoDetails.securityAndAnalysis() != null ? Boolean.valueOf(
							ActualTypes.dependabotSecurityUpdates(repoDetails)
					) : securityFixesEndpoint.get(),
					flags.immutableReleases(),
					flags.privateVulnerabilityReporting(),
					flags.codeScanningDefaultSetup(),
					protections.byBranch(),
					rulesets.get(),
					secrets.get(),
					envs.environments(),
					envs.secrets(),
					workflowPermissions.get(),
					pages.get().map(ActualTypes::pages),
					variables.get(),
					envs.variables(),
					webhooks.get(),
					customPropertyValues.get(),
					collaborators.get(),
					workflows.get(),
					dependabotSecrets.get(),
					new UnavailableFeatures(
							paidSettings.get(),
							paidRulesets.get(),
							ActualTypes.securityAndAnalysisUnavailable(
									repoDetails
							),
							flags.codeScanningUnavailable(),
							protections.unavailable(),
							ActualTypes.forkPullRequestApprovalUnavailable(
									repoDetails
							),
							ActualTypes.privateActionsUnavailable(repoDetails),
							ActualTypes
									.pullRequestLimitUnavailable(repoDetails),
							flags.immutableReleasesOffUnavailable()
					),
					actionsPermissions.get(),
					forkPullRequestApproval.get(),
					artifactAndLogRetention.get(),
					actionsAccessLevel.get(),
					privateForkPullRequestWorkflows.get(),
					autolinks.get(),
					labels.get(),
					oidcSubjectClaim.get(),
					actionsCache.get(),
					pullRequestLimit.get(),
					deployKeys.get(),
					codespacesSecrets.get(),
					agentsSecrets.get(),
					agentsVariables.get(),
					dependabotRunner.get(),
					copilotCodeReview.get(),
					codeQuality.get(),
					issueCreationPolicy.get(),
					sponsorships.get(),
					protections.byPattern(),
					protections.absent(),
					flags.codeScanningDefaultSetupOptions(),
					actionsPolicies.get(),
					aiScan.get()
			);
		}
	}

	private static Set<GraphQlSetting> graphQlSettings(
			ManagedGroups<Drifty.GroupName> managed,
			OptInReads optIn
	) {
		var settings = EnumSet.noneOf(GraphQlSetting.class);
		if (optIn.issueCreationPolicy()
				&& managed.manages(Drifty.GroupName.ISSUE_CREATION_POLICY)) {
			settings.add(GraphQlSetting.ISSUE_CREATION_POLICY);
		}
		if (optIn.sponsorships()
				&& managed.manages(Drifty.GroupName.SPONSORSHIPS)) {
			settings.add(GraphQlSetting.SPONSORSHIPS);
		}
		return settings;
	}

	/**
	 * The workflows with a file on the default branch. GitHub goes on listing
	 * one whose file is gone, in the state it had last.
	 * <p>
	 * {@code files} is asked only where it can change the comparison: for a
	 * workflow somebody or GitHub switched off, or when the config names one.
	 * So a list the token cannot read fails no repository whose workflows all
	 * run.
	 */
	private List<ActualWorkflow> workflows(
			RepoRef ref,
			boolean namesDisabledWorkflows,
			Supplier<Set<String>> files
	) {
		List<ActualWorkflow> listed = ActualTypes
				.workflows(client.getWorkflows(ref.owner(), ref.name()));
		boolean fileMatters = listed.stream()
				.anyMatch(
						workflow -> namesDisabledWorkflows || workflow
								.state() == WorkflowState.DISABLED_INACTIVITY
								|| workflow
										.state() == WorkflowState.DISABLED_MANUALLY
				);
		if (!fileMatters) {
			return listed;
		}
		Set<String> present = files.get();
		return listed.stream()
				.filter(workflow -> present.contains(workflow.fileName()))
				.toList();
	}

	/**
	 * The policy, and behind it the allow-list: GitHub answers 409 for the list
	 * of a repository that does not have one, or whose Actions are off.
	 */
	private ActualRepositoryActionsPermissions actionsPermissions(
			RepoRef ref,
			OptInReads optIn
	) {
		var permissions = client.getActionsPermissions(ref);
		return ActualTypes.actionsPermissions(
				permissions,
				optIn.selectedActions() && permissions.enabled()
						&& permissions
								.allowedActions() == AllowedActions.SELECTED
										? client.getSelectedActions(ref)
										: null
		);
	}

	private ForkPullRequestApproval.@Nullable Policy forkPullRequestApproval(
			RepositoryDetailsResponse details,
			RepoRef ref
	) {
		if (ActualTypes.forkPullRequestApprovalUnavailable(details) != null) {
			return null;
		}
		return client.getForkPullRequestApproval(ref).approvalPolicy();
	}

	private ActionsAccessLevel.@Nullable Level actionsAccessLevel(
			RepositoryDetailsResponse details,
			RepoRef ref
	) {
		return ActualTypes.privateActionsUnavailable(details) != null ? null
				: client.getActionsAccessLevel(ref).accessLevel();
	}

	private @Nullable ActualIssueCreationPolicy issueCreationPolicy(
			GraphQlRepositoryResponse graph
	) {
		var issues = ActualTypes
				.issueCreationPolicy(graph.issueCreationPolicy());
		String policy = failures.declarable(
				Drifty.GroupName.ISSUE_CREATION_POLICY,
				"policy",
				List.of(Drifty.IssueCreationPolicy.values()),
				issues.policy()
		);
		return policy == null ? null : issues;
	}

	/** The list leaves out the rules, so each policy is read by itself. */
	private List<ActualActionsPolicy> actionsPolicies(
			Fanout<Drifty.GroupName> fanout,
			RepoRef ref
	) {
		List<Supplier<ActionsPolicyResponse>> reads = client
				.listActionsPolicies(ref)
				.stream()
				.filter(
						policy -> policy
								.sourceType() == RulesetSourceType.REPOSITORY
				)
				.map(
						policy -> fanout.start(
								() -> client.getActionsPolicy(ref, policy.id())
						)
				)
				.toList();
		List<ActualActionsPolicy> policies = reads.stream()
				.map(Supplier::get)
				.map(ActualTypes::actionsPolicy)
				.toList();
		for (ActualActionsPolicy policy : policies) {
			String reason = policy.undeclarable();
			if (reason != null) {
				failures.incomplete(
						Drifty.GroupName.ACTIONS_POLICIES,
						"the policy " + policy.name()
								+ " cannot be declared in a config: " + reason
								+ ". Drop actions_policies from managed to have drifty manage the others"
				);
			}
		}
		return policies;
	}

	private @Nullable ActualDependabotRunner dependabotRunner(
			RepositoryDetailsResponse details,
			RepoRef ref
	) {
		if (ActualTypes.privateActionsUnavailable(details) != null) {
			return null;
		}
		var runner = ActualTypes
				.dependabotRunner(client.getDependabotRunnerSettings(ref));
		return failures.declarable(
				Drifty.GroupName.DEPENDABOT_RUNNER,
				runner,
				runner.standard() || runner.label() != null ? null
						: "the config cannot express what GitHub reports: runner type "
								+ runner.runnerType() + ", labels "
								+ runner.runnerLabels()
		);
	}

	private @Nullable ActualPrivateForkPullRequestWorkflows privateForkPullRequestWorkflows(
			RepositoryDetailsResponse details,
			RepoRef ref
	) {
		return ActualTypes.privateActionsUnavailable(details) != null ? null
				: ActualTypes.privateForkPullRequestWorkflows(
						client.getPrivateForkPullRequestWorkflows(ref)
				);
	}

	/**
	 * Two requests and one group, so they are started apart and joined inside
	 * one read, as the collaborators and teams are.
	 */
	private Supplier<@Nullable ActualActionsCache> actionsCache(
			Fanout<Drifty.GroupName> fanout,
			RepoRef ref,
			ManagedGroups<Drifty.GroupName> managed,
			OptInReads optIn
	) {
		boolean retention = optIn.actionsCacheRetention();
		boolean size = optIn.actionsCacheSize();
		if (!managed.manages(Drifty.GroupName.ACTIONS_CACHE)
				|| !retention && !size) {
			return () -> null;
		}
		@Nullable
		Supplier<Long> days = retention ? fanout.start(
				() -> ActualTypes.actionsCacheRetention(
						client.getActionsCacheRetention(ref)
				)
		) : null;
		@Nullable
		Supplier<Long> gigabytes = size ? fanout.start(
				() -> ActualTypes
						.actionsCacheStorage(client.getActionsCacheStorage(ref))
		) : null;
		return () -> failures
				.readDeclared(Drifty.GroupName.ACTIONS_CACHE, () -> {
					try {
						return new ActualActionsCache(
								days == null ? null : days.get(),
								gigabytes == null ? null : gigabytes.get(),
								null
						);
					} catch (FeatureUnavailableException e) {
						return new ActualActionsCache(
								null,
								null,
								e.getMessage()
						);
					}
				}, null);
	}

	private ActualCopilotCodeReview fetchCopilotCodeReview(RepoRef ref) {
		var review = ActualTypes
				.copilotCodeReview(client.getCopilotCodeReview(ref));
		return new ActualCopilotCodeReview(
				review.reviewEffort(),
				review.availableReviewEfforts(),
				failures.declarable(
						Drifty.GroupName.COPILOT_CODE_REVIEW,
						"severity filter",
						List.of(Drifty.CopilotReviewSeverityFilter.values()),
						review.severityFilter()
				),
				review.customInstructions(),
				review.mcp(),
				review.publicRepositorySearch()
		);
	}

	private @Nullable ActualCodeQuality fetchCodeQuality(RepoRef ref) {
		ActualCodeQuality quality;
		try {
			quality = ActualTypes.codeQuality(client.getCodeQualitySetup(ref));
		} catch (FeatureUnavailableException e) {
			return ActualCodeQuality
					.unavailable(String.valueOf(e.getMessage()));
		}
		var group = Drifty.GroupName.CODE_QUALITY;
		String state = failures.declarable(
				group,
				"state",
				List.of(ActualCodeQuality.ON, ActualCodeQuality.OFF),
				quality.state()
		);
		if (state == null) {
			return null;
		}
		if (!quality.on()) {
			return quality;
		}
		return new ActualCodeQuality(
				state,
				failures.declarable(
						group,
						"runner type",
						List.of(
								Drifty.RepositoryCodeScanningRunnerType.values()
						),
						quality.runnerType()
				),
				quality.runnerLabel(),
				failures.declarable(
						group,
						"AI findings",
						List.of(Drifty.CodeQualityAiFindings.values()),
						quality.aiFindings()
				),
				null
		);
	}

	/** The plan or the token's rights may refuse it, and nothing else. */
	private @Nullable Reading<ActualRepositoryAiScan> fetchAiScan(RepoRef ref) {
		try {
			return Reading
					.of(ActualTypes.repositoryAiScan(client.getAiScan(ref)));
		} catch (ReadRefusedException e) {
			String reason = String.valueOf(e.getMessage());
			return failures.declarable(
					Drifty.GroupName.AI_SCAN,
					Reading.<ActualRepositoryAiScan>refused(reason),
					reason
			);
		}
	}

	private @Nullable List<ActualAutolink> fetchAutolinks(RepoRef ref) {
		List<ActualAutolink> autolinks = client.getAutolinks(ref)
				.stream()
				.map(ActualTypes::autolink)
				.toList();
		return failures.declarable(
				Drifty.GroupName.AUTOLINKS,
				autolinks,
				ActualTypes.undeclarable(autolinks)
		);
	}

	/**
	 * Every key GitHub has switched off is reported by a check, declared or
	 * not, so an export leaves the group unmanaged.
	 */
	private @Nullable List<ActualDeployKey> fetchDeployKeys(RepoRef ref) {
		List<ActualDeployKey> keys = client.getDeployKeys(ref)
				.stream()
				.map(ActualTypes::deployKey)
				.toList();
		if (keys.stream().anyMatch(ActualDeployKey::switchedOff)) {
			failures.incomplete(
					Drifty.GroupName.DEPLOY_KEYS,
					ActualDeployKey.SWITCHED_OFF
			);
		}
		return failures.declarable(
				Drifty.GroupName.DEPLOY_KEYS,
				keys,
				ActualTypes.undeclarableTitle(keys)
		);
	}

	/**
	 * Each of the two waits on the details, which say whether the repository is
	 * public, and on nothing else. GitHub answers 405 to both on any other.
	 */
	private Supplier<@Nullable ActualPullRequestLimit> pullRequestLimit(
			Fanout<Drifty.GroupName> fanout,
			RepoRef ref,
			ManagedGroups<Drifty.GroupName> managed,
			OptInReads optIn,
			Supplier<RepositoryDetailsResponse> details
	) {
		if (!managed.manages(Drifty.GroupName.PULL_REQUEST_LIMIT)) {
			return () -> null;
		}
		BooleanSupplier available = () -> ActualTypes
				.pullRequestLimitUnavailable(details.get()) == null;
		Supplier<Optional<ActualPullRequestLimit.Cap>> cap = optIn
				.pullRequestCap()
						? fanout.start(
								() -> available.getAsBoolean() ? Optional.of(
										ActualTypes.pullRequestCap(
												client.getPullRequestCreationCap(
														ref
												)
										)
								) : Optional.empty()
						)
						: Optional::empty;
		Supplier<Optional<List<String>>> bypassUsers = optIn
				.pullRequestBypassUsers()
						? fanout.start(
								() -> available.getAsBoolean() ? Optional.of(
										client.getPullRequestBypassList(ref)
								) : Optional.empty()
						)
						: Optional::empty;
		return () -> failures.readDeclared(
				Drifty.GroupName.PULL_REQUEST_LIMIT,
				() -> new ActualPullRequestLimit(
						cap.get().orElse(null),
						bypassUsers.get().orElse(null)
				),
				null
		);
	}

	/**
	 * Custom properties are an organization's schema; the values endpoint 404s
	 * on a personal account's repository, and no token scope changes that.
	 * Which is why this is the one group read that waits on the repository's
	 * own details: the owner's type is what says whether to ask at all, and
	 * asking it outside {@link FetchFailures#read} is what keeps a failed
	 * details request from being reported as this group's.
	 */
	private Supplier<List<ActualCustomPropertyValue>> fetchCustomPropertyValues(
			Fanout<Drifty.GroupName> fanout,
			String org,
			String name,
			ManagedGroups<Drifty.GroupName> managed,
			Supplier<RepositoryDetailsResponse> details
	) {
		if (!managed.manages(Drifty.GroupName.CUSTOM_PROPERTIES)) {
			return List::of;
		}
		return fanout.start(() -> {
			if (!organizationOwned(details)) {
				return List.of();
			}
			return failures.read(
					Drifty.GroupName.CUSTOM_PROPERTIES,
					() -> client.getRepoCustomPropertyValues(org, name)
							.stream()
							.map(ActualTypes::customPropertyValue)
							.toList(),
					List.of()
			);
		});
	}

	/**
	 * Whether an organization owns the repository, which two of its endpoints
	 * exist only under. Reads it back off {@code details} rather than off the
	 * listing summary so the answer comes from the one response every other
	 * repository field is read from.
	 */
	private static boolean organizationOwned(
			Supplier<RepositoryDetailsResponse> details
	) {
		return ActualTypes.repository(details.get()).organizationOwned();
	}

	private static List<ActualVariable> variables(
			List<VariableResponse> responses
	) {
		return responses.stream().map(ActualTypes::variable).toList();
	}

	/**
	 * The groups {@link #fetchState} could not read, for the exporter to note.
	 */
	List<FetchFailures.Failure> fetchFailures() {
		return failures.failures();
	}

	/**
	 * The three groups that share the environment listing, read together.
	 * <p>
	 * The listing is one request all three need, but each per-environment read
	 * below it is its own request and fails independently of the listing and of
	 * the others — wrapping the whole block under one group name would blame a
	 * secrets-only 403 on {@code environment_config}, and would throw away an
	 * already-fetched listing when only the variables read failed.
	 */
	private Supplier<Environments> fetchEnvironments(
			Fanout<Drifty.GroupName> fanout,
			String org,
			String name,
			ManagedGroups<Drifty.GroupName> managed
	) {
		boolean wantEnvConfig = managed
				.manages(Drifty.GroupName.ENVIRONMENT_CONFIG);
		boolean wantEnvSecrets = managed
				.manages(Drifty.GroupName.ENVIRONMENT_SECRETS);
		boolean wantEnvVariables = managed
				.manages(Drifty.GroupName.ENVIRONMENT_VARIABLES);
		if (!wantEnvConfig && !wantEnvSecrets && !wantEnvVariables) {
			return () -> Environments.NONE;
		}
		return fanout.start(() -> {
			// Without the list each of them would take GitHub to have none.
			var listing = fanout.start(() -> client.getEnvironments(org, name));
			List<EnvironmentDetailsResponse> listed = List.of();
			for (var group : List.of(
					Drifty.GroupName.ENVIRONMENT_CONFIG,
					Drifty.GroupName.ENVIRONMENT_SECRETS,
					Drifty.GroupName.ENVIRONMENT_VARIABLES
			)) {
				if (managed.manages(group)) {
					listed = failures.read(group, listing, List.of());
				}
			}
			List<PendingEnvironment> pending = listed.stream()
					.map(
							env -> new PendingEnvironment(
									env,
									fanout.start(
											() -> failures.read(
													Drifty.GroupName.ENVIRONMENT_CONFIG,
													() -> branchPolicies(
															org,
															name,
															env,
															wantEnvConfig
													),
													List.of()
											)
									),
									wantEnvSecrets ? fanout.start(
											() -> failures.read(
													Drifty.GroupName.ENVIRONMENT_SECRETS,
													() -> secrets(
															client.getEnvironmentSecrets(
																	org,
																	name,
																	env.name()
															)
													),
													List.of()
											)
									) : null,
									wantEnvVariables ? fanout.start(
											() -> failures.read(
													Drifty.GroupName.ENVIRONMENT_VARIABLES,
													() -> variables(
															client.getEnvironmentVariables(
																	org,
																	name,
																	env.name()
															)
													),
													List.of()
											)
									) : null
							)
					)
					.toList();

			Map<String, ActualEnvironment> environments = new LinkedHashMap<>();
			Map<String, List<ActualSecret>> envSecrets = new LinkedHashMap<>();
			Map<String, List<ActualVariable>> envVariables = new LinkedHashMap<>();
			for (PendingEnvironment env : pending) {
				String envName = env.env().name();
				environments.put(
						envName,
						ActualTypes.environment(env.env(), env.policies().get())
				);
				var envSecretsRead = env.secrets();
				if (envSecretsRead != null) {
					envSecrets.put(envName, envSecretsRead.get());
				}
				var envVariablesRead = env.variables();
				if (envVariablesRead != null) {
					envVariables.put(envName, envVariablesRead.get());
				}
			}
			return new Environments(environments, envSecrets, envVariables);
		});
	}

	/**
	 * One environment's three reads, already sent, waiting to be collected.
	 * {@code secrets} and {@code variables} are null when their group is
	 * unmanaged — no request was sent for them.
	 */
	private record PendingEnvironment(
			EnvironmentDetailsResponse env,
			Supplier<List<DeploymentBranchPolicyResponse>> policies,
			@Nullable Supplier<List<ActualSecret>> secrets,
			@Nullable Supplier<List<ActualVariable>> variables
	) {
	}

	/** What the environment listing and the reads under it produced. */
	private record Environments(
			Map<String, ActualEnvironment> environments,
			Map<String, List<ActualSecret>> secrets,
			Map<String, List<ActualVariable>> variables
	) {

		private static final Environments NONE = new Environments(
				Map.of(),
				Map.of(),
				Map.of()
		);

	}

	/**
	 * The custom branch policies of one environment: one request per
	 * environment that has them on, since the endpoint 404s otherwise, and only
	 * for {@code environment_config}, the group that compares them.
	 */
	private List<DeploymentBranchPolicyResponse> branchPolicies(
			String org,
			String name,
			EnvironmentDetailsResponse env,
			boolean wantEnvConfig
	) {
		var policy = env.deploymentBranchPolicy();
		if (!wantEnvConfig || policy == null
				|| !policy.customBranchPolicies()) {
			return List.of();
		}
		return client.getDeploymentBranchPolicies(org, name, env.name());
	}

	/** Generic, because SpotBugs refuses a lambda returning a null Boolean. */
	private static <T> Supplier<@Nullable T> notRead() {
		return () -> null;
	}

	private static List<ActualSecret> secrets(List<Secret> responses) {
		return responses.stream().map(ActualTypes::secret).toList();
	}

	/**
	 * Five independent flags, five requests, all in flight together. Each is
	 * its own group because each is its own request, and an unmanaged one sends
	 * nothing.
	 */
	/**
	 * Vulnerability alerts come off the GraphQL query; the other three are
	 * their own endpoints, none of which GraphQL exposes.
	 */
	private Supplier<SecurityFlags> fetchSecurityFlags(
			Fanout<Drifty.GroupName> fanout,
			Supplier<GraphQlRepositoryResponse> graph,
			OptInReads optIn,
			String org,
			String name
	) {
		Supplier<Optional<Boolean>> vulnAlerts = optIn.vulnerabilityAlerts()
				? fanout.readDeclared(
						Drifty.GroupName.VULNERABILITY_ALERTS,
						() -> Optional.of(graph.get().vulnerabilityAlerts()),
						Optional.empty()
				)
				: Optional::empty;
		Supplier<@Nullable ImmutableReleasesResponse> immutableReleases = optIn
				.immutableReleases()
						? fanout.readDeclared(
								Drifty.GroupName.IMMUTABLE_RELEASES,
								() -> client.getImmutableReleases(org, name)
										.orElse(IMMUTABLE_RELEASES_OFF),
								null
						)
						: notRead();
		Supplier<@Nullable Boolean> privateVulnerabilityReporting = optIn
				.privateVulnerabilityReporting()
						? fanout.readDeclared(
								Drifty.GroupName.PRIVATE_VULNERABILITY_REPORTING,
								() -> client.getPrivateVulnerabilityReporting(
										org,
										name
								),
								null
						)
						: notRead();
		Supplier<CodeScanning> codeScanning = optIn.codeScanningDefaultSetup()
				? fanout.readDeclared(
						Drifty.GroupName.CODE_SCANNING_DEFAULT_SETUP,
						() -> codeScanning(org, name),
						CodeScanning.UNREAD
				)
				: () -> CodeScanning.UNREAD;
		return () -> {
			ImmutableReleasesResponse releases = immutableReleases.get();
			return new SecurityFlags(
					vulnAlerts.get().orElse(null),
					releases == null ? null
							: Boolean.valueOf(releases.enabled()),
					releases == null ? null
							: ActualTypes
									.immutableReleasesOffUnavailable(releases),
					privateVulnerabilityReporting.get(),
					codeScanning.get().enabled(),
					codeScanning.get().options(),
					codeScanning.get().unavailable()
			);
		};
	}

	/**
	 * @param all          who has direct access
	 * @param rolesRefused why GitHub does not name the custom roles among them
	 */
	private record Listed(
			List<CollaboratorResponse> all,
			@Nullable String rolesRefused
	) {
	}

	/**
	 * Only REST names custom roles, and it may refuse a token that gets the
	 * query's list. That one stands in then, as nothing else needs the names.
	 */
	private Listed collaboratorList(
			GraphQlRepositoryResponse graph,
			RepoRef ref,
			BooleanSupplier customRoles
	) {
		if (graph.collaboratorsCutOff()) {
			return new Listed(
					client.getCollaborators(ref.owner(), ref.name()),
					null
			);
		}
		if (graph.collaborators().isEmpty() || !customRoles.getAsBoolean()) {
			return new Listed(graph.collaborators(), null);
		}
		return failures
				.reading(() -> client.getCollaborators(ref.owner(), ref.name()))
				.fold(
						all -> new Listed(all, null),
						reason -> new Listed(graph.collaborators(), reason)
				);
	}

	private ActualCollaborators collaborators(
			Listed users,
			List<RepoTeamResponse> teams,
			Map<String, Supplier<Reading<Optional<String>>>> teamRoles,
			String owner,
			boolean organizationOwned
	) {
		var roles = new HashMap<String, String>();
		var refused = new HashMap<String, String>();
		teamRoles.forEach((slug, read) -> {
			Optional<String> role = read.get().fold(name -> name, reason -> {
				refused.put(slug, reason);
				return Optional.empty();
			});
			role.ifPresent(name -> roles.put(slug, name));
		});
		var collaborators = ActualTypes
				.withTeamRoles(
						ActualTypes.collaborators(users.all(), teams, owner),
						roles
				)
				.refusing(users.rolesRefused(), refused);
		ActualTypes.unreadRoles(collaborators, organizationOwned)
				.forEach(
						reason -> failures.incomplete(
								Drifty.GroupName.COLLABORATORS,
								reason
						)
				);
		return collaborators;
	}

	/**
	 * Code scanning default setup, or GitHub's reason the repository cannot
	 * have it. Its endpoint answers that with a 403, the status a token without
	 * the scope gets too, so the client tells the two apart by GitHub's message
	 * and only the second arrives here as a value.
	 */
	private CodeScanning codeScanning(String org, String name) {
		try {
			var options = client.getCodeScanningDefaultSetup(org, name)
					.filter(CodeScanningDefaultSetupResponse::isEnabled)
					.map(ActualTypes::codeScanningDefaultSetupOptions)
					.orElse(null);
			return new CodeScanning(options != null, options, null);
		} catch (FeatureUnavailableException e) {
			return new CodeScanning(false, null, e.getMessage());
		}
	}

	/** Default setup is off where it has no options. */
	private record CodeScanning(
			@Nullable Boolean enabled,
			@Nullable ActualCodeScanningDefaultSetupOptions options,
			@Nullable String unavailable
	) {

		private static final CodeScanning UNREAD = new CodeScanning(
				null,
				null,
				null
		);

	}

	/**
	 * Why a private repository cannot have what takes a paid plan, or
	 * {@code null} when it can, or when nothing says otherwise. A wiki that is
	 * on says that it can.
	 */
	private @Nullable String planUnavailable(
			RepositoryDetailsResponse details,
			RepoRef ref
	) {
		ActualRepository repository = ActualTypes.repository(details);
		if (repository.visibility() == RepositoryVisibility.PUBLIC
				|| repository.hasWiki()) {
			return null;
		}
		return plans.unavailable(ref, repository.organizationOwned());
	}

	/**
	 * A repository's protections by branch, or why it can have none.
	 */
	private record BranchProtections(
			Map<String, ActualBranchProtection> byBranch,
			Map<String, Set<String>> byPattern,
			Set<String> absent,
			@Nullable String unavailable
	) {

		private static final BranchProtections NONE = new BranchProtections(
				Map.of(),
				Map.of(),
				Set.of(),
				null
		);

		private boolean isEmpty() {
			return byBranch.isEmpty() && byPattern.isEmpty();
		}

		/** The same, with what GitHub said about more branches. */
		private BranchProtections with(GraphQlBranchRules rules) {
			Map<String, Set<String>> all = new LinkedHashMap<>();
			byPattern.forEach(
					(pattern, branches) -> all
							.put(pattern, new LinkedHashSet<>(branches))
			);
			rules.patterns()
					.forEach(
							(branch, pattern) -> all.computeIfAbsent(
									pattern,
									p -> new LinkedHashSet<>()
							).add(branch)
					);
			Set<String> allAbsent = new HashSet<>(absent);
			allAbsent.addAll(rules.absent());
			return new BranchProtections(byBranch, all, allAbsent, unavailable);
		}

	}

	/**
	 * The protections the GraphQL query answered.
	 * <p>
	 * A private repository has branch protection only on a paid plan, so there
	 * the owner's plan decides — read only when it can change the comparison:
	 * the config declares a protection, GitHub has one, or GitHub refused the
	 * section. On a Free plan one left over from a paid plan or a public past
	 * is dropped, because GitHub neither enforces it nor accepts a write to it.
	 */
	private BranchProtections branchProtections(
			Supplier<GraphQlRepositoryResponse> graph,
			RepositoryDetailsResponse details,
			RepoRef ref,
			Set<String> declaredBranches
	) {
		ActualRepository repository = ActualTypes.repository(details);
		if (repository.visibility() == RepositoryVisibility.PUBLIC) {
			return protections(
					graph.get(),
					declaredBranches,
					repository.defaultBranch()
			);
		}
		BranchProtections found = BranchProtections.NONE;
		GitHubApiException refused = null;
		try {
			found = protections(
					graph.get(),
					declaredBranches,
					repository.defaultBranch()
			);
		} catch (GitHubApiException e) {
			refused = e;
		}
		if (refused == null && found.isEmpty() && declaredBranches.isEmpty()) {
			return BranchProtections.NONE;
		}
		String unavailable = plans
				.unavailable(ref, repository.organizationOwned());
		if (unavailable == null && refused != null) {
			String message = refused.getMessage();
			if (message == null
					|| !FeatureUnavailableException.namesThePlan(message)) {
				throw refused;
			}
			unavailable = message;
		}
		return unavailable == null ? found
				: new BranchProtections(
						Map.of(),
						Map.of(),
						Set.of(),
						unavailable
				);
	}

	/**
	 * What GitHub says about each declared branch the query left open: a
	 * pattern rule matches more branches than it lists, and this one is on no
	 * list, or no rule is listed and there are more branches than the query
	 * could ask about. Without asking, the branch would look unprotected and be
	 * written to.
	 */
	private GraphQlBranchRules hiddenRules(
			GraphQlRepositoryResponse graph,
			Set<String> declaredBranches,
			String org,
			String name
	) {
		List<String> open = graph.patternMatchesCutOff()
				|| graph.branchesCutOff()
						? unlistedBranches(graph, declaredBranches)
						: List.of();
		return open.isEmpty() ? GraphQlBranchRules.NONE
				: client.graphqlBranchRules(org, name, open);
	}

	/**
	 * A config cannot declare a rule for a pattern, so an export has to leave
	 * the group unmanaged or its file would drift on every run.
	 */
	private BranchProtections notingPatternRules(
			BranchProtections read,
			Supplier<GraphQlBranchRules> hiddenRules
	) {
		// Joined only where the protections count: on a plan without any, a
		// refusal is no failure.
		BranchProtections found = read.unavailable() == null
				? read.with(hiddenRules.get())
				: read;
		if (!found.byPattern().isEmpty()) {
			failures.incomplete(
					Drifty.GroupName.BRANCH_PROTECTION,
					"the classic protection rules for " + String.join(
							", ",
							new TreeSet<>(found.byPattern().keySet())
					) + " are for a pattern, which a config cannot declare: GitHub's REST API addresses single branches only. Drop branch_protection from managed to have drifty manage the protections of single branches above; the rules for a pattern then drift on every run"
			);
		}
		return found;
	}

	/**
	 * GraphQL answers null for a status check any app may report, and its
	 * schema does not say that it means nothing else: it may be an app this
	 * token cannot see. Taken for any app, a fix or an export would open the
	 * check to every one. REST gives the bare id, so it is asked about each
	 * branch with such a check. It knows no branch that does not exist.
	 * <p>
	 * Waits for the query alone, so that no read is at a third level. On a plan
	 * without branch protection the answers go unread, refusals included.
	 */
	private Map<String, Supplier<Set<StatusCheck>>> openChecks(
			Fanout<Drifty.GroupName> fanout,
			GraphQlRepositoryResponse graph,
			RepoRef ref
	) {
		Map<String, Supplier<Set<StatusCheck>>> reads = new HashMap<>();
		graph.branchProtections().forEach((branch, protection) -> {
			boolean open = ActualTypes.branchProtection(protection)
					.requiredStatusChecks()
					.stream()
					.anyMatch(check -> check.appId() == null);
			if (open && !graph.absentBranches().contains(branch)) {
				reads.put(
						branch,
						fanout.start(
								() -> ActualTypes.branchProtection(
										client.getBranchProtection(ref, branch)
								).requiredStatusChecks()
						)
				);
			}
		});
		return reads;
	}

	private static BranchProtections namingApps(
			BranchProtections read,
			Supplier<Map<String, Supplier<Set<StatusCheck>>>> openChecks
	) {
		if (read.byBranch().isEmpty()) {
			return read;
		}
		Map<String, Supplier<Set<StatusCheck>>> named = openChecks.get();
		Map<String, ActualBranchProtection> byBranch = new LinkedHashMap<>(
				read.byBranch()
		);
		byBranch.replaceAll((branch, protection) -> {
			var checks = named.get(branch);
			return checks == null ? protection
					: protection.withRequiredStatusChecks(checks.get());
		});
		return new BranchProtections(
				byBranch,
				read.byPattern(),
				read.absent(),
				read.unavailable()
		);
	}

	private static BranchProtections protections(
			GraphQlRepositoryResponse graph,
			Set<String> declaredBranches,
			String defaultBranch
	) {
		Map<String, ActualBranchProtection> byBranch = new LinkedHashMap<>();
		graph.branchProtections()
				.forEach(
						(branch, protection) -> byBranch.put(
								branch,
								ActualTypes.branchProtection(protection)
										.withBeyondRest(
												beyondRest(
														graph,
														branch,
														defaultBranch
												)
										)
						)
				);
		Set<String> absent = new HashSet<>(graph.absentBranches());
		if (!graph.patternMatchesCutOff()) {
			unlistedBranches(graph, declaredBranches).stream()
					.filter(branch -> coveredByPattern(graph, branch))
					.forEach(absent::add);
		}
		return new BranchProtections(
				byBranch,
				graph.patternProtections(),
				absent,
				null
		);
	}

	/** A failed read costs the deletion, which could lose it, not the group. */
	private static ActualBranchProtection.BeyondRest beyondRest(
			GraphQlRepositoryResponse graph,
			String branch,
			String defaultBranch
	) {
		ActualBranchProtection.BeyondRest shown;
		try {
			shown = ActualTypes
					.beyondRest(graph.protectionsBeyondRest().get(branch));
		} catch (GitHubApiException e) {
			shown = ActualBranchProtection.BeyondRest
					.unread(String.valueOf(e.getMessage()));
		}
		if (!branch.equals(defaultBranch)) {
			return shown;
		}
		try {
			return shown.withMergeQueue(graph.classicMergeQueue(), null);
		} catch (GitHubApiException e) {
			return shown.withMergeQueue(false, String.valueOf(e.getMessage()));
		}
	}

	/**
	 * The declared branches no protection rule names. One that a pattern rule
	 * covers all the same does not exist, or the rule would name it, unless its
	 * list is cut off.
	 */
	private static List<String> unlistedBranches(
			GraphQlRepositoryResponse graph,
			Set<String> declaredBranches
	) {
		return declaredBranches.stream()
				.filter(branch -> !BranchPattern.isPattern(branch))
				.filter(
						branch -> !graph.branchProtections().containsKey(branch)
				)
				.filter(
						branch -> graph.patternProtections()
								.values()
								.stream()
								.noneMatch(matches -> matches.contains(branch))
				)
				.sorted()
				.toList();
	}

	private static boolean coveredByPattern(
			GraphQlRepositoryResponse graph,
			String branch
	) {
		return graph.patternProtections()
				.keySet()
				.stream()
				.anyMatch(pattern -> BranchPattern.matches(pattern, branch));
	}

	/**
	 * The rulesets the GraphQL query answered.
	 * <p>
	 * GraphQL names dismissal actors and required reviewers by node id, which
	 * no write accepts, so it is asked only whether a ruleset has either; one
	 * that does is read again over REST, which answers ids. So is one with more
	 * than a hundred rules or bypass actors, and one that {@code --fix} would
	 * write, because GraphQL leaves out rules without a word. That is one more
	 * request per such ruleset, all at the fan-out's second level.
	 * <p>
	 * The query asks for the repository's own, but an organization's can still
	 * arrive — {@code source_type} is what says so, and one the repository
	 * endpoint cannot delete is not the repository's to reconcile: reporting it
	 * as extra produces a fix that always fails.
	 */
	private List<ActualRuleset> rulesets(
			Fanout<Drifty.GroupName> fanout,
			GraphQlRepositoryResponse graph,
			String org,
			String name
	) {
		List<RulesetDetailsResponse> own = graph.rulesets()
				.stream()
				.filter(
						rs -> rs.sourceType() != RulesetSourceType.ORGANIZATION
								&& rs.sourceType() != RulesetSourceType.ENTERPRISE
				)
				.toList();
		Predicate<RulesetDetailsResponse> incomplete = rs -> namesActorsByNodeId(
				rs
		) || graph.cutOffRulesets().contains(rs.id());
		Set<Long> written = writtenRulesets.apply(
				ActualTypes.rulesets(
						own.stream().filter(incomplete.negate()).toList()
				)
		);
		List<Supplier<ActualRuleset>> reads = own.stream().map(rs -> {
			if (incomplete.test(rs)) {
				return fanout.start(
						() -> ActualTypes.ruleset(
								completedBy(
										rs,
										client.getRuleset(org, name, rs.id()),
										graph.cutOffBypassLists()
												.contains(rs.id())
								)
						)
				);
			}
			return written.contains(rs.id())
					? fanout.start(() -> confirmed(rs, org, name))
					: (Supplier<ActualRuleset>) () -> ActualTypes.ruleset(rs);
		}).toList();
		List<ActualRuleset> rulesets = reads.stream()
				.map(Supplier::get)
				.toList();

		ActualTypes.unreadParts(rulesets)
				.forEach(
						reason -> failures
								.incomplete(Drifty.GroupName.RULESETS, reason)
				);
		return rulesets;
	}

	/**
	 * A ruleset {@code --fix} would write, with what REST shows and GraphQL
	 * does not. GraphQL's bypass list counts as cut off, since it may lack
	 * somebody too. A failed read costs the write, not the group.
	 */
	private ActualRuleset confirmed(
			RulesetDetailsResponse graph,
			String org,
			String name
	) {
		try {
			return ActualTypes.ruleset(
					completedBy(
							graph,
							client.getRuleset(org, name, graph.id()),
							true
					)
			);
		} catch (GitHubApiException e) {
			return ActualTypes.unreadRuleset(
					graph,
					"GitHub's GraphQL API leaves out some rules, and reading the ruleset over REST failed: "
							+ e.getMessage()
			);
		}
	}

	/**
	 * What only GraphQL answered is kept. REST leaves the bypass list out for a
	 * token that cannot edit the ruleset even when it is empty; GraphQL says
	 * when it is. And REST's description lists fewer rules and kinds of bypass
	 * actor than GraphQL names, so either may be missing from its answer. A
	 * missing list of rules does not mean that there are none.
	 */
	private static RulesetDetailsResponse completedBy(
			RulesetDetailsResponse graph,
			RulesetDetailsResponse rest,
			boolean bypassCutOff
	) {
		if (rest.rules() == null) {
			throw new UnreadableAnswerException(
					"GitHub's REST answer lacks the rules of " + graph.name()
			);
		}
		return rest.with(
				bypassActorsOfBoth(graph, rest, bypassCutOff),
				rulesOfBoth(graph, rest)
		);
	}

	/**
	 * GraphQL's unknown actors join REST's list only where that is the shorter
	 * one: an equally long one names them itself, perhaps by another kind. A
	 * list GraphQL cut off has no length to compare, so its unknown actors
	 * always join, and it never stands in for one REST withholds.
	 */
	private static @Nullable List<RulesetDetailsResponse.BypassActor> bypassActorsOfBoth(
			RulesetDetailsResponse graph,
			RulesetDetailsResponse rest,
			boolean cutOff
	) {
		var fromGraph = graph.bypassActors();
		var fromRest = rest.bypassActors();
		if (fromRest == null) {
			return cutOff ? null : fromGraph;
		}
		if (fromGraph == null) {
			return fromRest;
		}
		var actors = new ArrayList<>(fromRest);
		if (cutOff || fromRest.size() < fromGraph.size()) {
			fromGraph.stream()
					.filter(actor -> !ActualTypes.knowsKindOf(actor))
					.filter(actor -> !fromRest.contains(actor))
					.forEach(actors::add);
		}
		return actors;
	}

	private static List<Rule> rulesOfBoth(
			RulesetDetailsResponse graph,
			RulesetDetailsResponse rest
	) {
		var rules = new ArrayList<Rule>(rest.rules());
		graph.rules()
				.stream()
				.filter(Rule.Unknown.class::isInstance)
				.filter(unknown -> !rules.contains(unknown))
				.forEach(rules::add);
		return rules;
	}

	private static boolean namesActorsByNodeId(RulesetDetailsResponse ruleset) {
		var rules = ruleset.rules();
		return rules != null && rules.stream()
				.anyMatch(RepositoryStateReader::namesActorsByNodeId);
	}

	private static boolean namesActorsByNodeId(Rule rule) {
		if (!(rule instanceof Rule.PullRequest pr)) {
			return false;
		}
		var parameters = pr.parameters();
		if (parameters == null) {
			return false;
		}
		var dismissal = parameters.dismissalRestriction();
		var reviewers = parameters.requiredReviewers();
		return dismissal != null && Boolean.TRUE.equals(dismissal.enabled())
				|| reviewers != null && !reviewers.isEmpty();
	}

	/**
	 * The security- and analysis-related repository flags GitHub serves from
	 * their own endpoints, all {@code null} for an archived repository since
	 * GitHub does not expose them there.
	 * <p>
	 * Automated security fixes are not among them: GitHub answers the same bit
	 * as {@code security_and_analysis.dependabot_security_updates} on the
	 * repository's own details, which is read for eight other security groups
	 * anyway, so asking {@code /automated-security-fixes} as well cost one
	 * request per repository for a value already in hand — except on an account
	 * that has the section omitted, where {@code fetchState} falls back to the
	 * endpoint. The endpoint's {@code paused} field is the only thing it
	 * carries that the details do not, and nothing compares it. Unlike the four
	 * flags above, it is read for an archived repository — {@code
	 * repoDetails} is read regardless, and its value is whatever GitHub
	 * reports.
	 */
	private record SecurityFlags(
			@Nullable Boolean vulnAlerts,
			@Nullable Boolean immutableReleases,
			@Nullable String immutableReleasesOffUnavailable,
			@Nullable Boolean privateVulnerabilityReporting,
			@Nullable Boolean codeScanningDefaultSetup,
			@Nullable ActualCodeScanningDefaultSetupOptions codeScanningDefaultSetupOptions,
			@Nullable String codeScanningUnavailable
	) {

		private static final SecurityFlags NONE = new SecurityFlags(
				null,
				null,
				null,
				null,
				null,
				null,
				null
		);

	}

	private List<ActualWebhook> webhooks(List<WebhookResponse> responses) {
		List<ActualWebhook> webhooks = responses.stream()
				.map(ActualTypes::webhook)
				.toList();
		String reason = ActualTypes.withoutEvents(webhooks);
		if (reason != null) {
			failures.incomplete(Drifty.GroupName.WEBHOOKS, reason);
		}
		return webhooks;
	}

}
