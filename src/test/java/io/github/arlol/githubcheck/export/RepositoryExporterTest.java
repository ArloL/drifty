package io.github.arlol.githubcheck.export;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.github.arlol.githubcheck.FetchFailures;
import io.github.arlol.githubcheck.RepositoryState;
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
import io.github.arlol.githubcheck.actual.ActualPages;
import io.github.arlol.githubcheck.actual.ActualPrivateForkPullRequestWorkflows;
import io.github.arlol.githubcheck.actual.ActualPullRequestLimit;
import io.github.arlol.githubcheck.actual.ActualRepository;
import io.github.arlol.githubcheck.actual.ActualRepositoryActionsPermissions;
import io.github.arlol.githubcheck.actual.ActualSelectedActions;
import io.github.arlol.githubcheck.actual.ActualOrgActionsPermissions;
import io.github.arlol.githubcheck.actual.ActualRuleset;
import io.github.arlol.githubcheck.actual.ActualSecret;
import io.github.arlol.githubcheck.actual.ActualSecurityAndAnalysis;
import io.github.arlol.githubcheck.actual.ActualSecurityAndAnalysis.BypassReviewer;
import io.github.arlol.githubcheck.actual.ActualSponsorships;
import io.github.arlol.githubcheck.actual.ActualVariable;
import io.github.arlol.githubcheck.actual.ActualWebhook;
import io.github.arlol.githubcheck.actual.ActualWorkflow;
import io.github.arlol.githubcheck.actual.ActualWorkflowPermissions;
import io.github.arlol.githubcheck.actual.RepositoryCondition;
import io.github.arlol.githubcheck.actual.SshPublicKey;
import io.github.arlol.githubcheck.actual.UnavailableFeatures;
import io.github.arlol.githubcheck.actual.StatusCheck;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.ActionsAccessLevel;
import io.github.arlol.githubcheck.client.ActionsEnabledRepositories;
import io.github.arlol.githubcheck.client.AllowedActions;
import io.github.arlol.githubcheck.client.ForkPullRequestApproval;
import io.github.arlol.githubcheck.client.MergeCommitMessage;
import io.github.arlol.githubcheck.client.MergeCommitTitle;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.RepositoryVisibility;
import io.github.arlol.githubcheck.client.SquashMergeCommitMessage;
import io.github.arlol.githubcheck.client.SquashMergeCommitTitle;
import io.github.arlol.githubcheck.client.WorkflowPermissions.DefaultWorkflowPermissions;
import io.github.arlol.githubcheck.client.WorkflowState;
import io.github.arlol.githubcheck.pkl.Drifty;

class RepositoryExporterTest {

	private static final SchemaDefaults DEFAULTS = SchemaDefaults
			.of(Path.of("config/drifty.pkl").toAbsolutePath().toString());

	/**
	 * GitHub's defaults for a freshly created, organization-owned repository.
	 */
	private static ActualRepository defaultRepository() {
		return defaultRepository(RepositoryVisibility.PUBLIC);
	}

	private static ActualRepository defaultRepository(
			RepositoryVisibility visibility
	) {
		return new ActualRepository(
				false,
				true,
				"",
				"",
				visibility,
				"main",
				List.of(),
				true,
				true,
				true,
				false,
				true,
				"all",
				false,
				true,
				false,
				true,
				true,
				true,
				false,
				false,
				false,
				SquashMergeCommitTitle.COMMIT_OR_PR_TITLE,
				SquashMergeCommitMessage.COMMIT_MESSAGES,
				MergeCommitTitle.MERGE_MESSAGE,
				MergeCommitMessage.PR_TITLE
		);
	}

	private static ActualSecurityAndAnalysis defaultSecurityAndAnalysis() {
		return new ActualSecurityAndAnalysis(
				true,
				true,
				false,
				false,
				false,
				null,
				false,
				false,
				false,
				List.of()
		);
	}

	private static ActualWorkflowPermissions defaultWorkflowPermissions() {
		return new ActualWorkflowPermissions(
				DefaultWorkflowPermissions.READ,
				false
		);
	}

	/** The default repository, under a personal account. */
	private static ActualRepository personalRepository() {
		ActualRepository base = defaultRepository();
		return new ActualRepository(
				base.archived(),
				false,
				base.description(),
				base.homepage(),
				base.visibility(),
				base.defaultBranch(),
				base.topics(),
				base.hasIssues(),
				base.hasProjects(),
				base.hasWiki(),
				base.hasDiscussions(),
				base.hasPullRequests(),
				base.pullRequestCreationPolicy(),
				base.isTemplate(),
				false,
				base.webCommitSignoffRequired(),
				base.allowMergeCommit(),
				base.allowSquashMerge(),
				base.allowRebaseMerge(),
				base.allowAutoMerge(),
				base.allowUpdateBranch(),
				base.deleteBranchOnMerge(),
				base.squashMergeCommitTitle(),
				base.squashMergeCommitMessage(),
				base.mergeCommitTitle(),
				base.mergeCommitMessage()
		);
	}

	private static RepositoryState state(
			ActualRepository repository,
			ActualSecurityAndAnalysis securityAndAnalysis,
			boolean vulnerabilityAlerts,
			boolean automatedSecurityFixes,
			boolean immutableReleases,
			boolean privateVulnerabilityReporting,
			boolean codeScanningDefaultSetup,
			ActualWorkflowPermissions workflowPermissions
	) {
		return new RepositoryState(
				new RepoRef("acme", "api"),
				repository,
				securityAndAnalysis,
				vulnerabilityAlerts,
				automatedSecurityFixes,
				immutableReleases,
				privateVulnerabilityReporting,
				codeScanningDefaultSetup,
				Map.of(),
				List.of(),
				List.of(),
				Map.of(),
				Map.of(),
				workflowPermissions,
				Optional.empty(),
				List.of(),
				Map.of(),
				List.of(),
				List.of(),
				null,
				List.of(),
				List.of(),
				UnavailableFeatures.NONE,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				Map.of(),
				Set.of(),
				null,
				null,
				null
		);
	}

	/**
	 * A branch protection, webhook or similar collection is empty by schema
	 * default, so every field here starts empty and a test sets only the one
	 * collection it exercises — the positional {@link RepositoryState}
	 * constructor otherwise forces every case to restate all eleven.
	 */
	private static final class CollectionsBuilder {

		private Map<String, ActualBranchProtection> branchProtections = Map
				.of();
		private Set<String> absentBranches = Set.of();
		private List<ActualRuleset> rulesets = List.of();
		private List<ActualSecret> actionSecrets = List.of();
		private Map<String, ActualEnvironment> environments = Map.of();
		private Map<String, List<ActualSecret>> environmentSecrets = Map.of();
		private Optional<ActualPages> pages = Optional.empty();
		private List<ActualVariable> actionVariables = List.of();
		private Map<String, List<ActualVariable>> environmentVariables = Map
				.of();
		private List<ActualWebhook> webhooks = List.of();
		private List<ActualCustomPropertyValue> customPropertyValues = List
				.of();
		private ActualRepository repository = defaultRepository();
		private ActualCollaborators collaborators;
		private ActualRepositoryActionsPermissions actionsPermissions;
		private ForkPullRequestApproval.Policy forkPullRequestApproval;
		private ActualArtifactAndLogRetention artifactAndLogRetention;
		private ActionsAccessLevel.Level actionsAccessLevel;
		private ActualPrivateForkPullRequestWorkflows privateForkPullRequestWorkflows;
		private List<ActualAutolink> autolinks;
		private List<ActualActionsPolicy> actionsPolicies;
		private List<ActualLabel> labels;
		private ActualCodeScanningDefaultSetupOptions codeScanning;
		private ActualSecurityAndAnalysis security = defaultSecurityAndAnalysis();
		private ActualOidcSubjectClaim oidcSubjectClaim;
		private ActualActionsCache actionsCache;
		private ActualPullRequestLimit pullRequestLimit;
		private List<ActualDeployKey> deployKeys;
		private ActualCopilotCodeReview copilotCodeReview;
		private ActualCodeQuality codeQuality;
		private ActualIssueCreationPolicy issueCreationPolicy;
		private ActualSponsorships sponsorships;
		private Boolean vulnerabilityAlerts = false;
		private List<ActualWorkflow> workflows = List.of();
		private List<ActualSecret> dependabotSecrets = List.of();
		private List<ActualSecret> codespacesSecrets;
		private List<ActualSecret> agentsSecrets;
		private List<ActualVariable> agentsVariables;
		private ActualDependabotRunner dependabotRunner;

		CollectionsBuilder branchProtections(
				Map<String, ActualBranchProtection> value
		) {
			this.branchProtections = value;
			return this;
		}

		CollectionsBuilder absentBranches(String... value) {
			this.absentBranches = Set.of(value);
			return this;
		}

		CollectionsBuilder workflows(ActualWorkflow... value) {
			this.workflows = List.of(value);
			return this;
		}

		CollectionsBuilder rulesets(List<ActualRuleset> value) {
			this.rulesets = value;
			return this;
		}

		CollectionsBuilder actionSecrets(List<ActualSecret> value) {
			this.actionSecrets = value;
			return this;
		}

		CollectionsBuilder environments(Map<String, ActualEnvironment> value) {
			this.environments = value;
			return this;
		}

		CollectionsBuilder environmentSecrets(
				Map<String, List<ActualSecret>> value
		) {
			this.environmentSecrets = value;
			return this;
		}

		CollectionsBuilder pages(Optional<ActualPages> value) {
			this.pages = value;
			return this;
		}

		CollectionsBuilder actionVariables(List<ActualVariable> value) {
			this.actionVariables = value;
			return this;
		}

		CollectionsBuilder environmentVariables(
				Map<String, List<ActualVariable>> value
		) {
			this.environmentVariables = value;
			return this;
		}

		CollectionsBuilder webhooks(List<ActualWebhook> value) {
			this.webhooks = value;
			return this;
		}

		CollectionsBuilder customPropertyValues(
				List<ActualCustomPropertyValue> value
		) {
			this.customPropertyValues = value;
			return this;
		}

		CollectionsBuilder repository(ActualRepository value) {
			this.repository = value;
			return this;
		}

		CollectionsBuilder collaborators(ActualCollaborators value) {
			this.collaborators = value;
			return this;
		}

		CollectionsBuilder actionsPolicy(
				ActualRepositoryActionsPermissions permissions,
				ForkPullRequestApproval.Policy approval,
				ActualArtifactAndLogRetention retention
		) {
			this.actionsPermissions = permissions;
			this.forkPullRequestApproval = approval;
			this.artifactAndLogRetention = retention;
			return this;
		}

		CollectionsBuilder privateActions(
				ActionsAccessLevel.Level access,
				ActualPrivateForkPullRequestWorkflows forks
		) {
			this.actionsAccessLevel = access;
			this.privateForkPullRequestWorkflows = forks;
			return this;
		}

		CollectionsBuilder dependabotSecrets(List<ActualSecret> value) {
			this.dependabotSecrets = value;
			return this;
		}

		CollectionsBuilder codespacesSecrets(List<ActualSecret> value) {
			this.codespacesSecrets = value;
			return this;
		}

		CollectionsBuilder agents(
				List<ActualSecret> secrets,
				List<ActualVariable> variables
		) {
			this.agentsSecrets = secrets;
			this.agentsVariables = variables;
			return this;
		}

		CollectionsBuilder dependabotRunner(ActualDependabotRunner value) {
			this.dependabotRunner = value;
			return this;
		}

		CollectionsBuilder actionsPolicies(ActualActionsPolicy... value) {
			this.actionsPolicies = List.of(value);
			return this;
		}

		CollectionsBuilder autolinks(List<ActualAutolink> value) {
			this.autolinks = value;
			return this;
		}

		CollectionsBuilder vulnerabilityAlerts(Boolean value) {
			this.vulnerabilityAlerts = value;
			return this;
		}

		CollectionsBuilder codeSecurity(boolean value) {
			this.security = new ActualSecurityAndAnalysis(
					true,
					true,
					false,
					false,
					false,
					value,
					false,
					false,
					false,
					List.of()
			);
			return this;
		}

