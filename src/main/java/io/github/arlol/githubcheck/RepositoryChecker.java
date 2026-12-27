package io.github.arlol.githubcheck;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import io.github.arlol.githubcheck.actual.ActualSecurityAndAnalysis;
import io.github.arlol.githubcheck.actual.UnavailableFeatures;
import io.github.arlol.githubcheck.client.DriftyFaultException;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.RepositorySummaryResponse;
import io.github.arlol.githubcheck.client.RepositoryVisibility;
import io.github.arlol.githubcheck.client.SecretStore;
import io.github.arlol.githubcheck.drift.ActionSecretsDriftGroup;
import io.github.arlol.githubcheck.drift.ActionVariablesDriftGroup;
import io.github.arlol.githubcheck.drift.ActionsAccessLevelDriftGroup;
import io.github.arlol.githubcheck.drift.ActionsCacheDriftGroup;
import io.github.arlol.githubcheck.drift.ActionsPermissionsDriftGroup;
import io.github.arlol.githubcheck.drift.ActionsPoliciesDriftGroup;
import io.github.arlol.githubcheck.drift.AdvancedSecurityDriftGroup;
import io.github.arlol.githubcheck.drift.AgentsVariablesDriftGroup;
import io.github.arlol.githubcheck.drift.AiScanDriftGroup;
import io.github.arlol.githubcheck.drift.ArchivedDriftGroup;
import io.github.arlol.githubcheck.drift.ArtifactAndLogRetentionDriftGroup;
import io.github.arlol.githubcheck.drift.AutolinksDriftGroup;
import io.github.arlol.githubcheck.drift.AutomatedSecurityFixesDriftGroup;
import io.github.arlol.githubcheck.drift.BranchProtectionDriftGroup;
import io.github.arlol.githubcheck.drift.CodeQualityDriftGroup;
import io.github.arlol.githubcheck.drift.CodeScanningDefaultSetupDriftGroup;
import io.github.arlol.githubcheck.drift.CodeSecurityDriftGroup;
import io.github.arlol.githubcheck.drift.CollaboratorsDriftGroup;
import io.github.arlol.githubcheck.drift.ConfiguredSwitchDriftGroup;
import io.github.arlol.githubcheck.drift.CopilotCodeReviewDriftGroup;
import io.github.arlol.githubcheck.drift.CustomPropertiesDriftGroup;
import io.github.arlol.githubcheck.drift.DeclaredSettings;
import io.github.arlol.githubcheck.drift.DependabotRunnerDriftGroup;
import io.github.arlol.githubcheck.drift.DeployKeysDriftGroup;
import io.github.arlol.githubcheck.drift.DriftFix;
import io.github.arlol.githubcheck.drift.DriftGroup;
import io.github.arlol.githubcheck.drift.DriftReport;
import io.github.arlol.githubcheck.drift.EnvironmentConfigDriftGroup;
import io.github.arlol.githubcheck.drift.EnvironmentSecretsDriftGroup;
import io.github.arlol.githubcheck.drift.EnvironmentVariablesDriftGroup;
import io.github.arlol.githubcheck.drift.ForkPullRequestApprovalDriftGroup;
import io.github.arlol.githubcheck.drift.ImmutableReleasesDriftGroup;
import io.github.arlol.githubcheck.drift.IssueCreationPolicyDriftGroup;
import io.github.arlol.githubcheck.drift.LabelsDriftGroup;
import io.github.arlol.githubcheck.drift.ManagedGroups;
import io.github.arlol.githubcheck.drift.OidcSubjectClaimDriftGroup;
import io.github.arlol.githubcheck.drift.OrganizationPolicies;
import io.github.arlol.githubcheck.drift.PagesDriftGroup;
import io.github.arlol.githubcheck.drift.PrivateForkPullRequestWorkflowsDriftGroup;
import io.github.arlol.githubcheck.drift.PrivateVulnerabilityReportingDriftGroup;
import io.github.arlol.githubcheck.drift.PullRequestLimitDriftGroup;
import io.github.arlol.githubcheck.drift.RepoSettingsDriftGroup;
import io.github.arlol.githubcheck.drift.RulesetDriftGroup;
import io.github.arlol.githubcheck.drift.SecretScanningAiDetectionDriftGroup;
import io.github.arlol.githubcheck.drift.SecretScanningDelegatedAlertDismissalDriftGroup;
import io.github.arlol.githubcheck.drift.SecretScanningDelegatedBypassDriftGroup;
import io.github.arlol.githubcheck.drift.SecretScanningDriftGroup;
import io.github.arlol.githubcheck.drift.SecretScanningNonProviderPatternsDriftGroup;
import io.github.arlol.githubcheck.drift.SecretScanningPushProtectionDriftGroup;
import io.github.arlol.githubcheck.drift.SecretScanningValidityChecksDriftGroup;
import io.github.arlol.githubcheck.drift.SecretValues;
import io.github.arlol.githubcheck.drift.SponsorshipsDriftGroup;
import io.github.arlol.githubcheck.drift.StoredSecretsDriftGroup;
import io.github.arlol.githubcheck.drift.TopicsDriftGroup;
import io.github.arlol.githubcheck.drift.UnavailableDriftGroup;
import io.github.arlol.githubcheck.drift.VulnerabilityAlertsDriftGroup;
import io.github.arlol.githubcheck.drift.WebhooksDriftGroup;
import io.github.arlol.githubcheck.drift.WorkflowPermissionsDriftGroup;
import io.github.arlol.githubcheck.drift.WorkflowStateDriftGroup;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;

