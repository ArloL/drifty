package io.github.arlol.githubcheck.export;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import io.github.arlol.githubcheck.ConfigSpelling;
import io.github.arlol.githubcheck.FetchFailures;
import io.github.arlol.githubcheck.OptInReads;
import io.github.arlol.githubcheck.RepositoryState;
import io.github.arlol.githubcheck.actual.ActualActionsPolicy;
import io.github.arlol.githubcheck.actual.ActualAutolink;
import io.github.arlol.githubcheck.actual.ActualCodeQuality;
import io.github.arlol.githubcheck.actual.ActualCodeScanningDefaultSetupOptions;
import io.github.arlol.githubcheck.actual.ActualCollaborators;
import io.github.arlol.githubcheck.actual.ActualCopilotCodeReview;
import io.github.arlol.githubcheck.actual.ActualCustomPropertyValue;
import io.github.arlol.githubcheck.actual.ActualDependabotRunner;
import io.github.arlol.githubcheck.actual.ActualDeployKey;
import io.github.arlol.githubcheck.actual.ActualLabel;
import io.github.arlol.githubcheck.actual.ActualOidcSubjectClaim;
import io.github.arlol.githubcheck.actual.ActualOrgActionsPermissions;
import io.github.arlol.githubcheck.actual.ActualPrivateForkPullRequestWorkflows;
import io.github.arlol.githubcheck.actual.ActualPullRequestLimit;
import io.github.arlol.githubcheck.actual.ActualRepository;
import io.github.arlol.githubcheck.actual.ActualRepositoryActionsPermissions;
import io.github.arlol.githubcheck.actual.ActualSelectedActions;
import io.github.arlol.githubcheck.actual.ActualRuleset;
import io.github.arlol.githubcheck.actual.ActualSecret;
import io.github.arlol.githubcheck.actual.ActualSecurityAndAnalysis;
import io.github.arlol.githubcheck.actual.ActualSecurityAndAnalysis.BypassReviewer;
import io.github.arlol.githubcheck.actual.ActualVariable;
import io.github.arlol.githubcheck.actual.ActualWebhook;
import io.github.arlol.githubcheck.actual.ActualWorkflow;
import io.github.arlol.githubcheck.actual.ActualWorkflowPermissions;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.AllowedActions;
import io.github.arlol.githubcheck.client.WorkflowState;
import io.github.arlol.githubcheck.client.RepositoryVisibility;
import io.github.arlol.githubcheck.drift.SecuritySwitch;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * One repository's own settings, as a {@code new { … }} element of the
 * {@code repositories} listing.
 * <p>
 * {@code visibility} carries both a field and a note, for the reason
 * {@code OrganizationExporter}'s nine check-only settings do: {@code
 * RepoSettingsDriftGroup} compares it but never writes it, so leaving out the
 * field would carry the schema's default forever while GitHub carries the real
 * value — a config that started at zero drift would drift on the very next run,
 * with no {@code --fix} able to clear it. The field closes that gap; the note
 * tells a developer drifty will never act on it.
 * <p>
 * {@code allowForking} is exported only when
 * {@link ActualRepository#organizationOwned()}: GitHub lets nobody else change
 * it, and {@code RepoSettingsDriftGroup} never writes it elsewhere.
 * <p>
 * An archived repository skips the whole security block below
 * {@code mergeCommitMessage} in favour of one note. The settings with a request
 * of their own (immutable releases, private vulnerability reporting, code
 * scanning default setup) read false, and the vulnerability alerts null,
 * because {@code RepositoryStateReader} does not fetch them for an archived
 * repository at all. Its {@code security_and_analysis} toggles and workflow
 * permissions, by contrast, are fetched regardless of archived state; they are
 * folded into the same guard because once a config sets
 * {@code archived = true}, {@code RepositoryChecker.createDriftGroups} runs
 * only {@code ArchivedDriftGroup} and skips every other group, so none of these
 * settings would ever be compared against this file again — exporting them
 * would add fields nothing acts on.
 * <p>
 * The repository's own settings above that block are exported all the same,
 * which is what {@code ARCHIVED_NOTE} says: they come out of the repository
 * details response every export reads anyway, so none of them is stale or
 * absent, and they are the values the config would hold the day someone
 * unarchives the repository. Leaving them out would hand {@code defaultBranch},
 * {@code hasIssues} and the rest the schema's defaults instead — a repository
 * archived on {@code master} would come back wanting {@code main}, and
 * {@code --fix} would rename its branch on the first run after
 * {@code archived = false}. The security block cannot follow them: some of it
 * is never asked of GitHub, so exporting it would write down values that were
 * never read. Unarchiving does therefore leave those settings on the schema's
 * defaults — the cost of not writing a value drifty does not have.
 * <p>
 * {@code failures} is rendered whether or not those members are, and is
 * normally empty here now: because an archived repository renders none of those
 * sections, {@code ExportRunner} narrows what it asks
 * {@code RepositoryChecker.fetchState} for to
 * {@code RepositoryChecker.ARCHIVED_ONLY}, so no group's request is sent and
 * none can fail. It used to send all eight of them and render each 403 as a
 * bare note beside a member that was never written. This method still renders
 * what it is handed — dropping it would make a caller that does read a group
 * lose the failure silently, which is the shape of issue #136 — so the archived
 * branch keeps both the notes and the {@code managed} block they feed through
 * {@link AccountExporter#addUnmanagedGroups}.
 */
public final class RepositoryExporter {

	private static final String VISIBILITY_NOT_WRITABLE = "drifty reports it but never changes it: public to private breaks forks, private to public exposes code";

	private static final String ARCHIVED_NOTE = "drifty compares only archived while a repository is archived: the settings above are exported but not compared until it is unarchived, and its security settings and collections are not exported at all";

	private static final String UNGUARDED_NOTE = "GitHub lets pull_request_target start workflows here that no active policy covers";

	private static final String MAYBE_THE_ORGANIZATIONS = "this may be the organization's limit, which GitHub shows here as well and which could not be read there";

	private static final String SECRET_VALUES_NOTE = "secret values are never returned by GitHub; supply them through DRIFTY_GITHUB_SECRETS";

	/**
	 * How Copilot reviews a repository nobody configured, as GitHub answered on
	 * 2026-12-26 for one repository of a person and one of an organization.
	 * "Configuring code review by GitHub Copilot" calls no filter and the
	 * public search the defaults too.
	 */
	private static final Drifty.CopilotReviewSeverityFilter UNTOUCHED_SEVERITY_FILTER = Drifty.CopilotReviewSeverityFilter.NO_FILTER;
	/** Custom instructions, MCP servers and the public search. */
	private static final boolean UNTOUCHED_REVIEW_TOGGLES = true;

	private RepositoryExporter() {
	}

	/**
	 * @param failures the groups this repository's own fetch could not read —
	 *                 see {@code RepositoryChecker.fetchFailures()}. Rendered
	 *                 as a note where that group's section would otherwise sit,
	 *                 the same way {@link AccountExporter} places an
	 *                 organization's. Without it, a 403 on one group reads
	 *                 identically to that group being empty — the case
	 *                 {@code branchProtections}, {@code rulesets} and
	 *                 {@code webhooks} being empty already makes {@code --fix}
	 *                 delete on a later run.
	 */
	public static PklNode entry(
			RepositoryState state,
			List<FetchFailures.Failure> failures,
			SchemaDefaults defaults
	) {
		return entry(state, failures, defaults, null, OrganizationValues.NONE);
	}

	/**
	 * @param organizationLimit  the limit on pull requests of the organization
	 *                           that owns the repository, null for a personal
	 *                           account
	 * @param organizationValues what the organization hands its repositories
	 */
	public static PklNode entry(
			RepositoryState state,
			List<FetchFailures.Failure> failures,
			SchemaDefaults defaults,
			@Nullable Reading<ActualPullRequestLimit.Cap> organizationLimit,
			OrganizationValues organizationValues
	) {
		ActualRepository actual = state.repository();
		Drifty.Repository base = defaults.repository();

		var members = new ArrayList<PklNode.Member>();
		members.add(Fields.required("name", state.name()).orElseThrow());
		// Right after `name`, as the schema orders Repository's fields.
		AccountExporter.addUnmanagedGroups(
				members,
				failures.stream().filter(leftUnmanaged(defaults)).toList()
		);
		members.addAll(
				repositoryMembers(
						actual,
						base,
						organizationValues.signoffRequired()
				)
		);
		if (actual.archived()) {
			members.add(Fields.note(ARCHIVED_NOTE));
			// Bare notes rather than positioned beside the member they
			// describe, since that member is not rendered here at all. See the
			// class comment for why this is normally empty.
			for (FetchFailures.Failure failure : failures) {
				members.add(
						Fields.note(failure.group() + ": " + failure.reason())
				);
			}
		} else {
			AccountExporter.addFailureNote(
					members,
					failures,
					Drifty.GroupName.REPO_SETTINGS
			);
			members.addAll(
					securityMembers(
							state,
							defaults,
							failures,
							organizationLimit,
							organizationValues
					)
			);
			members.addAll(collectionMembers(state, defaults, failures));
		}
		return new PklNode.Obj(members);
	}

	/**
	 * Which failures leave their group unmanaged in the file. Not those of a
	 * group compared only when declared: a check of the file does not read it,
	 * and once somebody declares the setting, the exclusion would keep drifty
	 * from ever comparing it. Unless the schema itself declares it, or a check
	 * of the part that was read would find drift.
	 */
	public static Predicate<FetchFailures.Failure> leftUnmanaged(
			SchemaDefaults defaults
	) {
		var unread = OptInReads.ALL.groups();
		unread.removeAll(OptInReads.declaredBy(defaults.repository()).groups());
		Set<String> names = unread.stream()
				.map(Drifty.GroupName::toString)
				.collect(Collectors.toSet());
		return failure -> failure.partly() || !names.contains(failure.group());
	}

	private static List<PklNode.Member> repositoryMembers(
			ActualRepository actual,
			Drifty.Repository base,
			boolean signoffRequired
	) {
		String visibility = ConfigSpelling.of(actual.visibility());
		return Fields.members(
				Fields.field("archived", actual.archived(), base.archived),
				Fields.field(
						"description",
						actual.description(),
						base.description
				),
				Fields.field(
						"homepageUrl",
						actual.homepage(),
						base.homepageUrl
				),
				Fields.field(
						"visibility",
						visibility,
						base.visibility.toString()
				),
				Fields.note(
						"visibility is " + visibility + " on GitHub; "
								+ VISIBILITY_NOT_WRITABLE,
						visibility,
						base.visibility.toString()
				),
				Fields.field(
						"defaultBranch",
						actual.defaultBranch(),
						base.defaultBranch
				),
				Fields.strings("topics", actual.topics(), base.topics),
				Fields.field("hasIssues", actual.hasIssues(), base.hasIssues),
				Fields.field(
						"hasProjects",
						actual.hasProjects(),
						base.hasProjects
				),
				Fields.field("hasWiki", actual.hasWiki(), base.hasWiki),
				Fields.field(
						"hasDiscussions",
						actual.hasDiscussions(),
						base.hasDiscussions
				),
				actual.hasPullRequests() == null ? Optional.empty()
						: Fields.field(
								"hasPullRequests",
								actual.hasPullRequests(),
								Boolean.valueOf(base.hasPullRequests)
						),
				actual.pullRequestCreationPolicy() == null ? Optional.empty()
						: Fields.field(
								"pullRequestCreationPolicy",
								actual.pullRequestCreationPolicy(),
								Objects.requireNonNullElse(
										base.pullRequestCreationPolicy,
										Drifty.PullRequestCreationPolicy.ALL
								).toString()
						),
				Fields.field(
						"isTemplate",
						actual.isTemplate(),
						base.isTemplate
				),
				actual.organizationOwned() ? Fields.whenOff(
						"allowForking",
						actual.allowForking(),
						base.allowForking
				) : Optional.empty(),
				signoffRequired && actual.webCommitSignoffRequired()
						? Optional.empty()
						: Fields.field(
								"webCommitSignoffRequired",
								actual.webCommitSignoffRequired(),
								base.webCommitSignoffRequired
						),
				whereShown(
						"allowMergeCommit",
						actual.allowMergeCommit(),
						base.allowMergeCommit
				),
				whereShown(
						"allowSquashMerge",
						actual.allowSquashMerge(),
						base.allowSquashMerge
				),
				whereShown(
						"allowRebaseMerge",
						actual.allowRebaseMerge(),
						base.allowRebaseMerge
				),
				whereShown(
						"allowAutoMerge",
						actual.allowAutoMerge(),
						base.allowAutoMerge
				),
				whereShown(
						"allowUpdateBranch",
						actual.allowUpdateBranch(),
						base.allowUpdateBranch
				),
				whereShown(
						"deleteBranchOnMerge",
						actual.deleteBranchOnMerge(),
						base.deleteBranchOnMerge
				),
				actual.squashMergeCommitTitle() == null ? Optional.empty()
						: Fields.field(
								"squashMergeCommitTitle",
								actual.squashMergeCommitTitle(),
								base.squashMergeCommitTitle.toString()
						),
				actual.squashMergeCommitMessage() == null ? Optional.empty()
						: Fields.field(
								"squashMergeCommitMessage",
								actual.squashMergeCommitMessage(),
								base.squashMergeCommitMessage.toString()
						),
				actual.mergeCommitTitle() == null ? Optional.empty()
						: Fields.field(
								"mergeCommitTitle",
								actual.mergeCommitTitle(),
								base.mergeCommitTitle.toString()
						),
				actual.mergeCommitMessage() == null ? Optional.empty()
						: Fields.field(
								"mergeCommitMessage",
								actual.mergeCommitMessage(),
								base.mergeCommitMessage.toString()
						)
		);
	}

	private static Optional<PklNode.Member> whereShown(
			String name,
			@Nullable Boolean actual,
			boolean defaultValue
	) {
		return actual == null ? Optional.empty()
				: Fields.field(name, actual.booleanValue(), defaultValue);
	}

	/**
	 * Only called for a repository that is not archived; see the class comment
	 * for why an archived one skips this entirely.
	 * <p>
	 * The five booleans up front are each their own endpoint and their own
	 * {@code GroupName}, unlike the {@code secretScanning*}/{@code
	 * advancedSecurity} block below them, which rides along on the repository
	 * details response {@code RepositoryChecker.fetchState} always fetches — so
	 * only the five get a failure note of their own; the rest cannot fail
	 * independently of the repository details read that
	 * {@code RepositoryExporter} is never called without.
	 */
	private static List<PklNode.Member> securityMembers(
			RepositoryState state,
			SchemaDefaults defaults,
			List<FetchFailures.Failure> failures,
			@Nullable Reading<ActualPullRequestLimit.Cap> organizationLimit,
			OrganizationValues organizationValues
	) {
		Drifty.Repository base = defaults.repository();
		ActualSecurityAndAnalysis sa = state.securityAndAnalysis();
		var members = new ArrayList<PklNode.Member>();
		Fields.whenOn(
				"vulnerabilityAlerts",
				organizationValues.own(SecuritySwitch.DEPENDABOT_ALERTS, state),
				base.vulnerabilityAlerts
		).ifPresent(members::add);
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.VULNERABILITY_ALERTS
		);
		Fields.whenOn(
				"automatedSecurityFixes",
				organizationValues
						.own(SecuritySwitch.DEPENDABOT_SECURITY_UPDATES, state),
				base.automatedSecurityFixes
		).ifPresent(members::add);
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.AUTOMATED_SECURITY_FIXES
		);
		// Enforced, the value is the organization's and not the repository's.
		Fields.whenOn(
				"immutableReleases",
				state.unavailable().immutableReleasesOff() == null
						? state.immutableReleases()
						: null,
				base.immutableReleases
		).ifPresent(members::add);
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.IMMUTABLE_RELEASES
		);
		Fields.whenOn(
				"privateVulnerabilityReporting",
				organizationValues.own(
						SecuritySwitch.PRIVATE_VULNERABILITY_REPORTING,
						state
				),
				base.privateVulnerabilityReporting
		).ifPresent(members::add);
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.PRIVATE_VULNERABILITY_REPORTING
		);
		Fields.whenOn(
				"codeScanningDefaultSetup",
				organizationValues
						.own(SecuritySwitch.CODE_SCANNING_DEFAULT_SETUP, state),
				base.codeScanningDefaultSetup
		).ifPresent(members::add);
		var codeScanning = state.codeScanningDefaultSetupOptions();
		if (codeScanning != null) {
			Fields.nested(
					"codeScanningDefaultSetupOptions",
					codeScanningMembers(
							codeScanning,
							base.codeScanningDefaultSetupOptions
					)
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.CODE_SCANNING_DEFAULT_SETUP
		);
		members.addAll(
				Fields.members(
						Fields.whenOff(
								"secretScanning",
								organizationValues.own(
										SecuritySwitch.SECRET_SCANNING,
										state
								),
								organizationValues.unset(
										SecuritySwitch.SECRET_SCANNING,
										state,
										base.secretScanning
								)
						),
						Fields.whenOff(
								"secretScanningPushProtection",
								organizationValues.own(
										SecuritySwitch.SECRET_SCANNING_PUSH_PROTECTION,
										state
								),
								organizationValues.unset(
										SecuritySwitch.SECRET_SCANNING_PUSH_PROTECTION,
										state,
										base.secretScanningPushProtection
								)
						),
						Fields.whenOn(
								"secretScanningValidityChecks",
								organizationValues.own(
										SecuritySwitch.SECRET_SCANNING_VALIDITY_CHECKS,
										state
								),
								base.secretScanningValidityChecks
						),
						Fields.whenOn(
								"secretScanningNonProviderPatterns",
								organizationValues.own(
										SecuritySwitch.SECRET_SCANNING_NON_PROVIDER_PATTERNS,
										state
								),
								base.secretScanningNonProviderPatterns
						),
						Fields.whenOn(
								"advancedSecurity",
								organizationValues.own(
										SecuritySwitch.ADVANCED_SECURITY,
										state
								),
								base.advancedSecurity
						),
						Fields.field(
								"codeSecurity",
								sa.codeSecurity(),
								sa.codeSecurity() == null ? null
										: base.codeSecurity
						),
						Fields.whenOn(
								"secretScanningAiDetection",
								sa.secretScanningAiDetection(),
								base.secretScanningAiDetection
						),
						Fields.whenOn(
								"secretScanningDelegatedAlertDismissal",
								organizationValues.own(
										SecuritySwitch.SECRET_SCANNING_DELEGATED_ALERT_DISMISSAL,
										state
								),
								base.secretScanningDelegatedAlertDismissal
						),
						Fields.whenOn(
								"secretScanningDelegatedBypass",
								organizationValues.own(
										SecuritySwitch.SECRET_SCANNING_DELEGATED_BYPASS,
										state
								),
								base.secretScanningDelegatedBypass
						)
				)
		);
		Fields.objects(
				"secretScanningDelegatedBypassReviewers",
				bypassReviewers(sa.bypassReviewers())
		).ifPresent(members::add);
		if (state.workflowPermissions() != null) {
			members.addAll(
					workflowPermissionsMembers(
							state.workflowPermissions(),
							base
					)
			);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.WORKFLOW_PERMISSIONS
		);
		Fields.strings(
				"disabledWorkflows",
				state.workflows()
						.stream()
						.filter(
								workflow -> workflow
										.state() == WorkflowState.DISABLED_MANUALLY
						)
						.map(ActualWorkflow::fileName)
						.toList(),
				base.disabledWorkflows
		).ifPresent(members::add);
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.WORKFLOW_STATE
		);
		members.addAll(
				actionsPolicyMembers(
						state,
						defaults,
						failures,
						organizationValues
				)
		);
		var limit = state.pullRequestLimit();
		if (limit != null) {
			Fields.nested(
					"pullRequestLimit",
					pullRequestLimitMembers(
							limit,
							base.pullRequestLimit,
							organizationLimit
					)
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.PULL_REQUEST_LIMIT
		);
		var review = state.copilotCodeReview();
		if (review != null) {
			Fields.nested(
					"copilotCodeReview",
					copilotCodeReviewMembers(review, base.copilotCodeReview)
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.COPILOT_CODE_REVIEW
		);
		var quality = state.codeQuality();
		if (quality != null) {
			Fields.nested(
					"codeQuality",
					codeQualityMembers(quality, base.codeQuality)
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.CODE_QUALITY
		);
		Fields.nested(
				"aiScan",
				aiScanMembers(state, base.aiScan, organizationValues)
		).ifPresent(members::add);
		AccountExporter
				.addFailureNote(members, failures, Drifty.GroupName.AI_SCAN);
		var issues = state.issueCreationPolicy();
		if (issues != null) {
			Fields.field(
					"issueCreationPolicy",
					issues.policy(),
					Objects.requireNonNullElse(
							base.issueCreationPolicy,
							UntouchedRepositorySettings.ISSUE_CREATION_POLICY
					).toString()
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.ISSUE_CREATION_POLICY
		);
		var sponsorships = state.sponsorships();
		if (sponsorships != null) {
			Fields.field(
					"hasSponsorships",
					sponsorships.enabled(),
					base.hasSponsorships == null
							? UntouchedRepositorySettings.SPONSORSHIPS
							: base.hasSponsorships.booleanValue()
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.SPONSORSHIPS
		);
		return members;
	}

	/**
	 * GitHub's default is off. A field the organization has on is written where
	 * the repository opted out of it, and not where it follows.
	 */
	private static List<PklNode.Member> aiScanMembers(
			RepositoryState state,
			Drifty.RepositoryAiScan base,
			OrganizationValues organization
	) {
		var reading = state.aiScan();
		var actual = reading == null ? null : reading.value();
		if (actual == null) {
			return List.of();
		}
		var above = organization.aiScan();
		return Fields.members(
				aiScanField(
						"pullRequests",
						actual.pullRequests(),
						base.pullRequests,
						above == null ? null : above.pullRequests()
				),
				aiScanField(
						"repository",
						actual.repository(),
						base.repository,
						above == null ? null : above.repositories()
				),
				aiScanField(
						"scheduled",
						actual.scheduled(),
						base.scheduled,
						null
				)
		);
	}

	private static Optional<PklNode.Member> aiScanField(
			String name,
			@Nullable Boolean actual,
			@Nullable Boolean base,
			@Nullable Boolean organization
	) {
		return actual == null ? Optional.empty()
				: Fields.field(
						name,
						actual,
						firstOf(base, organization, false)
				);
	}

	/**
	 * Off is what an untouched repository has, and what GitHub answers beside
	 * it says nothing. The rest is written where it differs from what GitHub
	 * answers for one that never had it on.
	 */
	private static List<PklNode.Member> codeQualityMembers(
			ActualCodeQuality actual,
			Drifty.CodeQuality base
	) {
		var members = new ArrayList<PklNode.Member>();
		Fields.field(
				"enabled",
				Boolean.valueOf(actual.on()),
				Objects.requireNonNullElse(base.enabled, false)
		).ifPresent(members::add);
		if (!actual.on()) {
			return members;
		}
		unlessWithheld(
				"runnerType",
				actual.runnerType(),
				Objects.requireNonNullElse(
						base.runnerType,
						UntouchedCodeScanning.RUNNER_TYPE
				)
		).ifPresent(members::add);
		String label = actual.runnerLabel();
		if (label != null && !label.isBlank()
				&& Drifty.RepositoryCodeScanningRunnerType.LABELED.toString()
						.equals(actual.runnerType())) {
			Fields.field("runnerLabel", label, base.runnerLabel)
					.ifPresent(members::add);
		}
		unlessWithheld(
				"aiFindings",
				actual.aiFindings(),
				Objects.requireNonNullElse(
						base.aiFindings,
						Drifty.CodeQualityAiFindings.DISABLED
				)
		).ifPresent(members::add);
		return members;
	}

	/** Each field against what GitHub gives an untouched repository. */
	private static List<PklNode.Member> copilotCodeReviewMembers(
			ActualCopilotCodeReview actual,
			Drifty.CopilotCodeReview base
	) {
		return Fields.members(
				Fields.field(
						"reviewEffort",
						actual.reviewEffort(),
						Objects.requireNonNullElse(
								base.reviewEffort,
								ActualCopilotCodeReview.INHERIT
						)
				),
				unlessWithheld(
						"severityFilter",
						actual.severityFilter(),
						Objects.requireNonNullElse(
								base.severityFilter,
								UNTOUCHED_SEVERITY_FILTER
						)
				),
				Fields.field(
						"customInstructions",
						Boolean.valueOf(actual.customInstructions()),
						Objects.requireNonNullElse(
								base.customInstructions,
								UNTOUCHED_REVIEW_TOGGLES
						)
				),
				Fields.field(
						"mcp",
						Boolean.valueOf(actual.mcp()),
						Objects.requireNonNullElse(
								base.mcp,
								UNTOUCHED_REVIEW_TOGGLES
						)
				),
				Fields.field(
						"publicRepositorySearch",
						Boolean.valueOf(actual.publicRepositorySearch()),
						Objects.requireNonNullElse(
								base.publicRepositorySearch,
								UNTOUCHED_REVIEW_TOGGLES
						)
				)
		);
	}

	/**
	 * GitHub shows an organization's limit as the repository's own, so one that
	 * equals it is left to the organization: written, it would keep the
	 * repository from following a change there.
	 *
	 * @param organization the organization's limit, null for a personal account
	 */
	private static List<PklNode.Member> pullRequestLimitMembers(
			ActualPullRequestLimit actual,
			Drifty.PullRequestLimit base,
			@Nullable Reading<ActualPullRequestLimit.Cap> organization
	) {
		var members = new ArrayList<PklNode.Member>();
		ActualPullRequestLimit.Cap cap = actual.cap();
		if (cap != null) {
			var above = organization == null ? null : organization.value();
			boolean inherits = above != null && above.enabled();
			if (!inherits || !cap.equals(above) || base.enabled != null) {
				members.addAll(pullRequestCap(cap, base, inherits));
			}
			if (cap.enabled() && organization != null && above == null) {
				members.add(Fields.note(MAYBE_THE_ORGANIZATIONS));
			}
		}
		List<String> users = actual.bypassUsers();
		if (users != null) {
			Fields.strings(
					"bypassUsers",
					users,
					Objects.requireNonNullElse(base.bypassUsers, List.of())
			).ifPresent(members::add);
		}
		return members;
	}

	/**
	 * A limit that is on is written whole, and one that is off, as on an
	 * untouched repository, is left out with the number GitHub states for it.
	 *
	 * @param otherwise whether there is a limit where nothing is written
	 */
	static List<PklNode.Member> pullRequestCap(
			ActualPullRequestLimit.Cap cap,
			Drifty.PullRequestCap base,
			boolean otherwise
	) {
		var members = new ArrayList<PklNode.Member>();
		Fields.field(
				"enabled",
				Boolean.valueOf(cap.enabled()),
				cap.enabled() ? base.enabled
						: Objects.requireNonNullElse(base.enabled, otherwise)
		).ifPresent(members::add);
		if (cap.enabled()) {
			Long max = cap.maxOpenPullRequests();
			if (!max.equals(base.maxOpenPullRequests)) {
				Fields.required("maxOpenPullRequests", max)
						.ifPresent(members::add);
			}
			Fields.field(
					"includeDrafts",
					Boolean.valueOf(cap.includeDrafts()),
					base.includeDrafts
			).ifPresent(members::add);
		}
		return members;
	}

	/** Compared only when declared too. */
	private static List<PklNode.Member> codeScanningMembers(
			ActualCodeScanningDefaultSetupOptions actual,
			Drifty.RepositoryCodeScanningDefaultSetupOptions base
	) {
		String label = actual.runnerLabel();
		return Fields.members(
				unlessWithheld(
						"querySuite",
						actual.querySuite(),
						Objects.requireNonNullElse(
								base.querySuite,
								UntouchedCodeScanning.QUERY_SUITE
						)
				),
				unlessWithheld(
						"threatModel",
						actual.threatModel(),
						Objects.requireNonNullElse(
								base.threatModel,
								UntouchedCodeScanning.THREAT_MODEL
						)
				),
				unlessWithheld(
						"runnerType",
						actual.runnerType(),
						Objects.requireNonNullElse(
								base.runnerType,
								UntouchedCodeScanning.RUNNER_TYPE
						)
				),
				label == null || label.isBlank()
						|| !Drifty.RepositoryCodeScanningRunnerType.LABELED
								.toString()
								.equals(actual.runnerType())
										? Optional.empty()
										: Fields.field(
												"runnerLabel",
												label,
												base.runnerLabel
										)
		);
	}

	/** A value GitHub withheld, or the config cannot declare, is left out. */
	private static Optional<PklNode.Member> unlessWithheld(
			String name,
			@Nullable String actual,
			Object base
	) {
		return actual == null ? Optional.empty()
				: Fields.field(name, actual, base.toString());
	}

	/**
	 * The settings compared only when declared, each against what the schema
	 * declares or, since drifty's own leaves them unset, against the
	 * organization's value or, without one, what GitHub gives an untouched
	 * repository. A field GitHub did not report is left out.
	 */
	private static List<PklNode.Member> actionsPolicyMembers(
			RepositoryState state,
			SchemaDefaults defaults,
			List<FetchFailures.Failure> failures,
			OrganizationValues organization
	) {
		Drifty.Repository base = defaults.repository();
		var members = new ArrayList<PklNode.Member>();
		var permissions = state.actionsPermissions();
		if (permissions != null) {
			Fields.nested(
					"actionsPermissions",
					actionsPermissionsMembers(
							permissions,
							base.actionsPermissions,
							organization.permissions()
					)
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.ACTIONS_PERMISSIONS
		);
		var approval = state.forkPullRequestApproval();
		if (approval != null) {
			Fields.field(
					"forkPullRequestApproval",
					ConfigSpelling.of(approval),
					firstOf(
							spelled(base.forkPullRequestApproval),
							ConfigSpelling
									.of(organization.forkPullRequestApproval()),
							UntouchedActionsPolicy.FORK_PULL_REQUEST_APPROVAL
									.toString()
					)
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.FORK_PULL_REQUEST_APPROVAL
		);
		var policies = state.actionsPolicies();
		if (policies != null) {
			members.addAll(
					actionsPoliciesMembers(
							policies.stream()
									.filter(p -> p.undeclarable() == null)
									.sorted(
											Comparator.comparing(
													ActualActionsPolicy::name
											)
									)
									.toList(),
							state.repository()
									.visibility() == RepositoryVisibility.PUBLIC,
							base,
							defaults.actionsPolicy()
					)
			);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.ACTIONS_POLICIES
		);
		var retention = state.artifactAndLogRetention();
		if (retention != null) {
			var organizations = organization.artifactAndLogRetention();
			Fields.field(
					"artifactAndLogRetentionDays",
					retention.days(),
					firstOf(
							base.artifactAndLogRetentionDays,
							// A public repository keeps nothing as long as an
							// organization may say.
							organizations == null ? null
									: Math.min(
											organizations.days(),
											retention.maximumAllowedDays()
									),
							UntouchedActionsPolicy.ARTIFACT_AND_LOG_RETENTION_DAYS
					).longValue()
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.ARTIFACT_AND_LOG_RETENTION
		);
		var access = state.actionsAccessLevel();
		if (access != null) {
			Fields.field(
					"actionsAccessLevel",
					ConfigSpelling.of(access),
					Objects.requireNonNullElse(
							base.actionsAccessLevel,
							UntouchedActionsPolicy.ACTIONS_ACCESS_LEVEL
					).toString()
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.ACTIONS_ACCESS_LEVEL
		);
		var forks = state.privateForkPullRequestWorkflows();
		if (forks != null) {
			Fields.nested(
					"privateForkPullRequestWorkflows",
					privateForkMembers(
							forks,
							base.privateForkPullRequestWorkflows,
							organization.privateForkPullRequestWorkflows()
					)
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.PRIVATE_FORK_PULL_REQUEST_WORKFLOWS
		);
		var oidc = state.oidcSubjectClaim();
		if (oidc != null) {
			Fields.nested(
					"oidcSubjectClaim",
					oidcSubjectClaimMembers(oidc, base.oidcSubjectClaim)
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.OIDC_SUBJECT_CLAIM
		);
		var cache = state.actionsCache();
		if (cache != null) {
			Fields.nested(
					"actionsCache",
					Fields.members(
							cacheField(
									"retentionDays",
									cache.retentionDays(),
									base.actionsCache.retentionDays,
									UntouchedActionsPolicy.CACHE_RETENTION_DAYS
							),
							cacheField(
									"maxSizeGb",
									cache.maxSizeGb(),
									base.actionsCache.maxSizeGb,
									UntouchedActionsPolicy.CACHE_MAX_SIZE_GB
							)
					)
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.ACTIONS_CACHE
		);
		return members;
	}

	/**
	 * The settings {@link #entry} leaves out and would write if the repository
	 * had no organization.
	 */
	public static List<String> leftToTheOrganization(
			RepositoryState state,
			SchemaDefaults defaults,
			OrganizationValues organization
	) {
		var names = new ArrayList<String>();
		var repository = state.repository();
		if (organization.signoffRequired()
				&& repository.webCommitSignoffRequired()
				&& !defaults.repository().webCommitSignoffRequired) {
			names.add("webCommitSignoffRequired");
		}
		if (!repository.archived()) {
			for (SecuritySwitch it : SecuritySwitch.values()) {
				Boolean actual = it.actual(state);
				if (actual != null && actual != it.onByDefault()
						&& organization.own(it, state) == null) {
					names.add(it.field());
				}
			}
			var members = fields(
					actionsPolicyMembers(
							state,
							defaults,
							List.of(),
							organization
					)
			);
			var full = fields(
					actionsPolicyMembers(
							state,
							defaults,
							List.of(),
							OrganizationValues.NONE
					)
			);
			full.keySet().removeAll(members.keySet());
			names.addAll(full.keySet());
			var scan = defaults.repository().aiScan;
			var scans = fields(
					aiScanMembers(state, scan, OrganizationValues.NONE)
			);
			scans.keySet()
					.removeAll(
							fields(aiScanMembers(state, scan, organization))
									.keySet()
					);
			scans.keySet().forEach(name -> names.add("aiScan." + name));
		}
		return List.copyOf(names);
	}

	/** By name, those of the permissions each by itself. */
	private static Map<String, PklNode> fields(List<PklNode.Member> members) {
		var fields = new TreeMap<String, PklNode>();
		for (PklNode.Member member : members) {
			if (!(member instanceof PklNode.Field field)) {
				continue;
			}
			if (field.name().equals("actionsPermissions")
					&& field.value() instanceof PklNode.Obj permissions) {
				fields(permissions.members()).forEach(
						(name, value) -> fields
								.put(field.name() + "." + name, value)
				);
			} else {
				fields.put(field.name(), field.value());
			}
		}
		return fields;
	}

	private static <T> T firstOf(
			@Nullable T schema,
			@Nullable T organization,
			T untouched
	) {
		return schema != null ? schema
				: Objects.requireNonNullElse(organization, untouched);
	}

	private static @Nullable String spelled(@Nullable Enum<?> value) {
		return value == null ? null : value.toString();
	}

	/**
	 * The standard runner is what an untouched repository has, so it is written
	 * only against a schema that declares another.
	 */
	private static void addDependabotRunner(
			List<PklNode.Member> members,
			ActualDependabotRunner actual,
			Drifty.@Nullable DependabotRunner base
	) {
		String label = actual.label();
		if (label == null && base == null) {
			return;
		}
		Fields.nested(
				"dependabotRunner",
				Fields.members(
						Fields.field(
								"runnerType",
								actual.runnerType(),
								base == null ? null : base.runnerType.toString()
						),
						Fields.field(
								"runnerLabel",
								label,
								base == null ? null : base.runnerLabel
						),
						Fields.field(
								"runnerGroup",
								label == null ? null : actual.runnerGroup(),
								base == null ? null : base.runnerGroup
						)
				)
		).ifPresent(members::add);
	}

	/** @param actual null where GitHub offers the setting to nobody */
	static Optional<PklNode.Member> cacheField(
			String name,
			@Nullable Long actual,
			@Nullable Long base,
			long untouched
	) {
		return actual == null ? Optional.empty()
				: Fields.field(
						name,
						actual.longValue(),
						base == null ? untouched : base.longValue()
				);
	}

	/**
	 * Only a claim somebody customized is written. Whether the default form is
	 * the immutable one depends on when the repository was created, renamed or
	 * transferred, so its value there does not say that anybody chose it.
	 */
	private static List<PklNode.Member> oidcSubjectClaimMembers(
			ActualOidcSubjectClaim actual,
			Drifty.OidcSubjectClaim base
	) {
		var members = new ArrayList<PklNode.Member>();
		Fields.field(
				"useDefault",
				Boolean.valueOf(actual.useDefault()),
				Objects.requireNonNullElse(base.useDefault, true)
		).ifPresent(members::add);
		List<String> keys = actual.includeClaimKeys();
		if (actual.useDefault()) {
			// The schema refuses keys beside the default.
			if (base.includeClaimKeys != null) {
				members.add(Fields.entry("includeClaimKeys", null));
			}
		} else if (keys != null && !keys.isEmpty()
				&& !keys.equals(base.includeClaimKeys)) {
			members.add(claimKeys(keys));
		}
		Boolean immutable = actual.useImmutableSubject();
		if (immutable != null
				&& (!actual.useDefault() || base.useImmutableSubject != null)) {
			Fields.field(
					"useImmutableSubject",
					immutable,
					base.useImmutableSubject
			).ifPresent(members::add);
		}
		return members;
	}

	/** Not {@link Fields#strings}, which sorts: the order is the claim's. */
	static PklNode.Member claimKeys(List<String> keys) {
		return new PklNode.Field(
				"includeClaimKeys",
				new PklNode.Listing(
						keys.stream().<PklNode>map(PklNode.Scalar::of).toList(),
						true
				)
		);
	}

	/** Left to the organization as a whole, since each field needs others. */
	private static List<PklNode.Member> privateForkMembers(
			ActualPrivateForkPullRequestWorkflows actual,
			Drifty.PrivateForkPullRequestWorkflows base,
			@Nullable ActualPrivateForkPullRequestWorkflows organization
	) {
		boolean declared = base.runWorkflows != null
				|| base.sendWriteTokens != null
				|| base.sendSecretsAndVariables != null
				|| base.requireApproval != null;
		if (organization != null && !declared) {
			if (actual.equals(organization)) {
				return List.of();
			}
			// Whole: a right the organization gives and the repository does
			// not is GitHub's default, and would otherwise be missing.
			if (actual.runWorkflows()) {
				return Fields.members(
						reported("runWorkflows", true),
						reported("sendWriteTokens", actual.sendWriteTokens()),
						reported(
								"sendSecretsAndVariables",
								actual.sendSecretsAndVariables()
						),
						reported("requireApproval", actual.requireApproval())
				);
			}
			if (organization.runWorkflows()) {
				return Fields.members(Fields.required("runWorkflows", false));
			}
		}
		return privateForkMembers(actual, base);
	}

	/**
	 * Without {@code runWorkflows} the others grant nothing, and the schema
	 * refuses one that is on. With it, a check has to know the approval.
	 */
	static List<PklNode.Member> privateForkMembers(
			ActualPrivateForkPullRequestWorkflows actual,
			Drifty.PrivateForkPullRequestWorkflows base
	) {
		return Fields.members(
				privateForkField(
						"runWorkflows",
						actual.runWorkflows(),
						base.runWorkflows
				),
				privateForkField(
						"sendWriteTokens",
						actual.runWorkflows() && actual.sendWriteTokens(),
						base.sendWriteTokens
				),
				privateForkField(
						"sendSecretsAndVariables",
						actual.runWorkflows()
								&& actual.sendSecretsAndVariables(),
						base.sendSecretsAndVariables
				),
				actual.runWorkflows()
						? reported("requireApproval", actual.requireApproval())
						: privateForkField(
								"requireApproval",
								false,
								base.requireApproval
						)
		);
	}

	private static Optional<PklNode.Member> privateForkField(
			String name,
			Boolean actual,
			@Nullable Boolean base
	) {
		return Fields.field(
				name,
				actual,
				Objects.requireNonNullElse(
						base,
						UntouchedActionsPolicy.PRIVATE_FORK_PULL_REQUEST_WORKFLOWS
				)
		);
	}

	private static List<PklNode.Member> actionsPermissionsMembers(
			ActualRepositoryActionsPermissions actual,
			Drifty.RepositoryActionsPermissions base,
			@Nullable ActualOrgActionsPermissions owners
	) {
		// GitHub does not report the rest of the policy while Actions is off.
		var organization = actual.enabled() ? owners : null;
		var selected = actual.selectedActions();
		boolean organizationsList = organization != null
				&& base.allowedActions == null
				&& sameList(selected, organization.selectedActions());
		Boolean enabled = Objects.requireNonNullElse(
				base.enabled,
				UntouchedActionsPolicy.ENABLED
		);
		// The schema refuses a list without the switch.
		boolean ownList = actual.allowedActions() == AllowedActions.SELECTED
				&& !organizationsList;
		String allowedActions = firstOf(
				spelled(base.allowedActions),
				organization == null || ownList ? null
						: ConfigSpelling.of(organization.allowedActions()),
				UntouchedActionsPolicy.ALLOWED_ACTIONS.toString()
		);
		Boolean shaPinningRequired = firstOf(
				base.shaPinningRequired,
				organization == null ? null : organization.shaPinningRequired(),
				UntouchedActionsPolicy.SHA_PINNING_REQUIRED
		);
		var members = new ArrayList<>(
				Fields.members(
						Fields.field(
								"enabled",
								Boolean.valueOf(actual.enabled()),
								enabled
						),
						Fields.field(
								"allowedActions",
								Objects.requireNonNullElse(
										ConfigSpelling
												.of(actual.allowedActions()),
										allowedActions
								),
								allowedActions
						),
						Fields.field(
								"shaPinningRequired",
								Objects.requireNonNullElse(
										actual.shaPinningRequired(),
										shaPinningRequired
								),
								shaPinningRequired
						)
				)
		);
		if (selected != null && !organizationsList) {
			members.add(
					new PklNode.Field(
							"selectedActions",
							new PklNode.Obj(selectedActionsMembers(selected))
					)
			);
		}
		return members;
	}

	/** The order of the patterns means nothing, and a gap is not a value. */
	private static boolean sameList(
			@Nullable ActualSelectedActions one,
			@Nullable ActualSelectedActions other
	) {
		if (one == null || other == null) {
			return false;
		}
		var patterns = one.patternsAllowed();
		var others = other.patternsAllowed();
		return patterns != null && others != null
				&& Set.copyOf(patterns).equals(Set.copyOf(others))
				&& bothSay(one.githubOwnedAllowed(), other.githubOwnedAllowed())
				&& bothSay(one.verifiedAllowed(), other.verifiedAllowed());
	}

	private static boolean bothSay(
			@Nullable Boolean one,
			@Nullable Boolean other
	) {
		return one != null && one.equals(other);
	}

	/**
	 * Whole, whatever its values: an untouched policy has no list to compare
	 * with, and a field left out would read as not compared. The schema refuses
	 * a repository's list that allows nothing. GitHub refuses to store one too,
	 * but if it answers one, the file has to load.
	 */
	static List<PklNode.Member> selectedActionsMembers(
			ActualSelectedActions actual
	) {
		List<String> patterns = actual.patternsAllowed();
		boolean allowsNothing = patterns != null && patterns.isEmpty()
				&& Boolean.FALSE.equals(actual.githubOwnedAllowed())
				&& Boolean.FALSE.equals(actual.verifiedAllowed());
		return Fields.members(
				reported("githubOwnedAllowed", actual.githubOwnedAllowed()),
				reported("verifiedAllowed", actual.verifiedAllowed()),
				patterns == null || allowsNothing ? Optional.empty()
						: Fields.required("patternsAllowed", patterns)
		);
	}

	private static Optional<PklNode.Member> reported(
			String name,
			@Nullable Boolean value
	) {
		return value == null ? Optional.empty()
				: Optional.of(
						new PklNode.Field(
								name,
								PklNode.Scalar.of(value.booleanValue())
						)
				);
	}

	private static List<PklNode.Member> actionsPoliciesMembers(
			List<ActualActionsPolicy> policies,
			boolean publicRepository,
			Drifty.Repository base,
			Drifty.ActionsPolicy policyBase
	) {
		var members = new ArrayList<PklNode.Member>();
		Fields.mapping(
				"actionsPolicies",
				policies.stream().<PklNode.Member>map(policy -> {
					return new PklNode.Field(
							policy.name(),
							new PklNode.Obj(policyMembers(policy, policyBase))
					);
				}).toList()
		).ifPresent(members::add);
		if (publicRepository && !coverPullRequestTarget(policies)) {
			members.add(Fields.note(UNGUARDED_NOTE));
			Fields.field(
					"allowUnguardedPullRequestTarget",
					true,
					base.allowUnguardedPullRequestTarget
			).ifPresent(members::add);
		}
		return members;
	}

	/** What a repository's policy and an organization's share. */
	static List<PklNode.Member> policyMembers(
			ActualActionsPolicy policy,
			Drifty.ActionsPolicy base
	) {
		var events = policy.allowedEvents();
		var members = new ArrayList<>(
				Fields.members(
						Fields.field(
								"enforcement",
								policy.enforcement(),
								base.enforcement.toString()
						),
						Fields.strings(
								"includeWorkflows",
								policy.includeWorkflows(),
								base.includeWorkflows
						),
						Fields.strings(
								"excludeWorkflows",
								policy.excludeWorkflows(),
								base.excludeWorkflows
						),
						events == null ? Optional.empty()
								: Fields.required("allowedEvents", events),
						Fields.field(
								"requireLockfile",
								policy.requireLockfile(),
								base.requireLockfile
						)
				)
		);
		var actors = policy.allowedActors();
		if (actors != null) {
			Fields.objects(
					"allowedActors",
					actors.stream()
							.<PklNode>map(
									actor -> new PklNode.Obj(
											List.of(
													new PklNode.Field(
															"actorId",
															PklNode.Scalar.of(
																	actor.id()
															)
													),
													Fields.entry(
															"actorType",
															actor.type()
													)
											)
									)
							)
							.toList()
			).ifPresent(members::add);
		}
		return members;
	}

	/**
	 * Whether the schema takes these policies as they are:
	 * keepPullRequestTargetBlocked in config/drifty.pkl.
	 */
	private static boolean coverPullRequestTarget(
			List<ActualActionsPolicy> policies
	) {
		List<ActualActionsPolicy> all = policies.stream()
				.filter(policy -> policy.allowedEvents() != null)
				.toList();
		List<ActualActionsPolicy> active = all.stream()
				.filter(ActualActionsPolicy::active)
				.toList();
		return all.isEmpty() || active.stream()
				.anyMatch(
						policy -> policy.everyWorkflow() && policy
								.excludeWorkflows()
								.stream()
								.allMatch(
										path -> active.stream()
												.anyMatch(
														other -> other
																.excludeWorkflows()
																.isEmpty()
																&& other.includeWorkflows()
																		.contains(
																				path
																		)
												)
								)
				);
	}

	private static List<PklNode.Member> autolinkEntries(
			List<ActualAutolink> autolinks,
			Drifty.Autolink base
	) {
		return autolinks.stream()
				.sorted(
						Comparator.comparing(ActualAutolink::keyPrefix)
				).<PklNode.Member>map(autolink -> new PklNode.Field(autolink.keyPrefix(), new PklNode.Obj(Fields.members(Fields.required("urlTemplate", autolink.urlTemplate()), Fields.field("alphanumeric", autolink.alphanumeric(), base.alphanumeric))))).toList();
	}

	/** Who added a key and when it was last used is not for a config file. */
	private static List<PklNode> deployKeyEntries(
			List<ActualDeployKey> deployKeys,
			Drifty.DeployKey base
	) {
		var entries = new ArrayList<PklNode>();
		deployKeys.stream()
				.sorted(
						Comparator.comparing(ActualDeployKey::title)
								.thenComparing(key -> key.key().toString())
				)
				.forEach(
						key -> entries.add(
								new PklNode.Obj(
										Fields.members(
												Fields.required(
														"title",
														key.title()
												),
												Fields.required(
														"key",
														key.key().toString()
												),
												Fields.field(
														"readOnly",
														key.readOnly(),
														base.readOnly
												)
										)
								)
						)
				);
		return entries;
	}

	private static List<PklNode.Member> labelEntries(
			List<ActualLabel> labels,
			Drifty.Label base
	) {
		var entries = new ArrayList<PklNode.Member>();
		labels.stream()
				.sorted(Comparator.comparing(ActualLabel::name))
				.forEach(label -> entries.add(labelEntry(label, base)));
		return entries;
	}

	/**
	 * An empty description and a label in use are left unset: a declaration
	 * would only say what the next check finds anyway.
	 */
	private static PklNode.Member labelEntry(
			ActualLabel label,
			Drifty.Label base
	) {
		String description = label.description().isEmpty() ? base.description
				: label.description();
		Boolean archived = label.archived() ? Boolean.TRUE : base.archived;
		return new PklNode.Field(
				label.name(),
				new PklNode.Obj(
						Fields.members(
								Fields.field(
										"color",
										label.color(),
										base.color
								),
								Fields.field(
										"description",
										description,
										base.description
								),
								Fields.field(
										"archived",
										archived,
										base.archived
								)
						)
				)
		);
	}

	/**
	 * Only called for a repository that is not archived, for the reason
	 * {@link #securityMembers} is: once {@code archived = true},
	 * {@code RepositoryChecker.createDriftGroups} runs only
	 * {@code ArchivedDriftGroup}, so none of these groups are compared against
	 * this file again either.
	 * <p>
	 * Order follows {@code config/drifty.pkl}'s {@code Repository} class:
	 * {@code pages}, {@code actionsSecrets}, {@code actionsVariables},
	 * {@code dependabotSecrets}, {@code codespacesSecrets},
	 * {@code agentsSecrets}, {@code agentsVariables}, {@code dependabotRunner},
	 * {@code branchProtections}, {@code rulesets}, {@code environments},
	 * {@code webhooks}, {@code autolinks}, {@code labels},
	 * {@code customProperties}, {@code customMultiSelectProperties},
	 * {@code collaborators}, {@code teamPermissions},
	 * {@code collaboratorCustomRoles}, {@code teamCustomRoles},
	 * {@code deployKeys}.
	 */
	private static List<PklNode.Member> collectionMembers(
			RepositoryState state,
			SchemaDefaults defaults,
			List<FetchFailures.Failure> failures
	) {
		var members = new ArrayList<PklNode.Member>();

		state.pages()
				.ifPresent(
						actualPages -> members.add(
								new PklNode.Field(
										"pages",
										PagesExporter.node(
												actualPages,
												defaults.pages()
										)
								)
						)
				);
		AccountExporter
				.addFailureNote(members, failures, Drifty.GroupName.PAGES);

		addSecrets(members, "actionsSecrets", state.actionSecrets());
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.ACTION_SECRETS
		);

		Fields.mapping(
				"actionsVariables",
				actionsVariableEntries(state.actionVariables())
		).ifPresent(members::add);
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.ACTION_VARIABLES
		);

		addSecrets(members, "dependabotSecrets", state.dependabotSecrets());
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.DEPENDABOT_SECRETS
		);

		var codespacesSecrets = state.codespacesSecrets();
		if (codespacesSecrets != null) {
			addSecrets(members, "codespacesSecrets", codespacesSecrets);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.CODESPACES_SECRETS
		);

		var agentsSecrets = state.agentsSecrets();
		if (agentsSecrets != null) {
			addSecrets(members, "agentsSecrets", agentsSecrets);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.AGENTS_SECRETS
		);

		var agentsVariables = state.agentsVariables();
		if (agentsVariables != null) {
			Fields.mapping(
					"agentsVariables",
					actionsVariableEntries(agentsVariables)
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.AGENTS_VARIABLES
		);

		var dependabotRunner = state.dependabotRunner();
		if (dependabotRunner != null) {
			addDependabotRunner(
					members,
					dependabotRunner,
					defaults.repository().dependabotRunner
			);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.DEPENDABOT_RUNNER
		);

		Fields.mapping(
				"branchProtections",
				branchProtectionEntries(state, defaults.branchProtection())
		).ifPresent(members::add);
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.BRANCH_PROTECTION
		);

		Fields.mapping(
				"rulesets",
				state.rulesets()
						.stream()
						.sorted(Comparator.comparing(ActualRuleset::name))
						.map(
								ruleset -> RulesetExporter
										.entry(ruleset, defaults, false)
						)
						.toList()
		).ifPresent(members::add);
		AccountExporter
				.addFailureNote(members, failures, Drifty.GroupName.RULESETS);

		Fields.mapping(
				"environments",
				environmentEntries(state, defaults.environment())
		).ifPresent(members::add);
		// One mapping serves three independently-guarded groups, the same way
		// RepositoryChecker.fetchState reads it: each can fail on its own, so
		// each gets its own note where the shared section sits.
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.ENVIRONMENT_CONFIG
		);
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.ENVIRONMENT_SECRETS
		);
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.ENVIRONMENT_VARIABLES
		);

		Fields.mapping(
				"webhooks",
				state.webhooks()
						.stream()
						.sorted(Comparator.comparing(ActualWebhook::url))
						.map(
								webhook -> WebhookExporter
										.entry(webhook, defaults.webhook())
						)
						.toList()
		).ifPresent(members::add);
		AccountExporter
				.addFailureNote(members, failures, Drifty.GroupName.WEBHOOKS);

		var autolinks = state.autolinks();
		if (autolinks != null) {
			Fields.mapping(
					"autolinks",
					autolinkEntries(autolinks, defaults.autolink())
			).ifPresent(members::add);
		}
		AccountExporter
				.addFailureNote(members, failures, Drifty.GroupName.AUTOLINKS);

		var labels = state.labels();
		if (labels != null) {
			Fields.mapping(
					"labels",
					labelEntries(
							UntouchedLabels.removedFrom(labels),
							defaults.label()
					)
			).ifPresent(members::add);
		}
		AccountExporter
				.addFailureNote(members, failures, Drifty.GroupName.LABELS);

		addCustomProperties(members, state.customPropertyValues());
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.CUSTOM_PROPERTIES
		);

		var collaborators = state.collaborators();
		if (collaborators != null) {
			Fields.mapping(
					"collaborators",
					collaboratorEntries(collaborators.users())
			).ifPresent(members::add);
			Fields.mapping(
					"teamPermissions",
					collaboratorEntries(collaborators.teams())
			).ifPresent(members::add);
			if (state.repository().organizationOwned()) {
				Fields.mapping(
						"collaboratorCustomRoles",
						customRoleEntries(collaborators.users())
				).ifPresent(members::add);
				Fields.mapping(
						"teamCustomRoles",
						customRoleEntries(collaborators.teams())
				).ifPresent(members::add);
			}
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.COLLABORATORS
		);

		var deployKeys = state.deployKeys();
		if (deployKeys != null) {
			Fields.objects(
					"deployKeys",
					deployKeyEntries(deployKeys, defaults.deployKey())
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.GroupName.DEPLOY_KEYS
		);

		return members;
	}

	private static void addSecrets(
			List<PklNode.Member> members,
			String field,
			List<ActualSecret> secrets
	) {
		Fields.strings(
				field,
				secrets.stream().map(ActualSecret::name).toList(),
				List.of()
		).ifPresent(members::add);
		if (!secrets.isEmpty()) {
			members.add(Fields.note(SECRET_VALUES_NOTE));
		}
	}

	private static List<PklNode.Member> actionsVariableEntries(
			List<ActualVariable> variables
	) {
		return variables.stream()
				.sorted(Comparator.comparing(ActualVariable::name))
				.map(
						variable -> Fields
								.entry(variable.name(), variable.value())
				)
				.toList();
	}

	private static List<PklNode.Member> branchProtectionEntries(
			RepositoryState state,
			Drifty.BranchProtection base
	) {
		return state.branchProtections()
				.entrySet()
				.stream()
				.sorted(Map.Entry.comparingByKey())
				.map(
						entry -> BranchProtectionExporter.entry(
								entry.getKey(),
								entry.getValue(),
								!state.absentBranches()
										.contains(entry.getKey()),
								base
						)
				)
				.toList();
	}

	private static List<PklNode.Member> environmentEntries(
			RepositoryState state,
			Drifty.Environment base
	) {
		return state.environments()
				.entrySet()
				.stream()
				.sorted(Map.Entry.comparingByKey())
				.map(
						entry -> EnvironmentExporter.entry(
								entry.getKey(),
								entry.getValue(),
								state.environmentSecrets()
										.getOrDefault(
												entry.getKey(),
												List.of()
										),
								state.environmentVariables()
										.getOrDefault(
												entry.getKey(),
												List.of()
										),
								base
						)
				)
				.toList();
	}

	/**
	 * {@code CustomPropertiesDriftGroup} keeps single-valued and multi-select
	 * property values in two separate maps because the schema does — a
	 * {@code multi_select} property's current value lives in
	 * {@link ActualCustomPropertyValue#values()}, every other type's in
	 * {@link ActualCustomPropertyValue#value()} — so a value is routed by which
	 * of the two GitHub actually populated, and a property GitHub lists with
	 * neither (never set on this repository) contributes nothing.
	 */
	private static void addCustomProperties(
			List<PklNode.Member> members,
			List<ActualCustomPropertyValue> values
	) {
		var single = new ArrayList<PklNode.Member>();
		var multi = new ArrayList<PklNode.Member>();
		values.stream()
				.sorted(Comparator.comparing(ActualCustomPropertyValue::name))
				.forEach(value -> {
					if (!value.values().isEmpty()) {
						multi.add(
								new PklNode.Field(
										value.name(),
										new PklNode.Listing(
												value.values()
														.stream()
														.sorted()
														.<PklNode>map(
																PklNode.Scalar::of
														)
														.toList(),
												false
										)
								)
						);
					} else if (value.value() != null) {
						single.add(
								new PklNode.Field(
										value.name(),
										PklNode.Scalar.of(value.value())
								)
						);
					}
				});
		Fields.mapping("customProperties", single).ifPresent(members::add);
		Fields.mapping("customMultiSelectProperties", multi)
				.ifPresent(members::add);
	}

	/**
	 * {@code ActualCollaborators} already carries each permission in the
	 * config's own vocabulary, so this writes the string straight through, the
	 * way {@code AccountExporter.memberEntry} writes a member's role. A role
	 * outside it is a custom one, which {@link #customRoleEntries} writes, or
	 * the reader reports the group as incomplete.
	 */
	private static List<PklNode.Member> collaboratorEntries(
			Map<String, String> permissions
	) {
		return permissions.entrySet()
				.stream()
				.filter(e -> !ActualCollaborators.isUnknownRole(e.getValue()))
				.sorted(Map.Entry.comparingByKey())
				.map(e -> Fields.entry(e.getKey(), e.getValue()))
				.toList();
	}

	private static List<PklNode.Member> customRoleEntries(
			Map<String, String> permissions
	) {
		var roles = new TreeMap<String, String>();
		permissions.forEach((name, permission) -> {
			String role = ActualCollaborators.customRole(permission);
			if (role != null) {
				roles.put(name, role);
			}
		});
		return roles.entrySet()
				.stream().<PklNode
						.Member>map(e -> Fields.entry(e.getKey(), e.getValue()))
				.toList();
	}

	/**
	 * No schema default exists for a single reviewer's fields, mirroring
	 * {@code CodeSecurityConfigurationExporter}'s reviewers: the drift group
	 * compares the whole reviewer as one string, not field by field, so there
	 * is nothing to diff against here either.
	 */
	private static List<PklNode> bypassReviewers(
			List<BypassReviewer> reviewers
	) {
		return reviewers.stream()
				.sorted(Comparator.comparing(BypassReviewer::toString))
				.<PklNode>map(
						reviewer -> new PklNode.Obj(
								List.of(
										required(
												"reviewerId",
												reviewer.reviewerId()
										),
										required(
												"reviewerType",
												reviewer.reviewerType()
										),
										required("mode", reviewer.mode())
								)
						)
				)
				.toList();
	}

	private static List<PklNode.Member> workflowPermissionsMembers(
			ActualWorkflowPermissions actual,
			Drifty.Repository base
	) {
		return Fields.members(
				Fields.field(
						"defaultWorkflowPermissions",
						ConfigSpelling.of(actual.defaultWorkflowPermissions()),
						base.defaultWorkflowPermissions.toString()
				),
				Fields.field(
						"canApprovePullRequestReviews",
						actual.canApprovePullRequestReviews(),
						base.canApprovePullRequestReviews
				)
		);
	}

	private static PklNode.Member required(String name, long value) {
		return Fields.required(name, value).orElseThrow();
	}

	private static PklNode.Member required(
			String name,
			@Nullable String value
	) {
		return Fields.required(name, value).orElseThrow();
	}

}