		CollectionsBuilder codeScanning(
				String querySuite,
				String threatModel,
				String runnerType,
				String runnerLabel
		) {
			this.codeScanning = new ActualCodeScanningDefaultSetupOptions(
					querySuite,
					threatModel,
					runnerType,
					runnerLabel
			);
			return this;
		}

		CollectionsBuilder labels(ActualLabel... value) {
			this.labels = List.of(value);
			return this;
		}

		CollectionsBuilder oidcSubjectClaim(ActualOidcSubjectClaim value) {
			this.oidcSubjectClaim = value;
			return this;
		}

		CollectionsBuilder actionsCache(ActualActionsCache value) {
			this.actionsCache = value;
			return this;
		}

		CollectionsBuilder pullRequestLimit(ActualPullRequestLimit value) {
			this.pullRequestLimit = value;
			return this;
		}

		CollectionsBuilder deployKeys(List<ActualDeployKey> value) {
			this.deployKeys = value;
			return this;
		}

		CollectionsBuilder copilotCodeReview(ActualCopilotCodeReview value) {
			this.copilotCodeReview = value;
			return this;
		}

		CollectionsBuilder codeQuality(ActualCodeQuality value) {
			this.codeQuality = value;
			return this;
		}

		CollectionsBuilder issueCreationPolicy(String value) {
			this.issueCreationPolicy = new ActualIssueCreationPolicy(
					"R_1",
					value
			);
			return this;
		}

		CollectionsBuilder sponsorships(boolean value) {
			this.sponsorships = new ActualSponsorships("R_1", value);
			return this;
		}

		RepositoryState build() {
			return new RepositoryState(
					new RepoRef("acme", "api"),
					repository,
					security,
					vulnerabilityAlerts,
					false,
					false,
					false,
					false,
					branchProtections,
					rulesets,
					actionSecrets,
					environments,
					environmentSecrets,
					defaultWorkflowPermissions(),
					pages,
					actionVariables,
					environmentVariables,
					webhooks,
					customPropertyValues,
					collaborators,
					workflows,
					dependabotSecrets,
					UnavailableFeatures.NONE,
					actionsPermissions,
					forkPullRequestApproval,
					artifactAndLogRetention,
					actionsAccessLevel,
					privateForkPullRequestWorkflows,
					autolinks,
					labels,
					oidcSubjectClaim,
					actionsCache,
					pullRequestLimit,
					deployKeys,
					codespacesSecrets,
					agentsSecrets,
					agentsVariables,
					dependabotRunner,
					copilotCodeReview,
					codeQuality,
					issueCreationPolicy,
					sponsorships,
					Map.of(),
					absentBranches,
					codeScanning,
					actionsPolicies,
					null
			);
		}

	}

	private static ActualBranchProtection defaultBranchProtection() {
		return new ActualBranchProtection(
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				Set.of(),
				Optional.empty(),
				Optional.empty()
		);
	}

	/**
	 * A repository at GitHub's defaults, at rest on every field this exporter
	 * covers.
	 */
	private static RepositoryState defaultState() {
		return state(
				defaultRepository(),
				defaultSecurityAndAnalysis(),
				false,
				false,
				false,
				false,
				false,
				defaultWorkflowPermissions()
		);
	}

	@Test
	void aRepositoryAtGitHubsDefaultsExportsOnlyName() {
		PklNode entry = RepositoryExporter
				.entry(defaultState(), List.of(), DEFAULTS);

		assertThat(PklWriter.write(entry)).isEqualTo("""
				name = "api"
				""");
	}

	/**
	 * A group the token could not read is a note where that group's section
	 * would otherwise sit, not an empty section indistinguishable from "GitHub
	 * has nothing there" — the same rule {@code AccountExporterTest} pins for
	 * an organization. {@code action_secrets} and {@code collaborators} are
	 * picked because they sit at opposite ends of {@code collectionMembers}:
	 * this also proves a note earlier in the method doesn't swallow or reorder
	 * one that comes later.
	 */
	/**
	 * Eleven group names have no read of their own to fail, so there is no
	 * section for a note to sit beside: nine are fields of
	 * {@code security_and_analysis} on {@code GET /repos/\{owner\}/\{repo\}},
	 * {@code topics} is a field of that same response, and {@code archived}
	 * comes from the account listing. A failure there fails the whole entry
	 * rather than one group. {@code repo_settings} has a note although it is
	 * read there too: GitHub may leave out the merge settings.
	 */
	private static final Set<Drifty.GroupName> NO_READ_OF_THEIR_OWN = Set.of(
			Drifty.GroupName.ARCHIVED,
			Drifty.GroupName.TOPICS,
			Drifty.GroupName.ADVANCED_SECURITY,
			Drifty.GroupName.CODE_SECURITY,
			Drifty.GroupName.SECRET_SCANNING,
			Drifty.GroupName.SECRET_SCANNING_AI_DETECTION,
			Drifty.GroupName.SECRET_SCANNING_DELEGATED_ALERT_DISMISSAL,
			Drifty.GroupName.SECRET_SCANNING_DELEGATED_BYPASS,
			Drifty.GroupName.SECRET_SCANNING_NON_PROVIDER_PATTERNS,
			Drifty.GroupName.SECRET_SCANNING_PUSH_PROTECTION,
			Drifty.GroupName.SECRET_SCANNING_VALIDITY_CHECKS
	);

	/** A check of the exported file asks nothing about these. */
	private static final Set<Drifty.GroupName> COMPARED_WHEN_DECLARED = Set.of(
			Drifty.GroupName.AI_SCAN,
			Drifty.GroupName.ACTIONS_PERMISSIONS,
			Drifty.GroupName.FORK_PULL_REQUEST_APPROVAL,
			Drifty.GroupName.ARTIFACT_AND_LOG_RETENTION,
			Drifty.GroupName.ACTIONS_ACCESS_LEVEL,
			Drifty.GroupName.PRIVATE_FORK_PULL_REQUEST_WORKFLOWS,
			Drifty.GroupName.AUTOLINKS,
			Drifty.GroupName.LABELS,
			Drifty.GroupName.OIDC_SUBJECT_CLAIM,
			Drifty.GroupName.ACTIONS_CACHE,
			Drifty.GroupName.PULL_REQUEST_LIMIT,
			Drifty.GroupName.DEPLOY_KEYS,
			Drifty.GroupName.CODESPACES_SECRETS,
			Drifty.GroupName.AGENTS_SECRETS,
			Drifty.GroupName.AGENTS_VARIABLES,
			Drifty.GroupName.DEPENDABOT_RUNNER,
			Drifty.GroupName.COPILOT_CODE_REVIEW,
			Drifty.GroupName.CODE_QUALITY,
			Drifty.GroupName.ISSUE_CREATION_POLICY,
			Drifty.GroupName.SPONSORSHIPS,
			Drifty.GroupName.VULNERABILITY_ALERTS,
			Drifty.GroupName.AUTOMATED_SECURITY_FIXES,
			Drifty.GroupName.IMMUTABLE_RELEASES,
			Drifty.GroupName.PRIVATE_VULNERABILITY_REPORTING,
			Drifty.GroupName.CODE_SCANNING_DEFAULT_SETUP,
			Drifty.GroupName.ACTIONS_POLICIES
	);

	/**
	 * Issue #136 was an exported file that failed on exactly the request the
	 * export had already failed on, because the reason was a {@code //} comment
	 * and nothing else. The {@code managed} exclusion is what a later run acts
	 * on; the note is what tells a reader why. Both have to be there for
	 * <em>every</em> group a check reads unasked, and the test above only ever
	 * proved it for two of them — a note dropped from any other group changed
	 * nothing any assertion could see.
	 * <p>
	 * Reading the cases out of the enum is what makes a new group's missing
	 * note a failure here rather than a discovery in somebody's export.
	 */
	@ParameterizedTest(name = "{0}")
	@EnumSource(Drifty.GroupName.class)
	void everyGroupWithAReadOfItsOwnSaysWhyItIsMissing(Drifty.GroupName group) {
		var failures = List.of(
				new FetchFailures.Failure(
						group.toString(),
						"the token cannot read it"
				)
		);

		String written = PklWriter.write(
				RepositoryExporter.entry(defaultState(), failures, DEFAULTS)
		);

		String note = "// " + group + ": the token cannot read it";
		if (NO_READ_OF_THEIR_OWN.contains(group)) {
			assertThat(written).doesNotContain(note);
		} else {
			assertThat(written).contains(note);
		}
		if (COMPARED_WHEN_DECLARED.contains(group)) {
			assertThat(written).doesNotContain("managed {");
		} else {
			assertThat(written).contains(
					"managed {\n  groups {\n    \"" + group + "\"\n  }\n}\n"
			);
		}
	}

	@Test
	void aGroupFailureBecomesANoteWhereTheGroupWouldSit() {
		var failures = List.of(
				new FetchFailures.Failure("action_secrets", "read failed"),
				new FetchFailures.Failure("collaborators", "read failed")
		);

		PklNode entry = RepositoryExporter
				.entry(defaultState(), failures, DEFAULTS);

		assertThat(PklWriter.write(entry)).isEqualTo(
				"""
						name = "api"
						// drifty could not export these groups in full; leaving them unmanaged is what
						// makes this file checkable as written. The reason for each is noted below;
						// drop a name once its reason no longer applies.
						managed {
						  groups {
						    "action_secrets"
						    "collaborators"
						  }
						}
						// action_secrets: read failed
						// collaborators: read failed
						"""
		);
	}

	@Test
	void aChangedMergeSettingExportsNameAndThatSetting() {
		ActualRepository base = defaultRepository();
		ActualRepository changed = new ActualRepository(
				base.archived(),
				base.organizationOwned(),
				base.description(),
				base.homepage(),
				base.visibility(),
				base.defaultBranch(),
				base.topics(),
				base.hasIssues(),
				base.hasProjects(),
				base.hasWiki(),
				base.hasDiscussions(),
				base.hasPullRequests(),
				base.pullRequestCreationPolicy(),
				base.isTemplate(),
				base.allowForking(),
				base.webCommitSignoffRequired(),
				base.allowMergeCommit(),
				base.allowSquashMerge(),
				base.allowRebaseMerge(),
				base.allowAutoMerge(),
				base.allowUpdateBranch(),
				base.deleteBranchOnMerge(),
				SquashMergeCommitTitle.PR_TITLE,
				base.squashMergeCommitMessage(),
				base.mergeCommitTitle(),
				base.mergeCommitMessage()
		);
		RepositoryState state = state(
				changed,
				defaultSecurityAndAnalysis(),
				false,
				false,
				false,
				false,
				false,
				defaultWorkflowPermissions()
		);

		PklNode entry = RepositoryExporter.entry(state, List.of(), DEFAULTS);

		assertThat(PklWriter.write(entry)).isEqualTo("""
				name = "api"
				squashMergeCommitTitle = "PR_TITLE"
				""");
	}

	/**
	 * GitHub's answer may leave both out, and a {@code null} written for them
	 * would be a file the schema refuses.
	 */
	@Test
	void pullRequestSettingsGitHubLeavesOutAreNotExported() {
		ActualRepository base = defaultRepository();
		ActualRepository unknown = new ActualRepository(
				base.archived(),
				base.organizationOwned(),
				base.description(),
				base.homepage(),
				base.visibility(),
				base.defaultBranch(),
				base.topics(),
				base.hasIssues(),
				base.hasProjects(),
				base.hasWiki(),
				base.hasDiscussions(),
				null,
				null,
				base.isTemplate(),
				base.allowForking(),
				base.webCommitSignoffRequired(),
				base.allowMergeCommit(),
				base.allowSquashMerge(),
				base.allowRebaseMerge(),
				base.allowAutoMerge(),
				base.allowUpdateBranch(),
				base.deleteBranchOnMerge(),
				base.squashMergeCommitTitle(),
				base.squashMergeCommitMessage(),
				base.mergeCommitTitle(),
				base.mergeCommitMessage()
		);
		RepositoryState state = state(
				unknown,
				defaultSecurityAndAnalysis(),
				false,
				false,
				false,
				false,
				false,
				defaultWorkflowPermissions()
		);

		PklNode entry = RepositoryExporter.entry(state, List.of(), DEFAULTS);

		assertThat(PklWriter.write(entry)).isEqualTo("""
				name = "api"
				""");
	}