/**
 * Checks the repositories of one owner: compares each one's actual state
 * against {@code drifty.pkl} and — in fix mode — writes the drift away. Reading
 * that state is {@link RepositoryStateReader}'s job.
 */
public class RepositoryChecker {

	private final GitHubClient client;
	private final AccountPlans plans;
	private final boolean fix;
	private final SecretValues githubSecrets;
	private final DriftyState state;

	RepositoryChecker(GitHubClient client, boolean fix) {
		this(client, fix, Map.of());
	}

	RepositoryChecker(
			GitHubClient client,
			boolean fix,
			Map<String, String> githubSecrets
	) {
		this(
				client,
				fix,
				new SecretValues(githubSecrets, Set.of()),
				new DriftyState()
		);
	}

	RepositoryChecker(
			GitHubClient client,
			boolean fix,
			SecretValues githubSecrets,
			DriftyState state
	) {
		this.client = client;
		this.plans = new AccountPlans(client);
		this.fix = fix;
		this.githubSecrets = githubSecrets;
		this.state = state;
	}

	/**
	 * Checks one account's repositories: everything GitHub lists under
	 * {@code owner}, compared against what the config nests under that account.
	 * <p>
	 * The owner arrives as a parameter because it is the key of the config
	 * block a repository sits in, not a field on the repository. Listing the
	 * repositories is the caller's job too — an organization and a personal
	 * account are listed through different endpoints.
	 */
	public List<CheckResult.Entry> check(
			String owner,
			List<RepositorySummaryResponse> summaries,
			List<Drifty.Repository> desired
	) throws InterruptedException, ExecutionException {
		return check(
				owner,
				() -> summaries,
				desired,
				null,
				OrganizationLimits.NONE
		);
	}

	/**
	 * The repositories of an organization the config declares.
	 *
	 * @param limits what the organization decides for all of them
	 */
	public List<CheckResult.Entry> check(
			String owner,
			List<RepositorySummaryResponse> summaries,
			Drifty.Organization organization,
			OrganizationLimits limits
	) throws InterruptedException, ExecutionException {
		return check(
				owner,
				() -> summaries,
				organization.repositories,
				new OrganizationPolicies(
						organization,
						OrganizationChecker.repositoryIds(summaries),
						client,
						owner
				),
				limits
		);
	}