	@Test
	void anArchivedRepositoryExportsArchivedAndTheNoteWithNoSecurityFields() {
		ActualRepository base = defaultRepository();
		ActualRepository archived = new ActualRepository(
				true,
				base.organizationOwned(),
				base.description(),
				base.homepage(),
				base.visibility(),
				base.defaultBranch(),
				base.topics(),
				base.hasIssues(),
				base.hasProjects(),
				base.hasWiki(),
				base.hasDiscussions(),
				base.hasPullRequests(),
				base.pullRequestCreationPolicy(),
				base.isTemplate(),
				base.allowForking(),
				base.webCommitSignoffRequired(),
				base.allowMergeCommit(),
				base.allowSquashMerge(),
				base.allowRebaseMerge(),
				base.allowAutoMerge(),
				base.allowUpdateBranch(),
				base.deleteBranchOnMerge(),
				base.squashMergeCommitTitle(),
				base.squashMergeCommitMessage(),
				base.mergeCommitTitle(),
				base.mergeCommitMessage()
		);
		// Values that differ from every default, so a broken archived guard
		// would leak them as real drift instead of staying silent — not
		// values the checker actually failed to read: security_and_analysis
		// and workflow permissions are fetched regardless of archived state,
		// they are just never compared once archived = true (see the class
		// comment).
		ActualSecurityAndAnalysis driftedSecurity = new ActualSecurityAndAnalysis(
				false,
				false,
				false,
				false,
				false,
				null,
				false,
				false,
				false,
				List.of()
		);
		ActualWorkflowPermissions driftedWorkflowPermissions = new ActualWorkflowPermissions(
				DefaultWorkflowPermissions.WRITE,
				true
		);
		RepositoryState state = state(
				archived,
				driftedSecurity,
				false,
				false,
				false,
				false,
				false,
				driftedWorkflowPermissions
		);

		PklNode entry = RepositoryExporter.entry(state, List.of(), DEFAULTS);

		assertThat(PklWriter.write(entry)).isEqualTo(
				"""
						name = "api"
						archived = true
						// drifty compares only archived while a repository is archived: the settings
						// above are exported but not compared until it is unarchived, and its security
						// settings and collections are not exported at all
						"""
		);
	}

	/**
	 * The settings an archived repository does export are the ones GitHub
	 * returns in the repository details response, and they are what the config
	 * would hold the day someone unarchives it — leaving them out would hand
	 * {@code defaultBranch}, {@code hasIssues} and the rest the schema's
	 * defaults instead of the repository's own values, and {@code --fix} would
	 * apply that difference the moment {@code archived = false}. The note
	 * therefore has to say they are exported but not compared, not that they
	 * are neither.
	 */
	@Test
	void anArchivedRepositoryExportsTheSettingsItsNoteSaysAreExported() {
		ActualRepository base = defaultRepository();
		ActualRepository archived = new ActualRepository(
				true,
				base.organizationOwned(),
				"A Framework enabling Device Interaction using REST.",
				"http://arlol.github.com/intairact.html",
				base.visibility(),
				"master",
				base.topics(),
				false,
				base.hasProjects(),
				false,
				base.hasDiscussions(),
				base.hasPullRequests(),
				base.pullRequestCreationPolicy(),
				base.isTemplate(),
				base.allowForking(),
				base.webCommitSignoffRequired(),
				base.allowMergeCommit(),
				base.allowSquashMerge(),
				base.allowRebaseMerge(),
				base.allowAutoMerge(),
				base.allowUpdateBranch(),
				base.deleteBranchOnMerge(),
				base.squashMergeCommitTitle(),
				base.squashMergeCommitMessage(),
				base.mergeCommitTitle(),
				base.mergeCommitMessage()
		);
		RepositoryState state = state(
				archived,
				defaultSecurityAndAnalysis(),
				false,
				false,
				false,
				false,
				false,
				defaultWorkflowPermissions()
		);

		PklNode entry = RepositoryExporter.entry(state, List.of(), DEFAULTS);

		assertThat(PklWriter.write(entry)).isEqualTo(
				"""
						name = "api"
						archived = true
						description = "A Framework enabling Device Interaction using REST."
						homepageUrl = "http://arlol.github.com/intairact.html"
						defaultBranch = "master"
						hasIssues = false
						hasWiki = false
						// drifty compares only archived while a repository is archived: the settings
						// above are exported but not compared until it is unarchived, and its security
						// settings and collections are not exported at all
						"""
		);
	}

	@Test
	void aPrivateRepositoryExportsVisibilityAsAFieldAndANote() {
		ActualRepository priv = defaultRepository(RepositoryVisibility.PRIVATE);
		RepositoryState state = state(
				priv,
				defaultSecurityAndAnalysis(),
				false,
				false,
				false,
				false,
				false,
				defaultWorkflowPermissions()
		);

		PklNode entry = RepositoryExporter.entry(state, List.of(), DEFAULTS);

		assertThat(PklWriter.write(entry)).isEqualTo(
				"""
						name = "api"
						visibility = "private"
						// visibility is private on GitHub; drifty reports it but never changes it:
						// public to private breaks forks, private to public exposes code
						"""
		);
	}

	@Test
	void allowForkingIsOmittedForANonOrganizationOwnedRepository() {
		// RepoSettingsDriftGroup only compares allow_forking on an
		// organization-owned repository, so a personal repository's export
		// must not invent that comparison even when the value differs.
		ActualRepository personal = personalRepository();
		RepositoryState state = state(
				personal,
				defaultSecurityAndAnalysis(),
				false,
				false,
				false,
				false,
				false,
				defaultWorkflowPermissions()
		);

		PklNode entry = RepositoryExporter.entry(state, List.of(), DEFAULTS);

		assertThat(PklWriter.write(entry)).isEqualTo("""
				name = "api"
				""");
	}

	@Test
	void topicsAreEmittedSorted() {
		ActualRepository base = defaultRepository();
		ActualRepository withTopics = new ActualRepository(
				base.archived(),
				base.organizationOwned(),
				base.description(),
				base.homepage(),
				base.visibility(),
				base.defaultBranch(),
				List.of("zebra", "alpha"),
				base.hasIssues(),
				base.hasProjects(),
				base.hasWiki(),
				base.hasDiscussions(),
				base.hasPullRequests(),
				base.pullRequestCreationPolicy(),
				base.isTemplate(),
				base.allowForking(),
				base.webCommitSignoffRequired(),
				base.allowMergeCommit(),
				base.allowSquashMerge(),
				base.allowRebaseMerge(),
				base.allowAutoMerge(),
				base.allowUpdateBranch(),
				base.deleteBranchOnMerge(),
				base.squashMergeCommitTitle(),
				base.squashMergeCommitMessage(),
				base.mergeCommitTitle(),
				base.mergeCommitMessage()
		);
		RepositoryState state = state(
				withTopics,
				defaultSecurityAndAnalysis(),
				false,
				false,
				false,
				false,
				false,
				defaultWorkflowPermissions()
		);

		PklNode entry = RepositoryExporter.entry(state, List.of(), DEFAULTS);

		assertThat(PklWriter.write(entry)).isEqualTo("""
				name = "api"
				topics = new Listing {
				  "alpha"
				  "zebra"
				}
				""");
	}

	@Test
	void secretScanningDelegatedBypassReviewersAreEmittedSorted() {
		ActualSecurityAndAnalysis security = new ActualSecurityAndAnalysis(
				true,
				true,
				false,
				false,
				false,
				null,
				false,
				false,
				true,
				List.of(
						new BypassReviewer("TEAM", 2L, "EXEMPT"),
						new BypassReviewer("ROLE", 1L, "ALWAYS")
				)
		);
		RepositoryState state = state(
				defaultRepository(),
				security,
				false,
				false,
				false,
				false,
				false,
				defaultWorkflowPermissions()
		);

		PklNode entry = RepositoryExporter.entry(state, List.of(), DEFAULTS);

		assertThat(PklWriter.write(entry)).isEqualTo("""
				name = "api"
				secretScanningDelegatedBypass = true
				secretScanningDelegatedBypassReviewers {
				  new {
				    reviewerId = 1
				    reviewerType = "ROLE"
				    mode = "ALWAYS"
				  }
				  new {
				    reviewerId = 2
				    reviewerType = "TEAM"
				    mode = "EXEMPT"
				  }
				}
				""");
	}

	@Test
	void workflowPermissionsAreExportedWhenTheyDiffer() {
		RepositoryState state = state(
				defaultRepository(),
				defaultSecurityAndAnalysis(),
				false,
				false,
				false,
				false,
				false,
				new ActualWorkflowPermissions(
						DefaultWorkflowPermissions.WRITE,
						true
				)
		);

		PklNode entry = RepositoryExporter.entry(state, List.of(), DEFAULTS);

		assertThat(PklWriter.write(entry)).isEqualTo("""
				name = "api"
				defaultWorkflowPermissions = "write"
				canApprovePullRequestReviews = true
				""");
	}

	@Test
	void nullWorkflowPermissionsAreGuardedNotDereferenced() {
		RepositoryState state = state(
				defaultRepository(),
				defaultSecurityAndAnalysis(),
				false,
				false,
				false,
				false,
				false,
				null
		);

		PklNode entry = RepositoryExporter.entry(state, List.of(), DEFAULTS);

		assertThat(PklWriter.write(entry)).isEqualTo("""
				name = "api"
				""");
	}

	/**
	 * Only what somebody switched off is a wish worth writing down. One GitHub
	 * paused stays out, so the next check reports it.
	 */
	@Test
	void onlyWorkflowsSwitchedOffByHandAreExported() {
		RepositoryState state = new CollectionsBuilder().workflows(
				new ActualWorkflow(
						1,
						"old.yaml",
						WorkflowState.DISABLED_MANUALLY
				),
				new ActualWorkflow(2, "main.yaml", WorkflowState.ACTIVE),
				new ActualWorkflow(
						3,
						"cron.yaml",
						WorkflowState.DISABLED_INACTIVITY
				),
				new ActualWorkflow(4, "fork.yaml", WorkflowState.DISABLED_FORK),
				new ActualWorkflow(
						5,
						"beta.yaml",
						WorkflowState.DISABLED_MANUALLY
				)
		).build();

		assertThat(
				PklWriter.write(
						RepositoryExporter.entry(state, List.of(), DEFAULTS)
				)
		).isEqualTo("""
				name = "api"
				disabledWorkflows = new Listing {
				  "beta.yaml"
				  "old.yaml"
				}
				""");
	}

	@Test
	void branchProtectionsAreKeyedByPatternAndSorted() {
		RepositoryState state = new CollectionsBuilder()
				.branchProtections(
						Map.of(
								"release/*",
								new ActualBranchProtection(
										true,
										false,
										false,
										false,
										false,
										false,
										false,
										false,
										false,
										false,
										Set.of(),
										Optional.empty(),
										Optional.empty()
								),
								"main",
								defaultBranchProtection()
						)
				)
				.build();

		PklNode entry = RepositoryExporter.entry(state, List.of(), DEFAULTS);

		assertThat(PklWriter.write(entry)).isEqualTo("""
				name = "api"
				branchProtections {
				  ["main"] {}
				  ["release/*"] {
				    enforceAdmins = true
				  }
				}
				""");
	}

	@Test
	void anyAppIsClaimedOnlyForABranchThatExists() {
		var requiresCi = defaultBranchProtection()
				.withRequiredStatusChecks(Set.of(new StatusCheck("ci", null)));
		RepositoryState state = new CollectionsBuilder()
				.branchProtections(
						Map.of("main", requiresCi, "gone", requiresCi)
				)
				.absentBranches("gone")
				.build();

		assertThat(
				PklWriter.write(
						RepositoryExporter.entry(state, List.of(), DEFAULTS)
				)
		).isEqualTo("""
				name = "api"
				branchProtections {
				  ["gone"] {
				    requiredStatusChecks {
				      new {
				        context = "ci"
				      }
				    }
				  }
				  ["main"] {
				    requiredStatusChecks {
				      new {
				        context = "ci"
				        appId = -1
				      }
				    }
				  }
				}
				""");
	}

	@Test
	void rulesetsGoThroughRulesetExporterWithRepositoryScope() {
		// repositoryNameProtected only exists in the schema on OrgRuleset, so
		// RulesetExporter only writes it when orgScope is true. Setting it
		// here and expecting it absent is what proves the attach step passes
		// false rather than true — a fixture with every field at its default
		// would render identically either way.
		ActualRuleset withRepositoryNameProtected = new ActualRuleset(
				1L,
				"main",
				"branch",
				"active",
				Set.of(),
				Set.of(),
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				Set.of(),
				null,
				Set.of(),
				Set.of(),
				null,
				null,
				null,
				null,
				null,
				null,
				Set.of(),
				null,
				Set.of(),
				Set.of(),
				null,
				Set.of(),
				null,
				Set.of(),
				null,
				null,
				null,
				false,
				Set.of(),
				List.of(),
				Set.of(),
				new RepositoryCondition(
						new RepositoryCondition.ByName(
								Set.of(),
								Set.of(),
								true
						),
						null,
						null
				),
				null
		);
		RepositoryState state = new CollectionsBuilder()
				.rulesets(List.of(withRepositoryNameProtected))
				.build();

		PklNode entry = RepositoryExporter.entry(state, List.of(), DEFAULTS);

		assertThat(PklWriter.write(entry)).isEqualTo("""
				name = "api"
				rulesets {
				  ["main"] {}
				}
				""");
	}

	@Test
	void environmentsCarryTheirOwnSecretsAndVariablesByName() {
		RepositoryState state = new CollectionsBuilder().environments(
				Map.of("production", new ActualEnvironment(10, false, false))
		)
				.environmentSecrets(
						Map.of(
								"production",
								List.of(
										new ActualSecret(
												"token",
												"2024-01-01T00:00:00Z"
										)
								)
						)
				)
				.environmentVariables(
						Map.of(
								"production",
								List.of(new ActualVariable("region", "eu"))
						)
				)
				.build();

		PklNode entry = RepositoryExporter.entry(state, List.of(), DEFAULTS);

		assertThat(PklWriter.write(entry)).isEqualTo(
				"""
						name = "api"
						environments {
						  ["production"] {
						    secrets = new Listing {
						      "token"
						    }
						    // secret values are never returned by GitHub; supply them through
						    // DRIFTY_GITHUB_SECRETS, see unknownSecrets above
						    variables {
						      ["region"] = "eu"
						    }
						    waitTimer = 10
						  }
						}
						"""
		);
	}

	@Test
	void webhooksGoThroughWebhookExporterSortedByUrl() {
		RepositoryState state = new CollectionsBuilder()
				.webhooks(
						List.of(
								new ActualWebhook(
										2L,
										"https://z.example.com/hook",
										"form",
										false,
										true,
										Set.of("push"),
										false,
										null
								),
								new ActualWebhook(
										1L,
										"https://a.example.com/hook",
										"form",
										false,
										true,
										Set.of("push"),
										false,
										null
								)
						)
				)
				.build();

		PklNode entry = RepositoryExporter.entry(state, List.of(), DEFAULTS);

		assertThat(PklWriter.write(entry)).isEqualTo("""
				name = "api"
				webhooks {
				  ["a.example.com/hook"] {
				    url = "https://a.example.com/hook"
				  }
				  ["z.example.com/hook"] {
				    url = "https://z.example.com/hook"
				  }
				}
				""");
	}

	@Test
	void autolinksAreWrittenSortedByPrefix() {
		RepositoryState state = new CollectionsBuilder()
				.autolinks(
						List.of(
								new ActualAutolink(
										1L,
										"JIRA-",
										"https://jira.example.com/<num>",
										true
								),
								new ActualAutolink(
										2L,
										"BUG-",
										"https://bugs.example.com/<num>",
										false
								)
						)
				)
				.build();

		PklNode entry = RepositoryExporter.entry(state, List.of(), DEFAULTS);

		assertThat(PklWriter.write(entry)).isEqualTo("""
				name = "api"
				autolinks {
				  ["BUG-"] {
				    urlTemplate = "https://bugs.example.com/<num>"
				    alphanumeric = false
				  }
				  ["JIRA-"] {
				    urlTemplate = "https://jira.example.com/<num>"
				  }
				}
				""");
	}

	@Test
	void actionsPoliciesAreWrittenSortedByName() {
		String both = write(
				new CollectionsBuilder().actionsPolicies(
						new ActualActionsPolicy(
								1L,
								"releases",
								"active",
								List.of(".github/workflows/release-*"),
								List.of(),
								List.of("workflow_dispatch", "push"),
								false,
								List.of()
						),
						new ActualActionsPolicy(
								2L,
								"everything",
								"active",
								List.of(),
								List.of(".github/workflows/release-*"),
								List.of("push"),
								true,
								List.of()
						)
				)
		);

		assertThat(both).isEqualTo("""
				name = "api"
				actionsPolicies {
				  ["everything"] {
				    excludeWorkflows = new Listing {
				      ".github/workflows/release-*"
				    }
				    allowedEvents = new Listing {
				      "push"
				    }
				    requireLockfile = true
				  }
				  ["releases"] {
				    includeWorkflows = new Listing {
				      ".github/workflows/release-*"
				    }
				    allowedEvents = new Listing {
				      "push"
				      "workflow_dispatch"
				    }
				  }
				}
				""");
	}

	@Test
	void policiesThatLeavePullRequestTargetOpenSaySo() {
		assertThat(
				write(
						new CollectionsBuilder().actionsPolicies(
								new ActualActionsPolicy(
										1L,
										"ci",
										"evaluate",
										List.of(),
										List.of(),
										List.of("push"),
										false,
										List.of()
								)
						)
				)
		).endsWith(
				"""
						// GitHub lets pull_request_target start workflows here that no active policy
						// covers
						allowUnguardedPullRequestTarget = true
						"""
		);
	}

	/** The schema refuses the exported file otherwise. */
	@Test
	void aBlockForSomeWorkflowsLeavesTheOthersOpen() {
		var some = policy(
				List.of(".github/workflows/ci.yaml"),
				List.of("push")
		);

		assertThat(write(new CollectionsBuilder().actionsPolicies(some)))
				.contains("allowUnguardedPullRequestTarget = true");
		assertThat(
				write(
						new CollectionsBuilder().actionsPolicies(
								some,
								policy(List.of(), List.of("push"))
						)
				)
		).doesNotContain("allowUnguardedPullRequestTarget");
	}

	/** GitHub blocks the event by itself in public ones only. */
	@ParameterizedTest
	@EnumSource(names = { "PRIVATE", "INTERNAL" })
	void onlyAPublicRepositoryHasABlockToLift(RepositoryVisibility visibility) {
		assertThat(
				write(
						new CollectionsBuilder()
								.repository(defaultRepository(visibility))
								.actionsPolicies(
										policy(
												List.of(
														".github/workflows/ci.yaml"
												),
												List.of("push")
										)
								)
				)
		).contains("actionsPolicies {")
				.doesNotContain("allowUnguardedPullRequestTarget");
	}

	@Test
	void aPolicyTheConfigCannotDeclareIsLeftOut() {
		assertThat(
				write(
						new CollectionsBuilder().actionsPolicies(
								policy(List.of(), List.of("push"), "actors"),
								policy(List.of(), List.of()),
								policy(List.of(), null),
								policy(List.of(), List.of("moon")),
								policy(List.of("ci.yaml"), List.of("push"))
						)
				)
		).isEqualTo("name = \"api\"\n");
		assertThat(write(new CollectionsBuilder().actionsPolicies()))
				.isEqualTo("name = \"api\"\n");
	}

	@ParameterizedTest
	@ValueSource(
			strings = { "**/*", "**/a.yaml", ".github/**/*",
					".github/workflows/{a,ab}.yaml",
					".github/workflows/{a,ab}*" }
	)
	void aPathTheConfigCannotHoldIsNotSupported(String path) {
		assertThat(policy(List.of(path), List.of("push")).undeclarable())
				.isEqualTo("drifty does not support the path " + path);
	}

	@Test
	void aPathWithASetIsWritten() {
		assertThat(
				policy(List.of(".github/workflows/[a]b.yaml"), List.of("push"))
						.undeclarable()
		).isNull();
	}

	private static ActualActionsPolicy policy(
			List<String> include,
			List<String> events,
			String... unwritable
	) {
		return new ActualActionsPolicy(
				1L,
				"ci",
				"active",
				include,
				List.of(),
				events,
				false,
				List.of(unwritable)
		);
	}

	/** Writing none would make every later check ask for them. */
	@Test
	void aRepositoryWithoutAutolinksDeclaresNone() {
		RepositoryState state = new CollectionsBuilder().autolinks(List.of())
				.build();

		assertThat(
				PklWriter.write(
						RepositoryExporter.entry(state, List.of(), DEFAULTS)
				)
		).isEqualTo("""
				name = "api"
				""");
	}

	@Test
	void customRolesAreWrittenInTheirOwnMappings() {
		var custom = ActualCollaborators.unknownRole("say \"hi\"");
		var state = new CollectionsBuilder()
				.collaborators(
						new ActualCollaborators(
								Map.of("bob", custom, "alice", "push"),
								Map.of("sec", custom)
						)
				)
				.build();

		assertThat(
				PklWriter.write(
						RepositoryExporter.entry(state, List.of(), DEFAULTS)
				)
		).contains("""
				collaborators {
				  ["alice"] = "push"
				}
				collaboratorCustomRoles {
				  ["bob"] = "say \\"hi\\""
				}
				teamCustomRoles {
				  ["sec"] = "say \\"hi\\""
				}
				""");
	}

	@Test
	void aPersonalRepositoryExportsNoCustomRoles() {
		var custom = ActualCollaborators.unknownRole("security");

		assertThat(
				write(
						new CollectionsBuilder()
								.repository(personalRepository())
								.collaborators(
										new ActualCollaborators(
												Map.of("bob", custom),
												Map.of("sec", custom)
										)
								)
				)
		).doesNotContain("CustomRoles");
	}

	@Test
	void aRoleNoConfigCanDeclareIsLeftOut() {
		assertThat(
				write(
						new CollectionsBuilder().collaborators(
								new ActualCollaborators(
										Map.of(
												"alice",
												"moderate",
												"bob",
												ActualCollaborators
														.unknownRole("Write")
										),
										Map.of()
								)
						)
				)
		).contains("[\"alice\"] = \"moderate\"").doesNotContain("bob");
	}

	/** GitHub documents no default, so whatever it answers is written. */
	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	void codeSecurityIsWrittenWhereGitHubAnswersIt(boolean on) {
		assertThat(write(new CollectionsBuilder()))
				.doesNotContain("codeSecurity");
		assertThat(write(new CollectionsBuilder().codeSecurity(on)))
				.contains("codeSecurity = " + on);
	}

	@Test
	void onlyTheScanOptionsGitHubDoesNotGiveByDefaultAreWritten() {
		assertThat(
				write(
						new CollectionsBuilder().codeScanning(
								"default",
								"remote",
								"standard",
								""
						)
				)
		).doesNotContain("codeScanningDefaultSetupOptions");
		assertThat(
				write(
						new CollectionsBuilder()
								.codeScanning(null, null, null, null)
				)
		).doesNotContain("codeScanningDefaultSetupOptions");
		assertThat(
				write(
						new CollectionsBuilder().codeScanning(
								"extended",
								"remote",
								"standard",
								"left over"
						)
				)
		).contains("""
				codeScanningDefaultSetupOptions {
				  querySuite = "extended"
				}
				""");
		assertThat(
				write(
						new CollectionsBuilder().codeScanning(
								"default",
								"remote",
								"labeled",
								""
						)
				)
		).contains("""
				codeScanningDefaultSetupOptions {
				  runnerType = "labeled"
				}
				""");
	}

	@Test
	void labelsAreWrittenSortedByNameWithoutWhatIsNotSet() {
		assertThat(
				write(
						new CollectionsBuilder().labels(
								new ActualLabel("old", "ededed", "", true),
								new ActualLabel(
										"kind/bug",
										"b60205",
										"Broken",
										false
								)
						)
				)
		).isEqualTo("""
				name = "api"
				labels {
				  ["kind/bug"] {
				    color = "b60205"
				    description = "Broken"
				  }
				  ["old"] {
				    color = "ededed"
				    archived = true
				  }
				}
				""");
	}