	public List<CheckResult.Entry> check(
			String owner,
			Supplier<List<RepositorySummaryResponse>> listing,
			List<Drifty.Repository> desired
	) throws InterruptedException, ExecutionException {
		return check(owner, listing, desired, null, OrganizationLimits.NONE);
	}

	private List<CheckResult.Entry> check(
			String owner,
			Supplier<List<RepositorySummaryResponse>> listing,
			List<Drifty.Repository> desired,
			@Nullable OrganizationPolicies organization,
			OrganizationLimits limits
	) throws InterruptedException, ExecutionException {
		Map<String, Drifty.Repository> desiredByName = desired.stream()
				.collect(
						Collectors.toMap(
								r -> r.name,
								r -> r,
								(a, _) -> a,
								LinkedHashMap::new
						)
				);

		List<CheckResult.Entry> results = new ArrayList<>();
		try (ExecutorService executor = Executors
				.newVirtualThreadPerTaskExecutor()) {
			// Everything the config declares and wants active starts now. The
			// listing used to be what said which repositories to check, and
			// waiting for it was 596ms of a traced 3.09s fetch with fewer than
			// ten requests in flight. Nothing a repository is read for needs
			// another repository, or the listing.
			Map<String, Future<CheckResult.Entry>> started = new LinkedHashMap<>();
			desiredByName.forEach((name, repo) -> {
				if (!repo.archived) {
					started.put(
							name,
							executor.submit(
									() -> checkOne(
											new RepoRef(owner, name),
											repo,
											organization,
											limits
									)
							)
					);
				}
			});

			// What only the listing can answer: what GitHub has that the
			// config does not declare, what it declares that GitHub does not
			// have, and whether a repository the config wants archived is.
			List<RepositorySummaryResponse> summaries = listing.get();
			Set<String> listed = Names.set(
					summaries.stream()
							.map(RepositorySummaryResponse::name)
							.toList()
			);
			Map<String, Drifty.Repository> declared = Names.map(desiredByName);

			for (RepositorySummaryResponse summary : summaries) {
				Drifty.Repository repo = declared.get(summary.name());
				if (repo == null) {
					results.add(CheckResult.Entry.unknown(summary.name()));
				} else if (repo.archived) {
					results.add(
							archivedEntry(
									new RepoRef(owner, summary.name()),
									repo,
									summary.archived()
							)
					);
				}
			}

			for (var entry : desiredByName.entrySet()) {
				String name = entry.getKey();
				if (!listed.contains(name)) {
					// Declared but not there. A repository already started
					// spends its requests on 404s before this is known; that
					// is the abnormal case, and the listing is still what
					// decides.
					results.add(CheckResult.Entry.missing(name));
				} else if (!entry.getValue().archived) {
					// started holds exactly the declared repositories this
					// loop has just tested are not archived, so the lookup
					// cannot miss; say so rather than leave a bare get().
					results.add(
							Objects.requireNonNull(started.get(name)).get()
					);
				}
			}
		}

		return List.copyOf(results);
	}

	/**
	 * One repository the config declares and wants active, read and compared.
	 */
	private CheckResult.Entry checkOne(
			RepoRef ref,
			Drifty.Repository desired,
			@Nullable OrganizationPolicies organization,
			OrganizationLimits limits
	) {
		ManagedGroups<Drifty.GroupName> managed = ManagedGroups
				.of(desired.managed);
		// One per repository, which its failures belong to.
		var failures = FetchFailures.checking();
		return entry(ref.name(), managed, failures, () -> {
			RepositoryState state = new RepositoryStateReader(
					client,
					failures,
					plans
			).fetchState(
					ref,
					managed,
					false,
					desired.branchProtections.keySet(),
					!desired.disabledWorkflows.isEmpty(),
					OptInReads.declaredBy(desired)
			);
			return createDriftGroups(
					state,
					desired,
					organization,
					limits,
					failures
			);
		});
	}