	@Test
	void aRepositoryWithGitHubsOwnLabelsDeclaresNone() {
		assertThat(
				write(
						new CollectionsBuilder().labels(
								new ActualLabel(
										"bug",
										"d73a4a",
										"Something isn't working",
										false
								),
								new ActualLabel(
										"accessibility",
										"f143ab",
										"Barrier affecting people with disabilities",
										false
								)
						)
				)
		).isEqualTo("""
				name = "api"
				""");
	}

	@ParameterizedTest
	@CsvSource(
		{ "Bug,d73a4a,Something isn't working,false",
				"bug,ff0000,Something isn't working,false",
				"bug,d73a4a,Broken,false",
				"bug,d73a4a,Something isn't working,true",
				"bug,fc2929,Broken,false", "bug,cccccc,'',false",
				"bug,fc2929,'',true", "dependencies,ff0000,'',false",
				"dependencies,0366d6,Ours,false",
				"dependencies,0366d6,Pull requests that update a dependency file,true",
				"java,ff0000,Pull requests that update Java code,false",
				"java,ffa221,Ours,false",
				"docs,0075ca,Pull requests that update the docs,false",
				"maven,ededed,Ours,false", "maven,ededee,'',false",
				"maven,ededed,'',true" }
	)
	void aLabelOfGitHubsThatWasChangedIsWritten(
			String name,
			String color,
			String description,
			boolean archived
	) {
		assertThat(
				write(
						new CollectionsBuilder().labels(
								new ActualLabel(
										name,
										color,
										description,
										archived
								)
						)
				)
		).contains(
				"[\"" + name + "\"]",
				"color = \"" + color + "\"",
				description.isEmpty() ? ""
						: "description = \"" + description + "\""
		);
	}

	@ParameterizedTest
	@CsvSource(
		{ "bug,fc2929,''", "bug,ee0701,''", "help wanted,33aa3f,''",
				"wontfix,ffffff,''", "dependencies,0366d6,''",
				"dependencies,0366d6,Pull requests that update a dependency file",
				"java,ffa221,Pull requests that update Java code",
				"java,ffa221,Pull requests that update java code",
				"github_actions,000000,Pull requests that update GitHub Actions code",
				"maven-wrapper,ededed,''" }
	)
	void aLabelNobodyChoseIsNotWritten(
			String name,
			String color,
			String description
	) {
		assertThat(
				write(
						new CollectionsBuilder().labels(
								new ActualLabel(name, color, description, false)
						)
				)
		).isEqualTo("""
				name = "api"
				""");
	}

	private static String write(CollectionsBuilder state) {
		return PklWriter.write(
				RepositoryExporter.entry(state.build(), List.of(), DEFAULTS)
		);
	}

	@Test
	void autolinksThatCouldNotBeReadAreOnlyNoted() {
		assertThat(
				PklWriter.write(
						RepositoryExporter.entry(
								new CollectionsBuilder().build(),
								List.of(
										new FetchFailures.Failure(
												"autolinks",
												"HTTP 404 for autolinks on acme/api"
										)
								),
								DEFAULTS
						)
				)
		).isEqualTo("""
				name = "api"
				// autolinks: HTTP 404 for autolinks on acme/api
				""");
	}

	@Test
	void actionsSecretsAreListedByNameWithTheValueNote() {
		RepositoryState state = new CollectionsBuilder().actionSecrets(
				List.of(
						new ActualSecret("beta", "2024-01-01T00:00:00Z"),
						new ActualSecret("alpha", "2024-01-01T00:00:00Z")
				)
		).build();

		PklNode entry = RepositoryExporter.entry(state, List.of(), DEFAULTS);

		assertThat(PklWriter.write(entry)).isEqualTo(
				"""
						name = "api"
						actionsSecrets = new Listing {
						  "alpha"
						  "beta"
						}
						// secret values are never returned by GitHub; supply them through
						// DRIFTY_GITHUB_SECRETS, see unknownSecrets above
						"""
		);
	}

	@Test
	void dependabotSecretsAreListedByNameWithTheValueNote() {
		RepositoryState state = new CollectionsBuilder().dependabotSecrets(
				List.of(
						new ActualSecret("beta", "2024-01-01T00:00:00Z"),
						new ActualSecret("alpha", "2024-01-01T00:00:00Z")
				)
		).build();

		PklNode entry = RepositoryExporter.entry(state, List.of(), DEFAULTS);

		assertThat(PklWriter.write(entry)).isEqualTo(
				"""
						name = "api"
						dependabotSecrets = new Listing {
						  "alpha"
						  "beta"
						}
						// secret values are never returned by GitHub; supply them through
						// DRIFTY_GITHUB_SECRETS, see unknownSecrets above
						"""
		);
	}

	@Test
	void dependabotSecretsThatCouldNotBeReadAreNotedAndLeftUnmanaged() {
		PklNode entry = RepositoryExporter.entry(
				defaultState(),
				List.of(
						new FetchFailures.Failure(
								"dependabot_secrets",
								"read failed"
						)
				),
				DEFAULTS
		);

		assertThat(PklWriter.write(entry)).contains("\"dependabot_secrets\"")
				.contains("// dependabot_secrets: read failed");
	}

	/** An empty list would ask every check for a permission of its own. */
	@Test
	void codespacesSecretsAreListedOnlyWhereThereAreAny() {
		RepositoryState none = new CollectionsBuilder()
				.codespacesSecrets(List.of())
				.build();
		RepositoryState one = new CollectionsBuilder().codespacesSecrets(
				List.of(new ActualSecret("NPM_TOKEN", "2024-01-01T00:00:00Z"))
		).build();

		assertThat(
				PklWriter.write(
						RepositoryExporter.entry(none, List.of(), DEFAULTS)
				)
		).doesNotContain("codespacesSecrets");
		assertThat(
				PklWriter.write(
						RepositoryExporter.entry(one, List.of(), DEFAULTS)
				)
		).isEqualTo(
				"""
						name = "api"
						codespacesSecrets = new Listing {
						  "NPM_TOKEN"
						}
						// secret values are never returned by GitHub; supply them through
						// DRIFTY_GITHUB_SECRETS, see unknownSecrets above
						"""
		);
	}

	@Test
	void agentsSecretsAndVariablesAreWrittenOnlyWhereThereAreAny() {
		RepositoryState none = new CollectionsBuilder()
				.agents(List.of(), List.of())
				.build();
		RepositoryState some = new CollectionsBuilder().agents(
				List.of(new ActualSecret("TOKEN", "2024-01-01T00:00:00Z")),
				List.of(new ActualVariable("REGION", "eu"))
		).build();

		assertThat(
				PklWriter.write(
						RepositoryExporter.entry(none, List.of(), DEFAULTS)
				)
		).doesNotContain("agents");
		assertThat(
				PklWriter.write(
						RepositoryExporter.entry(some, List.of(), DEFAULTS)
				)
		).isEqualTo(
				"""
						name = "api"
						agentsSecrets = new Listing {
						  "TOKEN"
						}
						// secret values are never returned by GitHub; supply them through
						// DRIFTY_GITHUB_SECRETS, see unknownSecrets above
						agentsVariables {
						  ["REGION"] = "eu"
						}
						"""
		);
	}

	@Test
	void theStandardDependabotRunnerIsNotWritten() {
		assertThat(write(runner("standard", List.of(), null))).isEqualTo("""
				name = "api"
				""");
	}

	@Test
	void aLabeledDependabotRunnerIsWrittenWithItsGroup() {
		assertThat(write(runner("labeled", List.of("linux"), "Builders")))
				.isEqualTo("""
						name = "api"
						dependabotRunner {
						  runnerType = "labeled"
						  runnerLabel = "linux"
						  runnerGroup = "Builders"
						}
						""");
	}

	/** The schema's label would stay without the null, and be refused. */
	@Test
	void theStandardDependabotRunnerIsWrittenAgainstASchemaWithAnother(
			@TempDir Path dir
	) throws IOException {
		String unset = "dependabotRunner: DependabotRunner?";
		String original = Files.readString(Path.of("config/drifty.pkl"));
		assertThat(original).containsOnlyOnce(unset);
		Path schema = Files.writeString(
				dir.resolve("schema.pkl"),
				original.replace(
						unset,
						unset + " = new { runnerType = \"labeled\"; runnerLabel = \"linux\" }"
				)
		);

		assertThat(
				PklWriter
						.write(
								RepositoryExporter.entry(
										runner("standard", List.of(), null)
												.build(),
										List.of(),
										SchemaDefaults.of(schema.toString())
								)
						)
		).isEqualTo("""
				name = "api"
				dependabotRunner {
				  runnerType = "standard"
				  runnerLabel = null
				}
				""");
	}

	private static CollectionsBuilder runner(
			String type,
			List<String> labels,
			String group
	) {
		return new CollectionsBuilder().dependabotRunner(
				new ActualDependabotRunner(type, labels, group)
		);
	}

	@Test
	void noActionsSecretsMeansNoNote() {
		RepositoryState state = defaultState();

		PklNode entry = RepositoryExporter.entry(state, List.of(), DEFAULTS);

		assertThat(PklWriter.write(entry))
				.doesNotContain("DRIFTY_GITHUB_SECRETS");
	}

	@Test
	void actionsVariablesAreMappedNameToValueSorted() {
		RepositoryState state = new CollectionsBuilder()
				.actionVariables(
						List.of(
								new ActualVariable("zebra", "z"),
								new ActualVariable("alpha", "a")
						)
				)
				.build();

		PklNode entry = RepositoryExporter.entry(state, List.of(), DEFAULTS);

		assertThat(PklWriter.write(entry)).isEqualTo("""
				name = "api"
				actionsVariables {
				  ["alpha"] = "a"
				  ["zebra"] = "z"
				}
				""");
	}

	@Test
	void pagesIsEmittedAsAnObjectWhenPresent() {
		RepositoryState state = new CollectionsBuilder()
				.pages(
						Optional.of(
								new ActualPages(
										"legacy",
										Optional.of(
												new ActualPages.Source(
														"main",
														"/docs"
												)
										),
										true,
										"",
										null
								)
						)
				)
				.build();

		PklNode entry = RepositoryExporter.entry(state, List.of(), DEFAULTS);

		assertThat(PklWriter.write(entry)).isEqualTo("""
				name = "api"
				pages {
				  buildType = "legacy"
				  sourceBranch = "main"
				  sourcePath = "/docs"
				}
				""");
	}

	@Test
	void noPagesMeansNoPagesField() {
		RepositoryState state = defaultState();

		PklNode entry = RepositoryExporter.entry(state, List.of(), DEFAULTS);

		assertThat(PklWriter.write(entry)).doesNotContain("pages");
	}

	/**
	 * {@code CustomPropertiesDriftGroup} keeps single-valued and multi-select
	 * property values in two separate maps because the schema does; a value
	 * whose {@code values()} list is non-empty routes to
	 * {@code customMultiSelectProperties} and everything else with a non-null
	 * {@code value()} routes to {@code customProperties} — both in the same
	 * call, so a routing bug in one direction cannot hide behind the other
	 * being absent.
	 */
	@Test
	void customPropertiesSplitSingleValuedFromMultiSelect() {
		RepositoryState state = new CollectionsBuilder().customPropertyValues(
				List.of(
						new ActualCustomPropertyValue(
								"team",
								"platform",
								List.of()
						),
						new ActualCustomPropertyValue(
								"environments",
								null,
								List.of("staging", "production")
						),
						new ActualCustomPropertyValue("unset", null, List.of())
				)
		).build();

		PklNode entry = RepositoryExporter.entry(state, List.of(), DEFAULTS);

		assertThat(PklWriter.write(entry)).isEqualTo("""
				name = "api"
				customProperties {
				  ["team"] = "platform"
				}
				customMultiSelectProperties {
				  ["environments"] {
				    "production"
				    "staging"
				  }
				}
				""");
	}

	/**
	 * {@code ActualCollaborators} already carries each permission in the
	 * config's own vocabulary, so this checks the string is written through
	 * unchanged rather than translated the way a client enum would be.
	 */
	@Test
	void collaboratorsAndTeamPermissionsUseTheGivenPermissionStringDirectly() {
		RepositoryState state = new CollectionsBuilder()
				.collaborators(
						new ActualCollaborators(
								Map.of("alice", "admin"),
								Map.of("platform", "push")
						)
				)
				.build();

		PklNode entry = RepositoryExporter.entry(state, List.of(), DEFAULTS);

		assertThat(PklWriter.write(entry)).isEqualTo("""
				name = "api"
				collaborators {
				  ["alice"] = "admin"
				}
				teamPermissions {
				  ["platform"] = "push"
				}
				""");
	}

	@Test
	void nullCollaboratorsIsGuardedNotDereferenced() {
		// CollectionsBuilder defaults collaborators to null, the way
		// RepositoryState.collaborators() is null when its group was not
		// read.
		RepositoryState state = new CollectionsBuilder().build();

		PklNode entry = RepositoryExporter.entry(state, List.of(), DEFAULTS);

		assertThat(PklWriter.write(entry)).isEqualTo("""
				name = "api"
				""");
	}

	/**
	 * Once {@code archived = true}, {@code RepositoryChecker.createDriftGroups}
	 * runs only {@code ArchivedDriftGroup} and skips every other group — branch
	 * protections included — so a value here would never be compared against
	 * this file again; exporting it would add a field nothing acts on.
	 */
	@Test
	void archivedRepositorySkipsEveryCollectionToo() {
		ActualRepository base = defaultRepository();
		ActualRepository archived = new ActualRepository(
				true,
				base.organizationOwned(),
				base.description(),
				base.homepage(),
				base.visibility(),
				base.defaultBranch(),
				base.topics(),
				base.hasIssues(),
				base.hasProjects(),
				base.hasWiki(),
				base.hasDiscussions(),
				base.hasPullRequests(),
				base.pullRequestCreationPolicy(),
				base.isTemplate(),
				base.allowForking(),
				base.webCommitSignoffRequired(),
				base.allowMergeCommit(),
				base.allowSquashMerge(),
				base.allowRebaseMerge(),
				base.allowAutoMerge(),
				base.allowUpdateBranch(),
				base.deleteBranchOnMerge(),
				base.squashMergeCommitTitle(),
				base.squashMergeCommitMessage(),
				base.mergeCommitTitle(),
				base.mergeCommitMessage()
		);
		RepositoryState notArchived = new CollectionsBuilder()
				.webhooks(
						List.of(
								new ActualWebhook(
										1L,
										"https://example.com/hook",
										"json",
										false,
										true,
										Set.of("push"),
										false,
										null
								)
						)
				)
				.build();
		RepositoryState state = new RepositoryState(
				notArchived.ref(),
				archived,
				notArchived.securityAndAnalysis(),
				notArchived.vulnerabilityAlerts(),
				notArchived.automatedSecurityFixes(),
				notArchived.immutableReleases(),
				notArchived.privateVulnerabilityReporting(),
				notArchived.codeScanningDefaultSetup(),
				notArchived.branchProtections(),
				notArchived.rulesets(),
				notArchived.actionSecrets(),
				notArchived.environments(),
				notArchived.environmentSecrets(),
				notArchived.workflowPermissions(),
				notArchived.pages(),
				notArchived.actionVariables(),
				notArchived.environmentVariables(),
				notArchived.webhooks(),
				notArchived.customPropertyValues(),
				notArchived.collaborators(),
				List.of(),
				notArchived.dependabotSecrets(),
				UnavailableFeatures.NONE,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				Map.of(),
				Set.of(),
				null,
				null,
				null
		);

		PklNode entry = RepositoryExporter.entry(state, List.of(), DEFAULTS);

		assertThat(PklWriter.write(entry)).isEqualTo(
				"""
						name = "api"
						archived = true
						// drifty compares only archived while a repository is archived: the settings
						// above are exported but not compared until it is unarchived, and its security
						// settings and collections are not exported at all
						"""
		);
	}

	/**
	 * {@code RepositoryChecker.fetchState} keeps reading branch protections,
	 * secrets, webhooks and the rest for an archived repository — only
	 * rulesets, pages and the security-flag endpoints stop — so a 403 on one of
	 * those groups is still real information about the token, even though
	 * {@code entry} renders none of the members it would normally sit beside.
	 * Dropping it here would be the same failure shape as an unreadable group
	 * silently reading as empty.
	 */
	@Test
	void anArchivedRepositoryStillRendersItsCollectedFailures() {
		ActualRepository base = defaultRepository();
		ActualRepository archived = new ActualRepository(
				true,
				base.organizationOwned(),
				base.description(),
				base.homepage(),
				base.visibility(),
				base.defaultBranch(),
				base.topics(),
				base.hasIssues(),
				base.hasProjects(),
				base.hasWiki(),
				base.hasDiscussions(),
				base.hasPullRequests(),
				base.pullRequestCreationPolicy(),
				base.isTemplate(),
				base.allowForking(),
				base.webCommitSignoffRequired(),
				base.allowMergeCommit(),
				base.allowSquashMerge(),
				base.allowRebaseMerge(),
				base.allowAutoMerge(),
				base.allowUpdateBranch(),
				base.deleteBranchOnMerge(),
				base.squashMergeCommitTitle(),
				base.squashMergeCommitMessage(),
				base.mergeCommitTitle(),
				base.mergeCommitMessage()
		);
		RepositoryState state = new CollectionsBuilder().build();
		state = new RepositoryState(
				state.ref(),
				archived,
				state.securityAndAnalysis(),
				state.vulnerabilityAlerts(),
				state.automatedSecurityFixes(),
				state.immutableReleases(),
				state.privateVulnerabilityReporting(),
				state.codeScanningDefaultSetup(),
				state.branchProtections(),
				state.rulesets(),
				state.actionSecrets(),
				state.environments(),
				state.environmentSecrets(),
				state.workflowPermissions(),
				state.pages(),
				state.actionVariables(),
				state.environmentVariables(),
				state.webhooks(),
				state.customPropertyValues(),
				state.collaborators(),
				List.of(),
				state.dependabotSecrets(),
				UnavailableFeatures.NONE,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				Map.of(),
				Set.of(),
				null,
				null,
				null
		);
		List<FetchFailures.Failure> failures = List.of(
				new FetchFailures.Failure(
						"webhooks",
						"HTTP 403 fetching webhooks"
				)
		);

		PklNode entry = RepositoryExporter.entry(state, failures, DEFAULTS);

		assertThat(PklWriter.write(entry)).isEqualTo(
				"""
						name = "api"
						// drifty could not export these groups in full; leaving them unmanaged is what
						// makes this file checkable as written. The reason for each is noted below;
						// drop a name once its reason no longer applies.
						managed {
						  groups {
						    "webhooks"
						  }
						}
						archived = true
						// drifty compares only archived while a repository is archived: the settings
						// above are exported but not compared until it is unarchived, and its security
						// settings and collections are not exported at all
						// webhooks: HTTP 403 fetching webhooks
						"""
		);
	}

	/** An untouched repository adds nothing, like in every other section. */
	@Test
	void theActionsPolicyOfAnUntouchedRepositoryIsNotWritten() {
		RepositoryState state = new CollectionsBuilder()
				.actionsPolicy(
						new ActualRepositoryActionsPermissions(
								true,
								AllowedActions.ALL,
								false,
								null
						),
						ForkPullRequestApproval.Policy.FIRST_TIME_CONTRIBUTORS,
						new ActualArtifactAndLogRetention(90, 400)
				)
				.build();

		assertThat(
				PklWriter.write(
						RepositoryExporter.entry(state, List.of(), DEFAULTS)
				)
		).isEqualTo("""
				name = "api"
				""");
	}

	@Test
	void anActionsPolicySomebodyChangedIsWrittenWhereItDiffers() {
		RepositoryState state = new CollectionsBuilder().actionsPolicy(
				new ActualRepositoryActionsPermissions(
						true,
						AllowedActions.LOCAL_ONLY,
						false,
						null
				),
				ForkPullRequestApproval.Policy.ALL_EXTERNAL_CONTRIBUTORS,
				new ActualArtifactAndLogRetention(30, 400)
		).build();

		assertThat(
				PklWriter.write(
						RepositoryExporter.entry(state, List.of(), DEFAULTS)
				)
		).isEqualTo("""
				name = "api"
				actionsPermissions {
				  allowedActions = "local_only"
				}
				forkPullRequestApproval = "all_external_contributors"
				artifactAndLogRetentionDays = 30
				""");
	}

	private static final ActualSelectedActions LIST = new ActualSelectedActions(
			true,
			false,
			List.of("docker/*", "acme/*")
	);

	private static final OrganizationValues ORGANIZATION = new OrganizationValues(
			false,
			new ActualOrgActionsPermissions(
					ActionsEnabledRepositories.SELECTED,
					AllowedActions.SELECTED,
					true,
					LIST
			),
			ForkPullRequestApproval.Policy.ALL_EXTERNAL_CONTRIBUTORS,
			new ActualArtifactAndLogRetention(30, 400),
			new ActualPrivateForkPullRequestWorkflows(true, false, false, true),
			null
	);

	/** Written down, it would undo a later change at the organization. */
	@Test
	void whatEqualsTheOrganizationsActionsPolicyIsNotWritten() {
		assertThat(
				exported(
						ORGANIZATION,
						new ActualRepositoryActionsPermissions(
								true,
								AllowedActions.SELECTED,
								true,
								new ActualSelectedActions(
										true,
										false,
										List.of("acme/*", "docker/*")
								)
						),
						ForkPullRequestApproval.Policy.ALL_EXTERNAL_CONTRIBUTORS,
						new ActualArtifactAndLogRetention(30, 90),
						ORGANIZATION.privateForkPullRequestWorkflows()
				)
		).isEqualTo("""
				name = "api"
				""");
	}

	/** GitHub's defaults too, which are the repository's own choice here. */
	@Test
	void whatDiffersFromTheOrganizationsActionsPolicyIsWritten() {
		assertThat(
				exported(
						ORGANIZATION,
						new ActualRepositoryActionsPermissions(
								true,
								AllowedActions.ALL,
								false,
								null
						),
						ForkPullRequestApproval.Policy.FIRST_TIME_CONTRIBUTORS,
						new ActualArtifactAndLogRetention(90, 90),
						new ActualPrivateForkPullRequestWorkflows(
								false,
								false,
								false,
								false
						)
				)
		).isEqualTo("""
				name = "api"
				actionsPermissions {
				  allowedActions = "all"
				  shaPinningRequired = false
				}
				forkPullRequestApproval = "first_time_contributors"
				artifactAndLogRetentionDays = 90
				privateForkPullRequestWorkflows {
				  runWorkflows = false
				}
				""");
	}

	/** Each right depends on the others, and GitHub's default may be looser. */
	@ParameterizedTest(name = "{0} {1} {2}")
	@CsvSource(
		{ "false, true, true", "true, false, true", "true, true, false",
				"false, false, false" }
	)
	void forkSettingsThatDifferAnywhereAreAllWritten(
			boolean writeTokens,
			boolean secrets,
			boolean approval
	) {
		var organization = new OrganizationValues(
				false,
				null,
				null,
				null,
				new ActualPrivateForkPullRequestWorkflows(
						true,
						true,
						true,
						true
				),
				null
		);

		assertThat(
				exported(
						organization,
						null,
						null,
						null,
						new ActualPrivateForkPullRequestWorkflows(
								true,
								writeTokens,
								secrets,
								approval
						)
				)
		).isEqualTo("""
				name = "api"
				privateForkPullRequestWorkflows {
				  runWorkflows = true
				  sendWriteTokens = %s
				  sendSecretsAndVariables = %s
				  requireApproval = %s
				}
				""".formatted(writeTokens, secrets, approval));
	}

	/** With the switch, without which the schema refuses the list. */
	@ParameterizedTest(name = "{0} {1} {2}")
	@CsvSource(
		{ "false, false, docker/*;acme/*", "true, true, docker/*;acme/*",
				"true, false, docker/*", "true, false, docker/*;acme/*;more/*" }
	)
	void anAllowListThatDiffersAnywhereIsWrittenWhole(
			boolean githubOwned,
			boolean verified,
			String patterns
	) {
		assertThat(
				exported(
						ORGANIZATION,
						new ActualRepositoryActionsPermissions(
								true,
								AllowedActions.SELECTED,
								true,
								new ActualSelectedActions(
										githubOwned,
										verified,
										List.of(patterns.split(";"))
								)
						),
						null,
						null,
						null
				)
		).contains("""
				actionsPermissions {
				  allowedActions = "selected"
				  selectedActions {
				    githubOwnedAllowed = %s
				    verifiedAllowed = %s
				    patternsAllowed = new Listing {
				""".formatted(githubOwned, verified))
				.doesNotContain("shaPinningRequired");
	}