	/**
	 * A repository the config wants archived, compared on {@code archived}
	 * alone. The account listing carries that boolean, so there is nothing left
	 * to ask GitHub for — 51 archived repositories of one 101-repository
	 * account spent a request each on it.
	 */
	private CheckResult.Entry archivedEntry(
			RepoRef ref,
			Drifty.Repository desired,
			boolean archived
	) {
		ManagedGroups<Drifty.GroupName> managed = ManagedGroups
				.of(desired.managed);
		return entry(
				ref.name(),
				managed,
				FetchFailures.STRICT,
				() -> archivedOnlyGroups(ref, archived, managed)
		);
	}

	/**
	 * What the groups a repository produced make of it, in check mode or in fix
	 * mode.
	 * <p>
	 * The unmanaged list comes from the config's own block, not from whatever
	 * was read: what a repository declares unmanaged is what the report names,
	 * and reading less is not a declaration.
	 *
	 * @param failures of the reads behind {@code groups}
	 */
	private CheckResult.Entry entry(
			String name,
			ManagedGroups<Drifty.GroupName> managed,
			FetchFailures failures,
			Groups groups
	) {
		try {
			var built = groups.get();
			return DriftReport
					.entry(name, managed, built, failures.byGroup(), fix);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return CheckResult.Entry.error(name, e.getMessage());
		} catch (IOException e) {
			return CheckResult.Entry.error(name, e.getMessage());
		} catch (GitHubApiException e) {
			// GitHubClient turns every failed request into this, and it is a
			// RuntimeException: without this arm it escapes the virtual thread
			// this runs on, resurfaces at Future.get() wrapped in an
			// ExecutionException and ends the whole run, so one repository's
			// 403 costs the report for every repository after it.
			// OrganizationChecker.checkOne has the same arm.
			return CheckResult.Entry.error(name, e.getMessage());
		} catch (RuntimeException e) {
			return CheckResult.Entry
					.error(name, DriftyFaultException.message(e));
		}
	}

	/** One repository's drift groups, which reading them can fail. */
	private interface Groups {

		List<DriftGroup<Drifty.GroupName>> get()
				throws IOException, InterruptedException;

	}

	// ─── Drift groups
	// ──────────────────────────────────────────────────────────────

	/**
	 * This repository's drifted groups — see {@link DriftReport#groupDrifts}.
	 */
	Map<DriftGroup<Drifty.GroupName>, List<DriftFix>> computeGroupDrifts(
			RepositoryState actual,
			Drifty.Repository desired
	) {
		return DriftReport.groupDrifts(createDriftGroups(actual, desired));
	}

	/**
	 * The only group a repository the config wants archived is compared on.
	 * <p>
	 * Takes {@code actualArchived} rather than a {@link RepositoryState}
	 * because that boolean is the whole of what the comparison needs, and
	 * {@code checkOne} has it off the account listing without sending anything.
	 * {@code createDriftGroups} reaches the same groups from a state it was
	 * handed, which is the shape the export needs — it renders an archived
	 * repository's settings and so reads them.
	 */
	private List<DriftGroup<Drifty.GroupName>> archivedOnlyGroups(
			RepoRef ref,
			boolean actualArchived,
			ManagedGroups<Drifty.GroupName> managed
	) {
		return onlyManaged(
				List.of(
						new ArchivedDriftGroup(
								true,
								actualArchived,
								client,
								ref
						)
				),
				managed
		);
	}

	List<DriftGroup<Drifty.GroupName>> createDriftGroups(
			RepositoryState actual,
			Drifty.Repository desired
	) {
		return createDriftGroups(
				actual,
				desired,
				null,
				OrganizationLimits.NONE,
				FetchFailures.STRICT
		);
	}