	/** Equal gaps are not equal lists. */
	@Test
	void anAllowListGitHubDidNotAnswerInFullIsWritten() {
		var gap = new ActualSelectedActions(true, null, List.of("acme/*"));

		assertThat(
				exported(
						new OrganizationValues(
								false,
								new ActualOrgActionsPermissions(
										ActionsEnabledRepositories.ALL,
										AllowedActions.SELECTED,
										false,
										gap
								),
								null,
								null,
								null,
								null
						),
						new ActualRepositoryActionsPermissions(
								true,
								AllowedActions.SELECTED,
								false,
								gap
						),
						null,
						null,
						null
				)
		).contains("allowedActions = \"selected\"")
				.contains("githubOwnedAllowed = true");
	}

	/** GitHub does not report the rest of the policy then. */
	@Test
	void aRepositoryWithActionsOffIsNotHeldAgainstTheOrganization() {
		assertThat(
				exported(
						ORGANIZATION,
						new ActualRepositoryActionsPermissions(
								false,
								null,
								false,
								null
						),
						null,
						null,
						null
				)
		).isEqualTo("""
				name = "api"
				actionsPermissions {
				  enabled = false
				}
				""");
	}

	/** A public repository keeps nothing longer than 90 days. */
	@Test
	void aRetentionTheOrganizationsIsCappedToIsNotWritten() {
		var organization = new OrganizationValues(
				false,
				null,
				null,
				new ActualArtifactAndLogRetention(400, 400),
				null,
				null
		);

		assertThat(
				exported(
						organization,
						null,
						null,
						new ActualArtifactAndLogRetention(90, 90),
						null
				)
		).isEqualTo("""
				name = "api"
				""");
		assertThat(
				exported(
						organization,
						null,
						null,
						new ActualArtifactAndLogRetention(90, 400),
						null
				)
		).isEqualTo("""
				name = "api"
				artifactAndLogRetentionDays = 90
				""");
	}

	/** Left out, the schema's value would be compared and drift. */
	@Test
	void aSettingTheSchemaDeclaresIsNotLeftToTheOrganization(@TempDir Path dir)
			throws IOException {
		Path schema = dir.resolve("drifty.pkl");
		Files.writeString(
				schema,
				Files.readString(Path.of("config/drifty.pkl"))
						.replaceFirst(
								"(?s)(class Repository \\{.*?artifactAndLogRetentionDays: [^\n]*)",
								"$1 = 60"
						)
		);
		var state = new CollectionsBuilder()
				.actionsPolicy(
						null,
						null,
						new ActualArtifactAndLogRetention(30, 90)
				)
				.build();

		assertThat(
				PklWriter.write(
						RepositoryExporter.entry(
								state,
								List.of(),
								SchemaDefaults.of(schema.toString()),
								null,
								ORGANIZATION
						)
				)
		).contains("artifactAndLogRetentionDays = 30");
	}

	/** The list would be compared with the schema's, or the switch alone. */
	@ParameterizedTest
	@ValueSource(
			strings = { "allowedActions = \"all\"",
					"allowedActions = \"selected\"; selectedActions { githubOwnedAllowed = false; verifiedAllowed = true; patternsAllowed { \"x/*\" } }" }
	)
	void anAllowListIsWrittenWhereTheSchemaDeclaresOne(
			String declared,
			@TempDir Path dir
	) throws IOException {
		var state = new CollectionsBuilder()
				.actionsPolicy(
						new ActualRepositoryActionsPermissions(
								true,
								AllowedActions.SELECTED,
								true,
								LIST
						),
						null,
						null
				)
				.build();

		assertThat(
				exportedWithSchema(
						dir,
						"actionsPermissions: RepositoryActionsPermissions = new {",
						declared,
						state
				)
		).contains("selectedActions {").contains("githubOwnedAllowed = true");
	}

	@ParameterizedTest
	@CsvSource(
		{ "runWorkflows = false, runWorkflows = true",
				"runWorkflows = true; sendWriteTokens = true, sendWriteTokens = false",
				"runWorkflows = true; sendSecretsAndVariables = true, sendSecretsAndVariables = false",
				"requireApproval = false, requireApproval = true" }
	)
	void theForkSettingsAreWrittenWhereTheSchemaDeclaresOne(
			String declared,
			String written,
			@TempDir Path dir
	) throws IOException {
		var state = new CollectionsBuilder()
				.privateActions(
						null,
						ORGANIZATION.privateForkPullRequestWorkflows()
				)
				.build();

		assertThat(
				exportedWithSchema(
						dir,
						"privateForkPullRequestWorkflows: PrivateForkPullRequestWorkflows = new {",
						declared,
						state
				)
		).contains(written);
	}

	/** The first such field in the schema is the repository's. */
	private static String exportedWithSchema(
			Path dir,
			String field,
			String declared,
			RepositoryState state
	) throws IOException {
		String original = Files.readString(Path.of("config/drifty.pkl"));
		int at = original.indexOf(field) + field.length();
		Path schema = dir.resolve("drifty.pkl");
		Files.writeString(
				schema,
				original.substring(0, at) + declared + original.substring(at)
		);
		return PklWriter.write(
				RepositoryExporter.entry(
						state,
						List.of(),
						SchemaDefaults.of(schema.toString()),
						null,
						ORGANIZATION
				)
		);
	}

	private static String exported(
			OrganizationValues organization,
			ActualRepositoryActionsPermissions permissions,
			ForkPullRequestApproval.Policy approval,
			ActualArtifactAndLogRetention retention,
			ActualPrivateForkPullRequestWorkflows forks
	) {
		return PklWriter.write(
				RepositoryExporter.entry(
						new CollectionsBuilder()
								.actionsPolicy(permissions, approval, retention)
								.privateActions(null, forks)
								.build(),
						List.of(),
						DEFAULTS,
						null,
						organization
				)
		);
	}

	@Test
	void whatAPrivateRepositorySharesIsWrittenWhereItDiffers() {
		assertThat(
				exportedPrivateActions(
						ActionsAccessLevel.Level.NONE,
						new ActualPrivateForkPullRequestWorkflows(
								false,
								false,
								false,
								false
						)
				)
		).isEqualTo("""
				name = "api"
				""");
		assertThat(
				exportedPrivateActions(
						ActionsAccessLevel.Level.ORGANIZATION,
						new ActualPrivateForkPullRequestWorkflows(
								true,
								false,
								false,
								true
						)
				)
		).isEqualTo("""
				name = "api"
				actionsAccessLevel = "organization"
				privateForkPullRequestWorkflows {
				  runWorkflows = true
				  requireApproval = true
				}
				""");
	}

	/**
	 * Each is its own field, however alike the four are. The approval is always
	 * there, since --fix starts no workflows without it.
	 */
	@ParameterizedTest(name = "{0}")
	@CsvSource(
		{ "'sendWriteTokens = true', true, false, false",
				"'sendSecretsAndVariables = true', false, true, false",
				"'', false, false, true" }
	)
	void eachForkSettingIsWrittenUnderItsOwnName(
			String right,
			boolean writeTokens,
			boolean secrets,
			boolean approval
	) {
		assertThat(
				exportedPrivateActions(
						ActionsAccessLevel.Level.NONE,
						new ActualPrivateForkPullRequestWorkflows(
								true,
								writeTokens,
								secrets,
								approval
						)
				)
		).isEqualTo(
				"""
						name = "api"
						privateForkPullRequestWorkflows {
						  runWorkflows = true
						%s  requireApproval = %s
						}
						""".formatted(
						right.isEmpty() ? "" : "  " + right + "\n",
						approval
				)
		);
	}

	/** The schema refuses it, and it grants nothing. */
	@Test
	void whatForksGetWithoutWorkflowsIsNotWritten() {
		assertThat(
				exportedPrivateActions(
						ActionsAccessLevel.Level.NONE,
						new ActualPrivateForkPullRequestWorkflows(
								false,
								true,
								true,
								true
						)
				)
		).isEqualTo("""
				name = "api"
				""");
	}

	@Test
	void aCustomizedOidcClaimIsWrittenInItsOrder() {
		assertThat(
				write(
						new CollectionsBuilder().oidcSubjectClaim(
								new ActualOidcSubjectClaim(
										false,
										List.of("repo", "context", "actor"),
										false
								)
						)
				)
		).isEqualTo("""
				name = "api"
				oidcSubjectClaim {
				  useDefault = false
				  includeClaimKeys = new Listing {
				    "repo"
				    "context"
				    "actor"
				  }
				  useImmutableSubject = false
				}
				""");
	}

	/** Which default form applies depends on the repository's age. */
	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	void aDefaultOidcClaimIsNotWritten(boolean immutable) {
		assertThat(
				write(
						new CollectionsBuilder().oidcSubjectClaim(
								new ActualOidcSubjectClaim(
										true,
										null,
										immutable
								)
						)
				)
		).isEqualTo("""
				name = "api"
				""");
	}

	@ParameterizedTest
	@CsvSource(
		{ "7, 10, ''", "30, 10, '  retentionDays = 30\n'",
				"7, 20, '  maxSizeGb = 20\n'" }
	)
	void anActionsCacheIsWrittenWhereItDiffers(
			long days,
			long gigabytes,
			String written
	) {
		assertThat(
				write(
						new CollectionsBuilder().actionsCache(
								new ActualActionsCache(days, gigabytes, null)
						)
				)
		).isEqualTo(
				"name = \"api\"\n" + (written.isEmpty() ? ""
						: "actionsCache {\n" + written + "}\n")
		);
	}

	/** GitHub does not say what applies, and nobody can change it. */
	@Test
	void anActionsCacheGitHubDoesNotOfferIsNotWritten() {
		assertThat(
				write(
						new CollectionsBuilder().actionsCache(
								new ActualActionsCache(
										null,
										null,
										"payment method"
								)
						)
				)
		).isEqualTo("""
				name = "api"
				""");
	}

	@Test
	void aPullRequestLimitIsWrittenWhole() {
		assertThat(
				exportedPullRequestLimit(
						new ActualPullRequestLimit.Cap(true, 5, false),
						"monalisa",
						"hubot"
				)
		).isEqualTo("""
				name = "api"
				pullRequestLimit {
				  enabled = true
				  maxOpenPullRequests = 5
				  includeDrafts = false
				  bypassUsers = new Listing {
				    "hubot"
				    "monalisa"
				  }
				}
				""");
	}

	/** GitHub states a number for a limit that is off, which limits nobody. */
	@Test
	void aPullRequestLimitThatIsOffIsNotWritten() {
		assertThat(
				exportedPullRequestLimit(
						new ActualPullRequestLimit.Cap(false, 1, false)
				)
		).isEqualTo("""
				name = "api"
				""");
	}

	/** A repository in an organization that has a limit of its own. */
	@Test
	void whatDiffersFromTheOrganizationsPullRequestLimitIsWritten() {
		var organization = new ActualPullRequestLimit.Cap(true, 5, false);

		assertThat(
				exportedPullRequestLimit(
						new ActualPullRequestLimit.Cap(true, 5, true),
						organization
				)
		).contains("enabled = true", "includeDrafts = true");
		assertThat(
				exportedPullRequestLimit(
						new ActualPullRequestLimit.Cap(false, 5, false),
						organization
				)
		).isEqualTo("""
				name = "api"
				pullRequestLimit {
				  enabled = false
				}
				""");
		assertThat(exportedPullRequestLimit(organization, organization))
				.isEqualTo("""
						name = "api"
						""");
	}

	private static String exportedPullRequestLimit(
			ActualPullRequestLimit.Cap cap,
			ActualPullRequestLimit.Cap organization
	) {
		return PklWriter
				.write(
						RepositoryExporter.entry(
								new CollectionsBuilder()
										.pullRequestLimit(
												new ActualPullRequestLimit(
														cap,
														List.of()
												)
										)
										.build(),
								List.of(),
								DEFAULTS,
								Reading.of(organization),
								OrganizationValues.NONE
						)
				);
	}

	private static String exportedPullRequestLimit(
			ActualPullRequestLimit.Cap cap,
			String... bypassUsers
	) {
		return write(
				new CollectionsBuilder().pullRequestLimit(
						new ActualPullRequestLimit(cap, List.of(bypassUsers))
				)
		);
	}

	/** Who added a key, and when it was last used, stays on GitHub. */
	@Test
	void deployKeysAreWrittenSortedAndWithoutTheirHistory() {
		assertThat(
				write(
						new CollectionsBuilder().deployKeys(
								List.of(
										deployKey(
												1,
												"ci",
												"ssh-rsa AAAA",
												true
										),
										deployKey(
												2,
												"backup",
												"ssh-ed25519 AAAA",
												false
										)
								)
						)
				)
		).isEqualTo("""
				name = "api"
				deployKeys {
				  new {
				    title = "backup"
				    key = "ssh-ed25519 AAAA"
				    readOnly = false
				  }
				  new {
				    title = "ci"
				    key = "ssh-rsa AAAA"
				  }
				}
				""");
	}

	/** Who may open issues is no field where nobody restricted it. */
	@Test
	void onlyARestrictedIssueCreationPolicyIsWritten() {
		assertThat(write(new CollectionsBuilder().issueCreationPolicy("all")))
				.isEqualTo("""
						name = "api"
						""");
		assertThat(
				write(
						new CollectionsBuilder()
								.issueCreationPolicy("collaborators_only")
				)
		).isEqualTo("""
				name = "api"
				issueCreationPolicy = "collaborators_only"
				""");
	}

	@Test
	void onlyASponsorButtonThatIsShownIsWritten() {
		assertThat(write(new CollectionsBuilder().sponsorships(false)))
				.isEqualTo("""
						name = "api"
						""");
		assertThat(write(new CollectionsBuilder().sponsorships(true)))
				.isEqualTo("""
						name = "api"
						hasSponsorships = true
						""");
	}

	/** The schema would refuse it, and the file would not evaluate. */
	@Test
	void aSettingTheSchemaDeclaresIsWrittenWhereGitHubDiffers(@TempDir Path dir)
			throws IOException {
		Path schema = Files.writeString(
				dir.resolve("drifty.pkl"),
				Files.readString(Path.of("config/drifty.pkl"))
						.replace(
								"hasSponsorships: Boolean?",
								"hasSponsorships: Boolean? = true"
						)
						.replace(
								"issueCreationPolicy: IssueCreationPolicy?",
								"issueCreationPolicy: IssueCreationPolicy? = \"collaborators_only\""
						)
		);
		SchemaDefaults declaring = SchemaDefaults.of(schema.toString());

		assertThat(
				PklWriter.write(
						RepositoryExporter.entry(
								new CollectionsBuilder()
										.issueCreationPolicy("all")
										.sponsorships(false)
										.build(),
								List.of(),
								declaring
						)
				)
		).contains("issueCreationPolicy = \"all\"", "hasSponsorships = false");
		assertThat(
				PklWriter.write(
						RepositoryExporter.entry(
								new CollectionsBuilder()
										.issueCreationPolicy(
												"collaborators_only"
										)
										.sponsorships(true)
										.build(),
								List.of(),
								declaring
						)
				)
		).doesNotContain("issueCreationPolicy", "hasSponsorships");
	}

	/** Writing none would make every later check ask for them. */
	@Test
	void aRepositoryWithoutDeployKeysDeclaresNone() {
		assertThat(write(new CollectionsBuilder().deployKeys(List.of())))
				.isEqualTo("""
						name = "api"
						""");
	}

	@Test
	void vulnerabilityAlertsAreWrittenWhereTheyAreOn() {
		assertThat(write(new CollectionsBuilder().vulnerabilityAlerts(true)))
				.isEqualTo("""
						name = "api"
						vulnerabilityAlerts = true
						""");
		assertThat(write(new CollectionsBuilder().vulnerabilityAlerts(false)))
				.isEqualTo("""
						name = "api"
						""");
	}

	/** Unwritten, the field would mean that schema's default. */
	@Test
	void vulnerabilityAlertsThatAreOffAreWrittenAgainstASchemaThatWantsThem(
			@TempDir Path dir
	) throws Exception {
		Path schema = Files.writeString(
				dir.resolve("schema.pkl"),
				Files.readString(Path.of("config/drifty.pkl"))
						.replace(
								"vulnerabilityAlerts: Boolean?",
								"vulnerabilityAlerts: Boolean = true"
						)
		);

		assertThat(
				PklWriter.write(
						RepositoryExporter.entry(
								new CollectionsBuilder()
										.vulnerabilityAlerts(false)
										.build(),
								List.of(),
								SchemaDefaults.of(schema.toString())
						)
				)
		).isEqualTo("""
				name = "api"
				vulnerabilityAlerts = false
				""");
	}

	@Test
	void vulnerabilityAlertsThatCouldNotBeReadAreOnlyNoted() {
		assertThat(
				PklWriter.write(
						RepositoryExporter.entry(
								new CollectionsBuilder()
										.vulnerabilityAlerts(null)
										.build(),
								List.of(
										new FetchFailures.Failure(
												"vulnerability_alerts",
												"the token cannot read it"
										)
								),
								DEFAULTS
						)
				)
		).isEqualTo("""
				name = "api"
				// vulnerability_alerts: the token cannot read it
				""");
	}

	@Test
	void deployKeysThatCouldNotBeReadAreOnlyNoted() {
		assertThat(
				PklWriter.write(
						RepositoryExporter.entry(
								new CollectionsBuilder().build(),
								List.of(
										new FetchFailures.Failure(
												"deploy_keys",
												"HTTP 404 for deploy keys on acme/api"
										)
								),
								DEFAULTS
						)
				)
		).isEqualTo("""
				name = "api"
				// deploy_keys: HTTP 404 for deploy keys on acme/api
				""");
	}

	/** The file declares them, so a check would report every one. */
	@Test
	void deployKeysThatAreSwitchedOffAreWrittenAndLeftUnmanaged() {
		assertThat(
				PklWriter.write(
						RepositoryExporter.entry(
								new CollectionsBuilder()
										.deployKeys(
												List.of(
														deployKey(
																1,
																"ci",
																"ssh-rsa AAAA",
																true
														)
												)
										)
										.build(),
								List.of(
										new FetchFailures.Failure(
												"deploy_keys",
												"disabled",
												true
										)
								),
								DEFAULTS
						)
				)
		).isEqualTo(
				"""
						name = "api"
						// drifty could not export these groups in full; leaving them unmanaged is what
						// makes this file checkable as written. The reason for each is noted below;
						// drop a name once its reason no longer applies.
						managed {
						  groups {
						    "deploy_keys"
						  }
						}
						deployKeys {
						  new {
						    title = "ci"
						    key = "ssh-rsa AAAA"
						  }
						}
						// deploy_keys: disabled
						"""
		);
	}

	private static ActualDeployKey deployKey(
			long id,
			String title,
			String key,
			boolean readOnly
	) {
		return new ActualDeployKey(
				id,
				title,
				SshPublicKey.parse(key),
				readOnly,
				false,
				"2021-10-15T06:29:16Z",
				"octocat",
				"2026-12-10T13:49:54Z"
		);
	}

	@Test
	void whatSomebodyChangedAboutCopilotsReviewsIsWritten() {
		assertThat(exportedCopilotCodeReview("lite", "low_and_medium", false))
				.isEqualTo("""
						name = "api"
						copilotCodeReview {
						  reviewEffort = "lite"
						  severityFilter = "low_and_medium"
						  customInstructions = false
						  mcp = false
						  publicRepositorySearch = false
						}
						""");
	}

	@Test
	void untouchedCopilotReviewsAreNotWritten() {
		assertThat(exportedCopilotCodeReview("inherit", "no_filter", true))
				.isEqualTo("""
						name = "api"
						""");
	}

	/** Null is what the reader makes of one, as the schema would refuse it. */
	@Test
	void aSeverityFilterDriftyDoesNotKnowIsNotWritten() {
		assertThat(exportedCopilotCodeReview("lite", null, true)).isEqualTo("""
				name = "api"
				copilotCodeReview {
				  reviewEffort = "lite"
				}
				""");
	}

	private static String exportedCopilotCodeReview(
			String effort,
			String filter,
			boolean toggles
	) {
		return write(
				new CollectionsBuilder().copilotCodeReview(
						new ActualCopilotCodeReview(
								effort,
								List.of("lite"),
								filter,
								toggles,
								toggles,
								toggles
						)
				)
		);
	}

	@Test
	void codeQualityThatIsOnIsWritten() {
		assertThat(
				exportedCodeQuality(
						"configured",
						"labeled",
						"quality",
						"on_push"
				)
		).isEqualTo("""
				name = "api"
				codeQuality {
				  enabled = true
				  runnerType = "labeled"
				  runnerLabel = "quality"
				  aiFindings = "on_push"
				}
				""");
	}

	/** Nor a value the reader left out. */
	@ParameterizedTest
	@CsvSource({ "standard, disabled", "," })
	void codeQualityAsGitHubSetsItUpIsWrittenAsOn(
			String runnerType,
			String aiFindings
	) {
		assertThat(
				exportedCodeQuality("configured", runnerType, null, aiFindings)
		).isEqualTo("""
				name = "api"
				codeQuality {
				  enabled = true
				}
				""");
	}

	@Test
	void codeQualityThatIsNotOnIsNotWritten() {
		assertThat(
				exportedCodeQuality(
						"not-configured",
						"labeled",
						"quality",
						"on_push"
				)
		).isEqualTo("""
				name = "api"
				""");
	}

	private static String exportedCodeQuality(
			String state,
			String runnerType,
			String runnerLabel,
			String aiFindings
	) {
		return write(
				new CollectionsBuilder().codeQuality(
						new ActualCodeQuality(
								state,
								runnerType,
								runnerLabel,
								aiFindings,
								null
						)
				)
		);
	}

	private static String exportedPrivateActions(
			ActionsAccessLevel.Level access,
			ActualPrivateForkPullRequestWorkflows forks
	) {
		RepositoryState state = new CollectionsBuilder()
				.privateActions(access, forks)
				.build();
		return PklWriter
				.write(RepositoryExporter.entry(state, List.of(), DEFAULTS));
	}

	/**
	 * An untouched repository has no list, so there is nothing for its fields
	 * to equal, and one left out would read as not compared.
	 */
	@Test
	void anAllowListIsWrittenWhole() {
		assertThat(exportedAllowList(List.of())).isEqualTo("""
				name = "api"
				actionsPermissions {
				  allowedActions = "selected"
				  shaPinningRequired = true
				  selectedActions {
				    githubOwnedAllowed = true
				    verifiedAllowed = false
				    patternsAllowed = new Listing {}
				  }
				}
				""");
		assertThat(exportedAllowList(List.of("octo/action@*", "acme/*")))
				.isEqualTo("""
						name = "api"
						actionsPermissions {
						  allowedActions = "selected"
						  shaPinningRequired = true
						  selectedActions {
						    githubOwnedAllowed = true
						    verifiedAllowed = false
						    patternsAllowed = new Listing {
						      "acme/*"
						      "octo/action@*"
						    }
						  }
						}
						""");
	}

	private static String exportedAllowList(List<String> patterns) {
		RepositoryState state = new CollectionsBuilder()
				.actionsPolicy(
						new ActualRepositoryActionsPermissions(
								true,
								AllowedActions.SELECTED,
								true,
								new ActualSelectedActions(true, false, patterns)
						),
						null,
						null
				)
				.build();
		return PklWriter
				.write(RepositoryExporter.entry(state, List.of(), DEFAULTS));
	}

	/** What GitHub leaves out of an answer is not in the file either. */
	@Test
	void aRepositoryWithActionsOffExportsOnlyThat() {
		RepositoryState state = new CollectionsBuilder().actionsPolicy(
				new ActualRepositoryActionsPermissions(false, null, null, null),
				null,
				null
		).build();

		assertThat(
				PklWriter.write(
						RepositoryExporter.entry(state, List.of(), DEFAULTS)
				)
		).isEqualTo("""
				name = "api"
				actionsPermissions {
				  enabled = false
				}
				""");
	}

}