	/**
	 * @param failures of the reads behind {@code actual}, which says nothing
	 *                 about their groups
	 */
	private List<DriftGroup<Drifty.GroupName>> createDriftGroups(
			RepositoryState actual,
			Drifty.Repository desired,
			@Nullable OrganizationPolicies organization,
			OrganizationLimits limits,
			FetchFailures failures
	) {
		Map<String, String> refused = failures.refused();
		var unread = new HashSet<>(failures.byGroup().keySet());
		unread.addAll(refused.keySet());
		var ref = actual.ref();
		ActualSecurityAndAnalysis security = actual.securityAndAnalysis();
		UnavailableFeatures unavailable = actual.unavailable();
		ManagedGroups<Drifty.GroupName> managed = ManagedGroups
				.of(desired.managed);

		if (desired.archived) {
			// When archiving (or already archived): only check archived state,
			// skip all other groups since settings don't matter for archived
			// repos.
			return archivedOnlyGroups(
					ref,
					actual.repository().archived(),
					managed
			);
		}

		var groups = new ArrayList<DriftGroup<Drifty.GroupName>>();

		var actionsPolicies = new ActionsPoliciesDriftGroup(
				managed.manages(Drifty.GroupName.ACTIONS_POLICIES)
						? desired.actionsPolicies
						: null,
				actual.actionsPolicies(),
				actual.repository().visibility() == RepositoryVisibility.PUBLIC,
				desired.allowUnguardedPullRequestTarget,
				organization,
				client,
				ref
		);

		// When actual.archived=false this detects nothing and
		// computeGroupDrifts skips it. When it does drift, applyFixes runs it
		// before the rest — see DriftGroup.runsBeforeOtherFixes(); its
		// position in this list is not what guarantees that.
		groups.add(
				new ArchivedDriftGroup(
						false,
						actual.repository().archived(),
						actionsPolicies::objectionToUnarchiving,
						client,
						ref
				)
		);

		groups.add(
				new RepoSettingsDriftGroup(
						desired,
						actual.repository(),
						unavailable.paidSettings(),
						limits.signoffRequired(),
						client,
						ref
				)
		);
		groups.add(
				new TopicsDriftGroup(
						desired.topics,
						actual.repository().topics(),
						client,
						ref
				)
		);
		groups.add(
				new WorkflowPermissionsDriftGroup(
						desired.defaultWorkflowPermissions,
						desired.canApprovePullRequestReviews,
						actual.workflowPermissions(),
						client,
						ref
				)
		);
		groups.add(
				new ActionsPermissionsDriftGroup(
						desired.actionsPermissions,
						actual.actionsPermissions(),
						client,
						ref
				)
		);
		groups.add(
				new ForkPullRequestApprovalDriftGroup(
						desired.forkPullRequestApproval,
						actual.forkPullRequestApproval(),
						unavailable.forkPullRequestApproval(),
						client,
						ref
				)
		);
		groups.add(
				new ArtifactAndLogRetentionDriftGroup(
						desired.artifactAndLogRetentionDays,
						actual.artifactAndLogRetention(),
						client,
						ref
				)
		);
		groups.add(
				new ActionsAccessLevelDriftGroup(
						desired.actionsAccessLevel,
						actual.actionsAccessLevel(),
						actual.repository().organizationOwned(),
						unavailable.privateActions(),
						client,
						ref
				)
		);
		groups.add(
				new PrivateForkPullRequestWorkflowsDriftGroup(
						desired.privateForkPullRequestWorkflows,
						actual.privateForkPullRequestWorkflows(),
						unavailable.privateActions(),
						client,
						ref
				)
		);
		groups.add(actionsPolicies);
		groups.add(
				new OidcSubjectClaimDriftGroup(
						desired.oidcSubjectClaim,
						actual.oidcSubjectClaim(),
						client,
						ref
				)
		);
		groups.add(
				new ActionsCacheDriftGroup(
						desired.actionsCache,
						actual.actionsCache(),
						client,
						ref
				)
		);
		groups.add(
				new PullRequestLimitDriftGroup(
						desired.pullRequestLimit,
						actual.pullRequestLimit(),
						unavailable.pullRequestLimit(),
						client,
						ref
				)
		);
		groups.add(
				new IssueCreationPolicyDriftGroup(
						desired.issueCreationPolicy,
						actual.issueCreationPolicy(),
						client,
						ref
				)
		);
		groups.add(
				new SponsorshipsDriftGroup(
						desired.hasSponsorships,
						actual.sponsorships(),
						client,
						ref
				)
		);
		// These two after the policy, which may first have to turn Actions on.
		groups.add(
				new DependabotRunnerDriftGroup(
						desired.dependabotRunner,
						actual.dependabotRunner(),
						unavailable.privateActions(),
						client,
						ref
				)
		);
		groups.add(
				new WorkflowStateDriftGroup(
						desired.disabledWorkflows,
						actual.workflows(),
						client,
						ref
				)
		);
		groups.add(
				new PagesDriftGroup(desired.pages, actual.pages(), client, ref)
		);

		// Environment config
		groups.add(
				new EnvironmentConfigDriftGroup(
						desired.environments,
						actual.environments(),
						desired.pages != null || actual.pages().isPresent()
								|| unread.contains(
										Drifty.GroupName.PAGES.toString()
								),
						client,
						ref
				)
		);

		// Secrets
		groups.add(
				new ActionSecretsDriftGroup(
						desired.actionsSecrets,
						actual.actionSecrets(),
						githubSecrets,
						state,
						client,
						ref
				)
		);
		groups.add(
				new StoredSecretsDriftGroup(
						SecretStore.DEPENDABOT,
						desired.dependabotSecrets,
						actual.dependabotSecrets(),
						githubSecrets,
						state,
						client,
						ref
				)
		);
		groups.add(
				new StoredSecretsDriftGroup(
						SecretStore.CODESPACES,
						desired.codespacesSecrets,
						actual.codespacesSecrets(),
						githubSecrets,
						state,
						client,
						ref
				)
		);
		groups.add(
				new StoredSecretsDriftGroup(
						SecretStore.AGENTS,
						desired.agentsSecrets,
						actual.agentsSecrets(),
						githubSecrets,
						state,
						client,
						ref
				)
		);
		groups.add(
				new EnvironmentSecretsDriftGroup(
						desired.environments,
						actual.environmentSecrets(),
						githubSecrets,
						state,
						client,
						ref
				)
		);

		// Variables
		groups.add(
				new ActionVariablesDriftGroup(
						desired.actionsVariables,
						actual.actionVariables(),
						client,
						ref
				)
		);
		groups.add(
				new AgentsVariablesDriftGroup(
						desired.agentsVariables,
						actual.agentsVariables(),
						client,
						ref
				)
		);
		groups.add(
				new EnvironmentVariablesDriftGroup(
						desired.environments,
						actual.environmentVariables(),
						client,
						ref
				)
		);

		groups.add(
				new AutolinksDriftGroup(
						desired.autolinks,
						actual.autolinks(),
						client,
						ref
				)
		);

		groups.add(
				new LabelsDriftGroup(
						desired.labels,
						actual.labels(),
						client,
						ref
				)
		);

		groups.add(
				new DeployKeysDriftGroup(
						desired.deployKeys,
						actual.deployKeys(),
						client,
						ref
				)
		);

		groups.add(
				new CopilotCodeReviewDriftGroup(
						desired.copilotCodeReview,
						actual.copilotCodeReview(),
						client,
						ref
				)
		);

		groups.add(
				new CodeQualityDriftGroup(
						desired.codeQuality,
						actual.codeQuality(),
						client,
						ref
				)
		);

		groups.add(
				new AiScanDriftGroup(
						desired.aiScan,
						actual.aiScan(),
						limits.aiScan(),
						client,
						ref
				)
		);

		// Webhooks
		groups.add(
				new WebhooksDriftGroup(
						desired.webhooks,
						actual.webhooks(),
						githubSecrets,
						state,
						client,
						ref
				)
		);

		// Custom properties
		groups.add(
				new CustomPropertiesDriftGroup(
						desired.customProperties,
						desired.customMultiSelectProperties,
						actual.customPropertyValues(),
						actual.repository().organizationOwned(),
						client,
						ref
				)
		);

		// Collaborators
		groups.add(
				new CollaboratorsDriftGroup(
						desired.collaborators,
						desired.teamPermissions,
						desired.collaboratorCustomRoles,
						desired.teamCustomRoles,
						actual.collaborators(),
						actual.repository().organizationOwned(),
						client,
						ref
				)
		);

		// Security micro-groups
		boolean secretScanning = !Boolean.FALSE.equals(desired.secretScanning);
		boolean pushProtection = !Boolean.FALSE
				.equals(desired.secretScanningPushProtection);
		groups.add(
				new VulnerabilityAlertsDriftGroup(
						desired.vulnerabilityAlerts,
						actual.vulnerabilityAlerts(),
						client,
						ref
				)
		);
		groups.add(
				new AutomatedSecurityFixesDriftGroup(
						desired.automatedSecurityFixes,
						actual.automatedSecurityFixes(),
						desired.vulnerabilityAlerts,
						client,
						ref
				)
		);
		groups.add(
				new ImmutableReleasesDriftGroup(
						desired.immutableReleases,
						actual.immutableReleases(),
						unavailable.immutableReleasesOff(),
						client,
						ref
				)
		);
		groups.add(
				unlessUnavailable(
						unavailable.securityAndAnalysis(),
						secretScanning,
						new SecretScanningDriftGroup(
								secretScanning,
								security.secretScanning(),
								client,
								ref
						)
				)
		);
		groups.add(
				unlessUnavailable(
						unavailable.securityAndAnalysis(),
						pushProtection,
						new SecretScanningPushProtectionDriftGroup(
								pushProtection,
								security.secretScanningPushProtection(),
								client,
								ref
						)
				)
		);
		groups.add(
				new PrivateVulnerabilityReportingDriftGroup(
						desired.privateVulnerabilityReporting,
						actual.privateVulnerabilityReporting(),
						client,
						ref
				)
		);
		groups.add(
				unlessUnavailable(
						unavailable.codeScanning(),
						desired.codeScanningDefaultSetup,
						new CodeScanningDefaultSetupDriftGroup(
								desired.codeScanningDefaultSetup,
								desired.codeScanningDefaultSetupOptions,
								actual.codeScanningDefaultSetup(),
								actual.codeScanningDefaultSetupOptions(),
								client,
								ref
						)
				)
		);
		groups.add(
				unlessUnavailable(
						unavailable.securityAndAnalysis(),
						desired.secretScanningNonProviderPatterns,
						new SecretScanningNonProviderPatternsDriftGroup(
								desired.secretScanningNonProviderPatterns,
								security.secretScanningNonProviderPatterns(),
								client,
								ref
						)
				)
		);
		groups.add(
				unlessUnavailable(
						unavailable.securityAndAnalysis(),
						desired.secretScanningValidityChecks,
						new SecretScanningValidityChecksDriftGroup(
								desired.secretScanningValidityChecks,
								security.secretScanningValidityChecks(),
								client,
								ref
						)
				)
		);
		groups.add(
				unlessUnavailable(
						unavailable.securityAndAnalysis(),
						desired.advancedSecurity,
						new AdvancedSecurityDriftGroup(
								desired.advancedSecurity,
								desired.codeSecurity,
								actual.repository()
										.visibility() == RepositoryVisibility.PUBLIC,
								security.advancedSecurity(),
								client,
								ref
						)
				)
		);
		groups.add(
				unlessUnavailable(
						unavailable.securityAndAnalysis(),
						desired.codeSecurity,
						new CodeSecurityDriftGroup(
								desired.codeSecurity,
								desired.advancedSecurity == null
										? security.advancedSecurity()
										: desired.advancedSecurity,
								actual.repository()
										.visibility() == RepositoryVisibility.PUBLIC,
								security,
								client,
								ref
						)
				)
		);
		groups.add(
				unlessUnavailable(
						unavailable.securityAndAnalysis(),
						desired.secretScanningAiDetection,
						new SecretScanningAiDetectionDriftGroup(
								desired.secretScanningAiDetection,
								security.secretScanningAiDetection(),
								client,
								ref
						)
				)
		);
		groups.add(
				unlessUnavailable(
						unavailable.securityAndAnalysis(),
						desired.secretScanningDelegatedAlertDismissal,
						new SecretScanningDelegatedAlertDismissalDriftGroup(
								desired.secretScanningDelegatedAlertDismissal,
								security.secretScanningDelegatedAlertDismissal(),
								client,
								ref
						)
				)
		);
		groups.add(
				unlessUnavailable(
						unavailable.securityAndAnalysis(),
						desired.secretScanningDelegatedBypass,
						new SecretScanningDelegatedBypassDriftGroup(
								desired.secretScanningDelegatedBypass,
								desired.secretScanningDelegatedBypassReviewers,
								security.secretScanningDelegatedBypass(),
								security.bypassReviewers(),
								client,
								ref
						)
				)
		);

		// Branch protection
		String noProtection = unavailable.branchProtection();
		groups.add(
				noProtection == null
						? new BranchProtectionDriftGroup(
								desired.branchProtections,
								actual.branchProtections(),
								actual.patternProtections(),
								actual.absentBranches(),
								client,
								ref
						)
						: new UnavailableDriftGroup<>(
								Drifty.GroupName.BRANCH_PROTECTION,
								desired.branchProtections.keySet(),
								noProtection
						)
		);

		// Rulesets
		String noRulesets = unavailable.rulesets();
		groups.add(
				noRulesets == null
						? new RulesetDriftGroup(
								desired.rulesets,
								actual.rulesets(),
								client,
								ref
						)
						: new UnavailableDriftGroup(
								Drifty.GroupName.RULESETS,
								desired.rulesets.keySet(),
								noRulesets
						)
		);

		groups.replaceAll(
				group -> ConfiguredSwitchDriftGroup.unlessConfigured(
						limits.configurations().get(actual.name()),
						desired,
						actual,
						unread,
						fix,
						group
				)
		);
		groups.replaceAll(group -> {
			String reason = refused.get(group.name().toString());
			return reason == null ? group
					: new UnavailableDriftGroup<>(
							group.name(),
							DeclaredSettings.of(group.name(), desired),
							reason
					);
		});
		return onlyManaged(groups, managed);
	}

	/**
	 * {@code group}, or — when GitHub does not offer this repository its
	 * feature — a group that reports a config wanting it on with the reason and
	 * never writes. See {@link UnavailableDriftGroup}.
	 */
	private static DriftGroup<Drifty.GroupName> unlessUnavailable(
			@Nullable String reason,
			@Nullable Boolean desired,
			DriftGroup<Drifty.GroupName> group
	) {
		if (reason == null) {
			return group;
		}
		return new UnavailableDriftGroup<>(
				group.name(),
				Boolean.TRUE.equals(desired),
				reason
		);
	}

	/**
	 * Drops the groups this repository does not manage.
	 * <p>
	 * One filter over the finished list, rather than a check at each of the two
	 * dozen {@code groups.add} calls: a group added later is filtered without
	 * its author having to know this feature exists.
	 */
	private static List<DriftGroup<Drifty.GroupName>> onlyManaged(
			List<DriftGroup<Drifty.GroupName>> groups,
			ManagedGroups<Drifty.GroupName> managed
	) {
		return groups.stream().filter(g -> managed.manages(g.name())).toList();
	}

}
