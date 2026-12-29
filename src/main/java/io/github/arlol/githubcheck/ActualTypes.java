package io.github.arlol.githubcheck;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.databind.JsonNode;

import io.github.arlol.githubcheck.actual.ActualArtifactAndLogRetention;
import io.github.arlol.githubcheck.actual.ActualActionsPolicy;
import io.github.arlol.githubcheck.actual.ActualAiScan;
import io.github.arlol.githubcheck.actual.ActualAutolink;
import io.github.arlol.githubcheck.actual.ActualBranchProtection;
import io.github.arlol.githubcheck.actual.ActualBudget;
import io.github.arlol.githubcheck.actual.ActualCodeQuality;
import io.github.arlol.githubcheck.actual.ActualCodeScanningDefaultSetupOptions;
import io.github.arlol.githubcheck.actual.ActualCodeSecurityConfiguration;
import io.github.arlol.githubcheck.actual.ActualCollaborators;
import io.github.arlol.githubcheck.actual.ActualCopilotCodeReview;
import io.github.arlol.githubcheck.actual.ActualCopilotContentExclusion;
import io.github.arlol.githubcheck.actual.ActualCustomProperty;
import io.github.arlol.githubcheck.actual.ActualGitHubCodeSecurityConfiguration;
import io.github.arlol.githubcheck.actual.ActualCustomPropertyValue;
import io.github.arlol.githubcheck.actual.ActualDependabotRepositoryAccess;
import io.github.arlol.githubcheck.actual.ActualDependabotRunner;
import io.github.arlol.githubcheck.actual.ActualDeployKey;
import io.github.arlol.githubcheck.actual.ActualEnvironment;
import io.github.arlol.githubcheck.actual.ActualIssueCreationPolicy;
import io.github.arlol.githubcheck.actual.ActualIssueField;
import io.github.arlol.githubcheck.actual.ActualIssueType;
import io.github.arlol.githubcheck.actual.ActualLabel;
import io.github.arlol.githubcheck.actual.ActualLargerRunner;
import io.github.arlol.githubcheck.actual.ActualOidcCustomProperties;
import io.github.arlol.githubcheck.actual.ActualOidcSubjectClaim;
import io.github.arlol.githubcheck.actual.ActualOrgActionsPermissions;
import io.github.arlol.githubcheck.actual.ActualOrgCopilotReviewEffort;
import io.github.arlol.githubcheck.actual.ActualOrgCopilotReviewPolicy;
import io.github.arlol.githubcheck.actual.ActualOrgMember;
import io.github.arlol.githubcheck.actual.ActualOrgOidcSubjectClaim;
import io.github.arlol.githubcheck.actual.ActualOrgSecret;
import io.github.arlol.githubcheck.actual.ActualOrgVariable;
import io.github.arlol.githubcheck.actual.ActualOrganization;
import io.github.arlol.githubcheck.actual.ActualPages;
import io.github.arlol.githubcheck.actual.ActualPrivateForkPullRequestWorkflows;
import io.github.arlol.githubcheck.actual.ActualOrganizationRole;
import io.github.arlol.githubcheck.actual.ActualPushProtectionPatterns;
import io.github.arlol.githubcheck.actual.ActualPrivateRegistry;
import io.github.arlol.githubcheck.actual.ActualPullRequestLimit;
import io.github.arlol.githubcheck.actual.ActualRepository;
import io.github.arlol.githubcheck.actual.ActualRepositoryActionsPermissions;
import io.github.arlol.githubcheck.actual.ActualRepositoryAiScan;
import io.github.arlol.githubcheck.actual.ActualSelectedActions;
import io.github.arlol.githubcheck.actual.ActualRuleset;
import io.github.arlol.githubcheck.actual.ActualRunnerGroup;
import io.github.arlol.githubcheck.actual.ActualSecret;
import io.github.arlol.githubcheck.actual.ActualSecurityAndAnalysis;
import io.github.arlol.githubcheck.actual.ActualSponsorships;
import io.github.arlol.githubcheck.actual.ActualTeam;
import io.github.arlol.githubcheck.actual.ActualVariable;
import io.github.arlol.githubcheck.actual.ActualWebhook;
import io.github.arlol.githubcheck.actual.ActualWorkflow;
import io.github.arlol.githubcheck.actual.ActualWorkflowPermissions;
import io.github.arlol.githubcheck.actual.BudgetTarget;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.actual.RepeatedRules;
import io.github.arlol.githubcheck.actual.RepositoryCondition;
import io.github.arlol.githubcheck.actual.SshPublicKey;
import io.github.arlol.githubcheck.actual.StatusCheck;
import io.github.arlol.githubcheck.client.HostedRunnerResponse;
import io.github.arlol.githubcheck.client.OrgBudget;
import io.github.arlol.githubcheck.client.BudgetAlerting;
import io.github.arlol.githubcheck.client.BudgetWriteResponse;
import io.github.arlol.githubcheck.client.ActionsEnabledRepositories;
import io.github.arlol.githubcheck.client.ActionsCacheRetention;
import io.github.arlol.githubcheck.client.ActionsCacheStorage;
import io.github.arlol.githubcheck.client.ArtifactAndLogRetentionResponse;
import io.github.arlol.githubcheck.client.ActionsPolicyConditions;
import io.github.arlol.githubcheck.client.ActionsPolicyResponse;
import io.github.arlol.githubcheck.client.ActionsRule;
import io.github.arlol.githubcheck.client.AiScanSettings;
import io.github.arlol.githubcheck.client.AutolinkResponse;
import io.github.arlol.githubcheck.client.BranchPolicyType;
import io.github.arlol.githubcheck.client.BranchProtectionResponse;
import io.github.arlol.githubcheck.client.CodeQualitySetupResponse;
import io.github.arlol.githubcheck.client.CodeScanningDefaultSetupResponse;
import io.github.arlol.githubcheck.client.DependabotRunnerSettingsRequest;
import io.github.arlol.githubcheck.client.DependabotRunnerSettingsResponse;
import io.github.arlol.githubcheck.client.CodeSecurityConfigurationResponse;
import io.github.arlol.githubcheck.client.CodeSecurityRepositoryResponse;
import io.github.arlol.githubcheck.client.CollaboratorPermissionResponse;
import io.github.arlol.githubcheck.client.CollaboratorResponse;
import io.github.arlol.githubcheck.client.CopilotCodeReviewOrgSettingsResponse;
import io.github.arlol.githubcheck.client.CopilotCodeReviewPolicyRequest;
import io.github.arlol.githubcheck.client.CopilotCodeReviewPolicyResponse;
import io.github.arlol.githubcheck.client.CopilotCodeReviewResponse;
import io.github.arlol.githubcheck.client.CustomPropertyResponse;
import io.github.arlol.githubcheck.client.CustomPropertyValueResponse;
import io.github.arlol.githubcheck.client.DependabotRepositoryAccessResponse;
import io.github.arlol.githubcheck.client.DeploymentBranchPolicyResponse;
import io.github.arlol.githubcheck.client.DeployKeyResponse;
import io.github.arlol.githubcheck.client.EnvironmentDetailsResponse;
import io.github.arlol.githubcheck.client.EnvironmentReviewerType;
import io.github.arlol.githubcheck.client.LabelResponse;
import io.github.arlol.githubcheck.client.OrgActionsPermissionsResponse;
import io.github.arlol.githubcheck.client.ImmutableReleasesResponse;
import io.github.arlol.githubcheck.client.IssueCreationPolicy;
import io.github.arlol.githubcheck.client.IssueFieldResponse;
import io.github.arlol.githubcheck.client.IssueTypeResponse;
import io.github.arlol.githubcheck.client.OidcCustomPropertyResponse;
import io.github.arlol.githubcheck.client.OrganizationRolesResponse;
import io.github.arlol.githubcheck.client.RoleAssignment;
import io.github.arlol.githubcheck.client.RoleTeamResponse;
import io.github.arlol.githubcheck.client.RoleUserResponse;
import io.github.arlol.githubcheck.client.OidcSubjectClaimResponse;
import io.github.arlol.githubcheck.client.OrgOidcSubjectClaim;
import io.github.arlol.githubcheck.client.OrgSecretResponse;
import io.github.arlol.githubcheck.client.OrgVariableResponse;
import io.github.arlol.githubcheck.client.PatternConfigurationsResponse;
import io.github.arlol.githubcheck.client.OrganizationResponse;
import io.github.arlol.githubcheck.client.PagesResponse;
import io.github.arlol.githubcheck.client.PrivateForkPullRequestWorkflows;
import io.github.arlol.githubcheck.client.PrivateRegistryResponse;
import io.github.arlol.githubcheck.client.ProtectionBeyondRest;
import io.github.arlol.githubcheck.client.PullRequestCreationCapResponse;
import io.github.arlol.githubcheck.client.RepoTeamResponse;
import io.github.arlol.githubcheck.client.RepositoryActionsPermissions;
import io.github.arlol.githubcheck.client.RepositoryAiScanSettings;
import io.github.arlol.githubcheck.client.RepositoryDetailsResponse;
import io.github.arlol.githubcheck.client.RepositorySetting;
import io.github.arlol.githubcheck.client.RepositoryVisibility;
import io.github.arlol.githubcheck.client.Rule;
import io.github.arlol.githubcheck.client.RulesetDetailsResponse;
import io.github.arlol.githubcheck.client.RulesetRequest;
import io.github.arlol.githubcheck.client.RulesetRuleType;
import io.github.arlol.githubcheck.client.RunnerGroupResponse;
import io.github.arlol.githubcheck.client.Secret;
import io.github.arlol.githubcheck.client.SecretVisibility;
import io.github.arlol.githubcheck.client.SecurityAndAnalysis;
import io.github.arlol.githubcheck.client.SelectedActions;
import io.github.arlol.githubcheck.client.SimpleUser;
import io.github.arlol.githubcheck.client.TeamMember;
import io.github.arlol.githubcheck.client.TeamMembers;
import io.github.arlol.githubcheck.client.TeamResponse;
import io.github.arlol.githubcheck.client.VariableResponse;
import io.github.arlol.githubcheck.client.WebhookResponse;
import io.github.arlol.githubcheck.client.WorkflowPermissions;
import io.github.arlol.githubcheck.client.WorkflowResponse;
import io.github.arlol.githubcheck.client.WorkflowState;
import io.github.arlol.githubcheck.client.UnreadableAnswerException;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Converts GitHub's REST responses into the {@code actual.*} types the drift
 * comparison works in — the mirror of {@link PklTypes}, which does the same for
 * the Pkl-generated configuration on the desired side.
 * <p>
 * Everything that knows how GitHub serialises a repository, a ruleset, a branch
 * protection, a Pages site, an environment or a secret lives here: the list of
 * typed rule objects with their nested parameters, the {@code {"enabled":
 * bool}} and {@code {"status": "enabled"}} wrappers, the two shapes required
 * status checks come back in, the sections that are omitted rather than
 * returned empty, and the {@code null}s that stand for an empty string. Keeping
 * that in one place is what makes a change of read path — GraphQL bulk reads, a
 * new API version — a change to this class rather than to every drift group.
 */
public final class ActualTypes {

	private static final String WORKFLOW_DIRECTORY = ".github/workflows/";

	private static final Set<String> ENTERPRISE_BUDGET_SCOPES = Set
			.of("enterprise", "cost_center", "multi_user_cost_center");

	private ActualTypes() {
	}

	// ─── Rulesets
	// ──────────────────────────────────────────────────────────

	/** A repository's own ruleset, which has no condition on repositories. */
	public static ActualRuleset ruleset(RulesetDetailsResponse response) {
		return ruleset(response, Map.of());
	}

	/** @param unread see {@link ActualRuleset#unread()} */
	static ActualRuleset unreadRuleset(
			RulesetDetailsResponse response,
			String unread
	) {
		return ruleset(response, Map.of(), unread);
	}

	/** @param repositoryNames the organization's repositories by id */
	public static ActualRuleset ruleset(
			RulesetDetailsResponse response,
			Map<Long, String> repositoryNames
	) {
		return ruleset(response, repositoryNames, null);
	}

	private static ActualRuleset ruleset(
			RulesetDetailsResponse response,
			Map<Long, String> repositoryNames,
			@Nullable String unread
	) {
		Map<RulesetRuleType, Rule> rules = rulesByType(response);
		var conditions = response.conditions();
		var refName = conditions == null ? null : conditions.refName();
		return new ActualRuleset(
				response.id(),
				response.name(),
				ConfigSpelling.of(response.target()),
				ConfigSpelling.of(response.enforcement()),
				patterns(refName == null ? null : refName.include()),
				patterns(refName == null ? null : refName.exclude()),
				rules.containsKey(RulesetRuleType.CREATION),
				rules.containsKey(RulesetRuleType.DELETION),
				rules.containsKey(RulesetRuleType.UPDATE),
				updateAllowsFetchAndMerge(rules),
				rules.containsKey(RulesetRuleType.REQUIRED_SIGNATURES),
				rules.containsKey(RulesetRuleType.REQUIRED_LINEAR_HISTORY),
				rules.containsKey(RulesetRuleType.NON_FAST_FORWARD),
				strictStatusChecks(rules),
				statusChecksSkippedOnCreate(rules),
				statusChecks(rules),
				pullRequest(rules),
				codeScanningTools(rules),
				requiredDeployments(rules),
				pattern(rules, RulesetRuleType.COMMIT_MESSAGE_PATTERN),
				pattern(rules, RulesetRuleType.COMMIT_AUTHOR_EMAIL_PATTERN),
				pattern(rules, RulesetRuleType.COMMITTER_EMAIL_PATTERN),
				pattern(rules, RulesetRuleType.BRANCH_NAME_PATTERN),
				pattern(rules, RulesetRuleType.TAG_NAME_PATTERN),
				mergeQueue(rules),
				workflows(rules),
				workflowsSkippedOnCreate(rules),
				filePathRestrictions(rules),
				filePathRestrictionsIgnoredPaths(rules),
				maxFilePathLength(rules),
				fileExtensionRestrictions(rules),
				maxFileSize(rules),
				maxFileSizeIgnoredPaths(rules),
				rules.get(
						RulesetRuleType.CODE_QUALITY
				) instanceof Rule.CodeQuality cq && cq.parameters() != null
						? ConfigSpelling.of(cq.parameters().severity())
						: null,
				codeCoverage(rules),
				copilotCodeReview(rules),
				rules.containsKey(RulesetRuleType.LICENSE_COMPLIANCE_SCANNING),
				unknownRules(response),
				bypassActors(response),
				unknownBypassActors(response),
				conditions == null ? RepositoryCondition.NONE
						: repositoryCondition(conditions, repositoryNames),
				unread
		);
	}

	private static Set<String> unknownRules(RulesetDetailsResponse ruleset) {
		if (ruleset.rules() == null) {
			return Set.of();
		}
		var unwritable = ruleset.rules()
				.stream()
				.filter(Rule.Unknown.class::isInstance)
				.map(
						r -> Objects.requireNonNullElse(
								((Rule.Unknown) r).rawType(),
								"unknown"
						)
				)
				.collect(Collectors.toCollection(HashSet::new));
		unwritable.addAll(
				RepeatedRules.of(
						ruleset.rules()
								.stream()
								.map(Rule::type)
								.filter(Objects::nonNull)
								.map(
										type -> type.name()
												.toLowerCase(Locale.ROOT)
								)
								.toList()
				)
		);
		return unwritable;
	}

	/** The first of each type; {@link #unknownRules} tells of any other. */
	private static Map<RulesetRuleType, Rule> rulesByType(
			RulesetDetailsResponse ruleset
	) {
		if (ruleset.rules() == null) {
			return Map.of();
		}
		return ruleset.rules()
				.stream()
				.filter(r -> r.type() != null)
				.collect(Collectors.toMap(Rule::type, r -> r, (a, _) -> a));
	}

	private static Set<String> patterns(@Nullable List<String> patterns) {
		return patterns == null ? Set.of() : new HashSet<>(patterns);
	}

	private static RepositoryCondition repositoryCondition(
			RulesetDetailsResponse.Conditions conditions,
			Map<Long, String> repositoryNames
	) {
		var byName = conditions.repositoryName();
		var byId = conditions.repositoryId();
		var byProperty = conditions.repositoryProperty();
		return new RepositoryCondition(
				byName == null ? null
						: byName(
								byName.include(),
								byName.exclude(),
								byName.isProtected(),
								repositoryNames.values()
						),
				byId == null ? null
						: selectedRepositories(
								byId.repositoryIds(),
								repositoryNames
						),
				byProperty == null ? null
						: new RepositoryCondition.ByProperty(
								properties(byProperty.include()),
								properties(byProperty.exclude())
						)
		);
	}

	private static RepositoryCondition.Selected selectedRepositories(
			@Nullable List<Long> ids,
			Map<Long, String> repositoryNames
	) {
		if (ids == null) {
			return new RepositoryCondition.Selected(Set.of(), null);
		}
		var names = new HashSet<String>();
		var unnamed = new HashSet<Long>();
		for (Long id : ids) {
			String name = repositoryNames.get(id);
			if (name == null) {
				unnamed.add(id);
			} else {
				names.add(name);
			}
		}
		return new RepositoryCondition.Selected(names, unnamed);
	}

	private static Set<RepositoryCondition.Property> properties(
			@Nullable List<RulesetDetailsResponse.Conditions.RepositoryProperty.PropertyCondition> conditions
	) {
		if (conditions == null) {
			return Set.of();
		}
		return conditions.stream()
				.map(c -> property(c.name(), c.propertyValues(), c.source()))
				.collect(Collectors.toSet());
	}

	private static boolean updateAllowsFetchAndMerge(
			Map<RulesetRuleType, Rule> rules
	) {
		return rules.get(RulesetRuleType.UPDATE) instanceof Rule.Update update
				&& update.parameters() != null
				&& Boolean.TRUE.equals(
						update.parameters().updateAllowsFetchAndMerge()
				);
	}

	private static boolean strictStatusChecks(
			Map<RulesetRuleType, Rule> rules
	) {
		return rules.get(
				RulesetRuleType.REQUIRED_STATUS_CHECKS
		) instanceof Rule.RequiredStatusChecks rsc
				&& rsc.parameters() != null
				&& Boolean.TRUE.equals(
						rsc.parameters().strictRequiredStatusChecksPolicy()
				);
	}

	private static boolean statusChecksSkippedOnCreate(
			Map<RulesetRuleType, Rule> rules
	) {
		return rules.get(
				RulesetRuleType.REQUIRED_STATUS_CHECKS
		) instanceof Rule.RequiredStatusChecks rsc && rsc.parameters() != null
				&& Boolean.TRUE.equals(rsc.parameters().doNotEnforceOnCreate());
	}

	private static Set<StatusCheck> statusChecks(
			Map<RulesetRuleType, Rule> rules
	) {
		if (!(rules.get(
				RulesetRuleType.REQUIRED_STATUS_CHECKS
		) instanceof Rule.RequiredStatusChecks rsc)) {
			return Set.of();
		}
		var parameters = rsc.parameters();
		var checks = parameters == null ? null
				: parameters.requiredStatusChecks();
		if (checks == null) {
			return Set.of();
		}
		return checks.stream()
				.map(sc -> new StatusCheck(sc.context(), sc.integrationId()))
				.collect(Collectors.toSet());
	}

	/**
	 * GitHub returns every parameter of a pull_request rule, so a missing one
	 * is read as the default it would have been created with.
	 */
	private static ActualRuleset.@Nullable PullRequest pullRequest(
			Map<RulesetRuleType, Rule> rules
	) {
		if (!(rules.get(
				RulesetRuleType.PULL_REQUEST
		) instanceof Rule.PullRequest pr)) {
			return null;
		}
		var p = pr.parameters();
		if (p == null) {
			return new ActualRuleset.PullRequest(
					0,
					false,
					false,
					false,
					true,
					false,
					Set.of(),
					false,
					Set.of(),
					Set.of()
			);
		}
		Integer reviewCount = p.requiredApprovingReviewCount();
		var dismissal = p.dismissalRestriction();
		return new ActualRuleset.PullRequest(
				reviewCount == null ? 0 : reviewCount,
				Boolean.TRUE.equals(p.dismissStaleReviewsOnPush()),
				Boolean.TRUE.equals(p.requireCodeOwnerReview()),
				Boolean.TRUE.equals(p.requireLastPushApproval()),
				!Boolean.FALSE
						.equals(p.requireExtraApprovalForUnattributedChanges()),
				Boolean.TRUE.equals(p.requiredReviewThreadResolution()),
				patterns(p.allowedMergeMethods()),
				dismissal != null && Boolean.TRUE.equals(dismissal.enabled()),
				dismissalActors(dismissal),
				requiredReviewers(p.requiredReviewers())
		);
	}

	private static Set<ActualRuleset.DismissalActor> dismissalActors(
			Rule.PullRequest.@Nullable DismissalRestriction dismissal
	) {
		var actors = dismissal == null ? null : dismissal.allowedActors();
		if (actors == null) {
			return Set.of();
		}
		return actors.stream()
				.map(
						a -> new ActualRuleset.DismissalActor(
								ConfigSpelling.of(a.type()),
								a.id()
						)
				)
				.collect(Collectors.toSet());
	}

	/**
	 * GraphQL names a reviewer by node id, so a ruleset it answered with
	 * reviewers is read again over REST before it gets here — see
	 * {@code RepositoryStateReader.rulesets}.
	 */
	private static Set<ActualRuleset.RequiredReviewer> requiredReviewers(
			@Nullable List<Rule.PullRequest.RequiredReviewer> reviewers
	) {
		if (reviewers == null) {
			return Set.of();
		}
		return reviewers.stream()
				.map(
						r -> new ActualRuleset.RequiredReviewer(
								Objects.requireNonNull(
										r.reviewer(),
										"a required reviewer without a team: the GraphQL answer was not re-read over REST"
								).id(),
								patterns(r.filePatterns()),
								orZero(r.minimumApprovals())
						)
				)
				.collect(Collectors.toSet());
	}

	private static ActualRuleset.@Nullable CodeCoverage codeCoverage(
			Map<RulesetRuleType, Rule> rules
	) {
		if (!(rules.get(
				RulesetRuleType.CODE_COVERAGE
		) instanceof Rule.CodeCoverage cc)) {
			return null;
		}
		var p = cc.parameters();
		return p == null ? new ActualRuleset.CodeCoverage(null, null)
				: new ActualRuleset.CodeCoverage(
						p.maxCoverageDrop(),
						p.minimumCoverage()
				);
	}

	/** A parameter GitHub omits reads as false, the schema's default. */
	private static ActualRuleset.@Nullable CopilotCodeReview copilotCodeReview(
			Map<RulesetRuleType, Rule> rules
	) {
		if (!(rules.get(
				RulesetRuleType.COPILOT_CODE_REVIEW
		) instanceof Rule.CopilotCodeReview ccr)) {
			return null;
		}
		var p = ccr.parameters();
		return new ActualRuleset.CopilotCodeReview(
				p != null && Boolean.TRUE.equals(p.reviewOnPush()),
				p != null && Boolean.TRUE.equals(p.reviewDraftPullRequests())
		);
	}

	private static ActualRuleset.@Nullable MergeQueue mergeQueue(
			Map<RulesetRuleType, Rule> rules
	) {
		if (!(rules
				.get(RulesetRuleType.MERGE_QUEUE) instanceof Rule.MergeQueue mq)
				|| mq.parameters() == null) {
			return null;
		}
		var p = mq.parameters();
		return new ActualRuleset.MergeQueue(
				orZero(p.checkResponseTimeoutMinutes()),
				p.groupingStrategy(),
				orZero(p.maxEntriesToBuild()),
				orZero(p.maxEntriesToMerge()),
				p.mergeMethod(),
				orZero(p.minEntriesToMerge()),
				orZero(p.minEntriesToMergeWaitMinutes())
		);
	}

	private static int orZero(@Nullable Integer value) {
		return value == null ? 0 : value;
	}

	private static Set<ActualRuleset.Workflow> workflows(
			Map<RulesetRuleType, Rule> rules
	) {
		if (rules.get(RulesetRuleType.WORKFLOWS) instanceof Rule.Workflows w
				&& w.parameters() != null
				&& w.parameters().workflows() != null) {
			return w.parameters()
					.workflows()
					.stream()
					.map(
							wf -> new ActualRuleset.Workflow(
									wf.path(),
									wf.repositoryId() == null ? 0
											: wf.repositoryId(),
									wf.ref(),
									wf.sha()
							)
					)
					.collect(Collectors.toSet());
		}
		return Set.of();
	}

	private static @Nullable Boolean workflowsSkippedOnCreate(
			Map<RulesetRuleType, Rule> rules
	) {
		return rules.get(RulesetRuleType.WORKFLOWS) instanceof Rule.Workflows w
				&& !workflows(rules).isEmpty()
						? w.parameters().doNotEnforceOnCreate()
						: null;
	}

	private static Set<String> filePathRestrictions(
			Map<RulesetRuleType, Rule> rules
	) {
		return rules.get(
				RulesetRuleType.FILE_PATH_RESTRICTION
		) instanceof Rule.FilePathRestriction r && r.parameters() != null
				? patterns(r.parameters().restrictedFilePaths())
				: Set.of();
	}

	private static Set<String> filePathRestrictionsIgnoredPaths(
			Map<RulesetRuleType, Rule> rules
	) {
		return rules.get(
				RulesetRuleType.FILE_PATH_RESTRICTION
		) instanceof Rule.FilePathRestriction r && r.parameters() != null
				? patterns(r.parameters().ignoredFilePaths())
				: Set.of();
	}

	private static Set<String> fileExtensionRestrictions(
			Map<RulesetRuleType, Rule> rules
	) {
		return rules.get(
				RulesetRuleType.FILE_EXTENSION_RESTRICTION
		) instanceof Rule.FileExtensionRestriction r && r.parameters() != null
				? patterns(r.parameters().restrictedFileExtensions())
				: Set.of();
	}

	private static @Nullable Integer maxFilePathLength(
			Map<RulesetRuleType, Rule> rules
	) {
		return rules.get(
				RulesetRuleType.MAX_FILE_PATH_LENGTH
		) instanceof Rule.MaxFilePathLength r && r.parameters() != null
				? r.parameters().maxFilePathLength()
				: null;
	}

	private static @Nullable Integer maxFileSize(
			Map<RulesetRuleType, Rule> rules
	) {
		return rules.get(
				RulesetRuleType.MAX_FILE_SIZE
		) instanceof Rule.MaxFileSize r && r.parameters() != null
				? r.parameters().maxFileSize()
				: null;
	}

	private static Set<String> maxFileSizeIgnoredPaths(
			Map<RulesetRuleType, Rule> rules
	) {
		return rules.get(
				RulesetRuleType.MAX_FILE_SIZE
		) instanceof Rule.MaxFileSize r && r.parameters() != null
				? patterns(r.parameters().ignoredFilePaths())
				: Set.of();
	}

	private static Set<ActualRuleset.CodeScanningTool> codeScanningTools(
			Map<RulesetRuleType, Rule> rules
	) {
		if (rules.get(
				RulesetRuleType.CODE_SCANNING
		) instanceof Rule.CodeScanning cs && cs.parameters() != null
				&& cs.parameters().codeScanningTools() != null) {
			return cs.parameters()
					.codeScanningTools()
					.stream()
					.map(
							t -> new ActualRuleset.CodeScanningTool(
									t.tool(),
									ConfigSpelling.of(t.alertsThreshold()),
									ConfigSpelling
											.of(t.securityAlertsThreshold())
							)
					)
					.collect(Collectors.toSet());
		}
		return Set.of();
	}

	private static Set<String> requiredDeployments(
			Map<RulesetRuleType, Rule> rules
	) {
		if (rules.get(
				RulesetRuleType.REQUIRED_DEPLOYMENTS
		) instanceof Rule.RequiredDeployments rd && rd.parameters() != null
				&& rd.parameters().requiredDeploymentEnvironments() != null) {
			return new HashSet<>(
					rd.parameters().requiredDeploymentEnvironments()
			);
		}
		return Set.of();
	}

	/**
	 * The whole of a pattern rule's parameters, not just its text: the operator
	 * and negate flag matter to what the rule actually does, and dropping them
	 * here is what previously left the export with nothing to write back but a
	 * note. A rule present with no parameters reads as absent, matching the
	 * rest of this class's handling of a rule GitHub lists without the fields
	 * it usually carries.
	 */
	private static ActualRuleset.@Nullable RulePattern pattern(
			Map<RulesetRuleType, Rule> rules,
			RulesetRuleType type
	) {
		Rule.PatternParameters p = switch (rules.get(type)) {
		case Rule.CommitMessagePattern r -> r.parameters();
		case Rule.CommitAuthorEmailPattern r -> r.parameters();
		case Rule.CommitterEmailPattern r -> r.parameters();
		case Rule.BranchNamePattern r -> r.parameters();
		case Rule.TagNamePattern r -> r.parameters();
		case null, default -> null;
		};
		if (p == null) {
			return null;
		}
		String name = p.name();
		return new ActualRuleset.RulePattern(
				name == null || name.isEmpty() ? null : name,
				Boolean.TRUE.equals(p.negate()),
				ConfigSpelling.of(p.operator()),
				p.pattern()
		);
	}

	/** Null when GitHub withheld the list, so it cannot read as "nobody". */
	private static @Nullable List<ActualRuleset.BypassActor> bypassActors(
			RulesetDetailsResponse ruleset
	) {
		var actors = ruleset.bypassActors();
		if (actors == null) {
			return null;
		}
		return actors.stream()
				.filter(ActualTypes::knowsKindOf)
				.map(ActualTypes::bypassActor)
				.toList();
	}

	private static Set<String> unknownBypassActors(
			RulesetDetailsResponse ruleset
	) {
		var actors = ruleset.bypassActors();
		if (actors == null) {
			return Set.of();
		}
		return actors.stream()
				.filter(a -> !knowsKindOf(a))
				.map(
						a -> a.actorType() == null ? ActualRuleset.UNNAMED_ACTOR
								: bypassActor(a).toString()
				)
				.collect(Collectors.toSet());
	}

	private static ActualRuleset.BypassActor bypassActor(
			RulesetDetailsResponse.BypassActor actor
	) {
		return new ActualRuleset.BypassActor(
				actor.actorType(),
				actor.actorId(),
				ConfigSpelling.of(actor.bypassMode())
		);
	}

	/** Whether the config can declare an actor of this kind. */
	static boolean knowsKindOf(RulesetDetailsResponse.BypassActor actor) {
		return Arrays
				.stream(RulesetDetailsResponse.BypassActor.ActorType.values())
				.map(ConfigSpelling::of)
				.anyMatch(known -> known.equals(actor.actorType()));
	}

	/** What an export of these rulesets would leave out, one reason each. */
	static List<String> unreadParts(List<ActualRuleset> rulesets) {
		var reasons = new ArrayList<String>();
		String withheld = rulesets.stream()
				.filter(r -> r.bypassActors() == null)
				.map(ActualRuleset::name)
				.sorted()
				.collect(Collectors.joining(", "));
		if (!withheld.isEmpty()) {
			reasons.add(
					"GitHub withholds the bypass list of " + withheld
							+ " from a token that cannot edit the ruleset"
			);
		}
		String unknownRules = named(
				rulesets,
				ruleset -> RepeatedRules.unknownIn(ruleset.unknownRules())
		);
		if (!unknownRules.isEmpty()) {
			reasons.add("drifty does not know a rule of " + unknownRules);
		}
		String repeatedRules = named(
				rulesets,
				ruleset -> RepeatedRules.in(ruleset.unknownRules())
		);
		if (!repeatedRules.isEmpty()) {
			reasons.add(
					"a config can declare only one rule of a type, unlike "
							+ repeatedRules
			);
		}
		String unknownActors = named(
				rulesets,
				ruleset -> String.join(
						", ",
						new TreeSet<>(ruleset.unknownBypassActors())
				)
		);
		if (!unknownActors.isEmpty()) {
			reasons.add(
					"drifty does not know a bypass actor of " + unknownActors
			);
		}
		return reasons;
	}

	/**
	 * Why an export leaves out rulesets of an organization, one reason each.
	 */
	static List<String> undeclarableRulesets(List<ActualRuleset> rulesets) {
		return rulesets.stream()
				.filter(r -> r.repositories().undeclarable() != null)
				.map(
						r -> "left out the ruleset " + r.name() + ": "
								+ r.repositories().undeclarable()
				)
				.sorted()
				.toList();
	}

	/** The rulesets with such parts, each as {@code name (part, part)}. */
	private static String named(
			List<ActualRuleset> rulesets,
			Function<ActualRuleset, String> parts
	) {
		return rulesets.stream()
				.filter(r -> !parts.apply(r).isEmpty())
				.map(r -> r.name() + " (" + parts.apply(r) + ")")
				.sorted()
				.collect(Collectors.joining(", "));
	}

	// ─── Branch protection
	// ──────────────────────────────────────────────

	/** Without {@link ActualBranchProtection#beyondRest}. */
	public static ActualBranchProtection branchProtection(
			BranchProtectionResponse response
	) {
		// GitHub omits a section rather than returning it disabled, so every
		// wrapper here is optional.
		return new ActualBranchProtection(
				response.enforceAdmins() != null
						&& response.enforceAdmins().enabled(),
				response.requiredLinearHistory() != null
						&& response.requiredLinearHistory().enabled(),
				response.allowForcePushes() != null
						&& response.allowForcePushes().enabled(),
				response.allowDeletions() != null
						&& response.allowDeletions().enabled(),
				response.blockCreations() != null
						&& response.blockCreations().enabled(),
				response.lockBranch() != null
						&& Boolean.TRUE.equals(response.lockBranch().enabled()),
				response.allowForkSyncing() != null && Boolean.TRUE
						.equals(response.allowForkSyncing().enabled()),
				response.requiredConversationResolution() != null
						&& response.requiredConversationResolution().enabled(),
				response.requiredSignatures() != null
						&& response.requiredSignatures().enabled(),
				response.requiredStatusChecks() != null
						&& response.requiredStatusChecks().strict(),
				protectionStatusChecks(response),
				pullRequestReviews(response),
				restrictions(response)
		);
	}

	/** @param shown null where GraphQL left the rule out */
	static ActualBranchProtection.BeyondRest beyondRest(
			@Nullable ProtectionBeyondRest shown
	) {
		return shown == null
				? ActualBranchProtection.BeyondRest
						.unread("GitHub's GraphQL answer lacks the rule")
				: new ActualBranchProtection.BeyondRest(
						shown.requiresDeployments(),
						shown.deploymentEnvironments(),
						shown.forcePushBypassers(),
						null,
						false,
						null
				);
	}

	/**
	 * GitHub returns required checks either as {@code checks} objects carrying
	 * an app id, or as bare {@code contexts} strings on older protections.
	 */
	private static Set<StatusCheck> protectionStatusChecks(
			BranchProtectionResponse response
	) {
		var rsc = response.requiredStatusChecks();
		if (rsc == null) {
			return Set.of();
		}
		Set<StatusCheck> checks = new HashSet<>();
		if (rsc.checks() != null && !rsc.checks().isEmpty()) {
			for (var check : rsc.checks()) {
				checks.add(new StatusCheck(check.context(), check.appId()));
			}
		} else if (rsc.contexts() != null) {
			for (var context : rsc.contexts()) {
				checks.add(new StatusCheck(context, null));
			}
		}
		return checks;
	}

	private static Optional<ActualBranchProtection.PullRequestReviews> pullRequestReviews(
			BranchProtectionResponse response
	) {
		var rpr = response.requiredPullRequestReviews();
		if (rpr == null) {
			return Optional.empty();
		}
		return Optional.of(
				new ActualBranchProtection.PullRequestReviews(
						rpr.dismissStaleReviews(),
						rpr.requireCodeOwnerReviews(),
						rpr.requiredApprovingReviewCount(),
						rpr.requireLastPushApproval(),
						Optional.ofNullable(rpr.dismissalRestrictions())
								.map(ActualTypes::actors),
						actors(rpr.bypassPullRequestAllowances())
				)
		);
	}

	/**
	 * Logins and slugs out of the user, team and app objects GitHub returns.
	 */
	private static ActualBranchProtection.Actors actors(
			BranchProtectionResponse.@Nullable Actors actors
	) {
		if (actors == null) {
			return ActualBranchProtection.Actors.NONE;
		}
		return new ActualBranchProtection.Actors(
				namesOf(actors.users(), BranchProtectionResponse.User::login),
				namesOf(
						actors.teams(),
						BranchProtectionResponse.Restrictions.Team::slug
				),
				namesOf(
						actors.apps(),
						BranchProtectionResponse.Restrictions.App::slug
				),
				hasUnnamed(actors.users())
		);
	}

	private static Optional<ActualBranchProtection.Restrictions> restrictions(
			BranchProtectionResponse response
	) {
		var restrictions = response.restrictions();
		if (restrictions == null) {
			return Optional.empty();
		}
		return Optional.of(
				new ActualBranchProtection.Restrictions(
						namesOf(
								restrictions.users(),
								BranchProtectionResponse.User::login
						),
						namesOf(
								restrictions.teams(),
								BranchProtectionResponse.Restrictions.Team::slug
						),
						namesOf(
								restrictions.apps(),
								BranchProtectionResponse.Restrictions.App::slug
						),
						hasUnnamed(restrictions.users())
				)
		);
	}

	private static <T> Set<String> namesOf(
			@Nullable List<T> actors,
			Function<T, @Nullable String> name
	) {
		if (actors == null) {
			return Set.of();
		}
		Set<String> names = new HashSet<>();
		for (T actor : actors) {
			String value = name.apply(actor);
			if (value != null) {
				names.add(value);
			}
		}
		return names;
	}

	/** See {@code GraphQlShape.actors}: a user without a login. */
	private static boolean hasUnnamed(
			@Nullable List<BranchProtectionResponse.User> users
	) {
		return users != null
				&& users.stream().anyMatch(user -> user.login() == null);
	}

	static List<ActualRuleset> rulesets(
			List<RulesetDetailsResponse> responses
	) {
		var rulesets = new ArrayList<ActualRuleset>();
		responses.forEach(response -> rulesets.add(ruleset(response)));
		return rulesets;
	}

	// ─── Repository
	// ──────────────────────────────────────────────────────────

	public static ActualRepository repository(
			RepositoryDetailsResponse response
	) {
		return new ActualRepository(
				response.archived(),
				response.owner() != null && response.owner()
						.type() == SimpleUser.UserType.ORGANIZATION,
				// GitHub reports an unset description or homepage as null;
				// the config spells the same thing "".
				Objects.toString(response.description(), ""),
				Objects.toString(response.homepage(), ""),
				response.visibility(),
				response.defaultBranch(),
				response.topics() == null ? List.of() : response.topics(),
				response.hasIssues(),
				response.hasProjects(),
				response.hasWiki(),
				response.hasDiscussions(),
				response.hasPullRequests(),
				ConfigSpelling.of(response.pullRequestCreationPolicy()),
				response.isTemplate(),
				response.allowForking(),
				response.webCommitSignoffRequired(),
				response.allowMergeCommit(),
				response.allowSquashMerge(),
				response.allowRebaseMerge(),
				response.allowAutoMerge(),
				response.allowUpdateBranch(),
				response.deleteBranchOnMerge(),
				response.squashMergeCommitTitle(),
				response.squashMergeCommitMessage(),
				response.mergeCommitTitle(),
				response.mergeCommitMessage()
		);
	}

	/**
	 * GitHub omits the whole {@code security_and_analysis} block for some
	 * repositories and individual toggles for others; both mean off.
	 */
	public static ActualSecurityAndAnalysis securityAndAnalysis(
			RepositoryDetailsResponse response
	) {
		SecurityAndAnalysis sa = response.securityAndAnalysis();
		return new ActualSecurityAndAnalysis(
				enabled(sa, SecurityAndAnalysis::secretScanning),
				enabled(sa, SecurityAndAnalysis::secretScanningPushProtection),
				enabled(
						sa,
						SecurityAndAnalysis::secretScanningNonProviderPatterns
				),
				enabled(sa, SecurityAndAnalysis::secretScanningValidityChecks),
				enabled(sa, SecurityAndAnalysis::advancedSecurity),
				sa == null || sa.codeSecurity() == null ? null
						: SecurityAndAnalysis.isEnabled(sa.codeSecurity()),
				enabled(sa, SecurityAndAnalysis::secretScanningAiDetection),
				enabled(
						sa,
						SecurityAndAnalysis::secretScanningDelegatedAlertDismissal
				),
				enabled(sa, SecurityAndAnalysis::secretScanningDelegatedBypass),
				bypassReviewers(sa)
		);
	}

	public static ActualCodeScanningDefaultSetupOptions codeScanningDefaultSetupOptions(
			CodeScanningDefaultSetupResponse response
	) {
		return new ActualCodeScanningDefaultSetupOptions(
				ConfigSpelling.of(response.querySuite()),
				ConfigSpelling.of(response.threatModel()),
				ConfigSpelling.of(response.runnerType()),
				response.runnerLabel()
		);
	}

	/**
	 * Why GitHub offers this repository none of the
	 * {@code security_and_analysis} toggles, or {@code null} when it may.
	 * <p>
	 * A public repository has them all. A private one has them only under an
	 * organization that pays for them: never under a personal account, and not
	 * where GitHub leaves the section out altogether, which it does for an
	 * account with none of the features. Comparing them anyway read the
	 * schema's {@code secretScanning = true} default as drift on every such
	 * repository, with a {@code --fix} GitHub cannot carry out (issue #202).
	 */
	public static @Nullable String securityAndAnalysisUnavailable(
			RepositoryDetailsResponse response
	) {
		if (response.visibility() == RepositoryVisibility.PUBLIC) {
			return null;
		}
		if (!repository(response).organizationOwned()) {
			return "GitHub offers secret scanning and advanced security on a "
					+ "private repository only to organizations";
		}
		if (response.securityAndAnalysis() == null) {
			return "GitHub reports no security_and_analysis for this private "
					+ "repository: its organization has none of these features";
		}
		return null;
	}

	/**
	 * Whether Dependabot security updates are on — what {@code GET
	 * /repos/\{owner\}/\{repo\}/automated-security-fixes} answers, read off the
	 * details response that carries it instead.
	 */
	public static boolean dependabotSecurityUpdates(
			RepositoryDetailsResponse response
	) {
		return enabled(
				response.securityAndAnalysis(),
				SecurityAndAnalysis::dependabotSecurityUpdates
		);
	}

	private static boolean enabled(
			@Nullable SecurityAndAnalysis sa,
			Function<SecurityAndAnalysis, SecurityAndAnalysis.@Nullable StatusObject> toggle
	) {
		return sa != null && SecurityAndAnalysis.isEnabled(toggle.apply(sa));
	}

	private static List<ActualSecurityAndAnalysis.BypassReviewer> bypassReviewers(
			SecurityAndAnalysis sa
	) {
		var options = sa == null ? null
				: sa.secretScanningDelegatedBypassOptions();
		var reviewers = options == null ? null : options.reviewers();
		if (reviewers == null) {
			return List.of();
		}
		return reviewers.stream()
				.filter(r -> r.reviewerId() != null)
				.map(
						r -> new ActualSecurityAndAnalysis.BypassReviewer(
								ConfigSpelling.of(r.reviewerType()),
								r.reviewerId(),
								// GitHub's documented default.
								Objects.requireNonNullElse(
										ConfigSpelling.of(r.mode()),
										"ALWAYS"
								)
						)
				)
				.toList();
	}

	// ─── Pages
	// ──────────────────────────────────────────────────────────

	/**
	 * The build type comes back as an enum but the config spells it as a
	 * lower-case string, and sites that predate the field have none at all.
	 */
	public static ActualPages pages(PagesResponse response) {
		return new ActualPages(
				ConfigSpelling.of(response.buildType()),
				response.source() == null ? Optional.empty()
						: Optional.of(
								new ActualPages.Source(
										response.source().branch(),
										response.source().path()
								)
						),
				response.httpsEnforced(),
				response.cname() == null ? ""
						: ActualPages.domain(response.cname()),
				response.htmlUrl()
		);
	}

	// ─── Environments
	// ──────────────────────────────────────────────────────────

	/**
	 * GitHub keeps the wait timer and the reviewers in typed entries of the
	 * protection-rules list and leaves the branch policy out entirely when
	 * nothing is set. The custom policies come from their own listing, which
	 * the caller only performs when the environment has them on.
	 */
	public static ActualEnvironment environment(
			EnvironmentDetailsResponse response,
			List<DeploymentBranchPolicyResponse> policies
	) {
		var policy = response.deploymentBranchPolicy();
		var reviewersRule = protectionRule(
				response,
				EnvironmentDetailsResponse.ProtectionRuleType.REQUIRED_REVIEWERS
		);
		return new ActualEnvironment(
				protectionRule(
						response,
						EnvironmentDetailsResponse.ProtectionRuleType.WAIT_TIMER
				).map(EnvironmentDetailsResponse.ProtectionRule::waitTimer)
						.orElse(0),
				reviewersRule.map(
						EnvironmentDetailsResponse.ProtectionRule::preventSelfReview
				).map(Boolean.TRUE::equals).orElse(false),
				response.canAdminsBypass(),
				reviewersRule.map(
						EnvironmentDetailsResponse.ProtectionRule::reviewers
				)
						.orElse(List.of())
						.stream()
						.map(ActualTypes::reviewer)
						.filter(Objects::nonNull)
						.collect(Collectors.toSet()),
				policy != null && policy.protectedBranches(),
				policy != null && policy.customBranchPolicies(),
				policies.stream()
						.map(
								p -> new ActualEnvironment.BranchPolicy(
										p.id(),
										p.type() == BranchPolicyType.TAG ? "tag"
												: "branch",
										p.name()
								)
						)
						.toList()
		);
	}

	public static ActualEnvironment environment(
			EnvironmentDetailsResponse response
	) {
		return environment(response, List.of());
	}

	private static Optional<EnvironmentDetailsResponse.ProtectionRule> protectionRule(
			EnvironmentDetailsResponse response,
			EnvironmentDetailsResponse.ProtectionRuleType type
	) {
		return response.protectionRules()
				.stream()
				.filter(rule -> rule.type() == type)
				.findFirst();
	}

	/**
	 * {@code User:<login>} or {@code Team:<slug>}, which is how the config
	 * names a reviewer; null for a reviewer GitHub returned without either.
	 */
	private static @Nullable String reviewer(
			EnvironmentDetailsResponse.Reviewer r
	) {
		if (r.type() == null || r.reviewer() == null) {
			return null;
		}
		String name = r.type() == EnvironmentReviewerType.TEAM
				? r.reviewer().slug()
				: r.reviewer().login();
		return name == null ? null : reviewerKey(r.type(), name);
	}

	public static String reviewerKey(
			EnvironmentReviewerType type,
			String name
	) {
		return (type == EnvironmentReviewerType.TEAM ? "Team:" : "User:")
				+ name;
	}

	// ─── Secrets and workflow permissions
	// ──────────────────────────────────────────────────────────

	public static ActualSecret secret(Secret response) {
		return new ActualSecret(response.name(), response.updatedAt());
	}

	/**
	 * {@code insecure_ssl} is {@code "1"} for on, and {@code secret} is a
	 * placeholder when one is set — GitHub never returns the value.
	 */
	public static ActualWebhook webhook(WebhookResponse response) {
		var config = response.config();
		return new ActualWebhook(
				response.id(),
				config == null ? null : config.url(),
				config == null || config.contentType() == null ? "form"
						: config.contentType(),
				config != null && "1".equals(config.insecureSsl()),
				response.active(),
				new HashSet<>(response.events()),
				config != null && config.secret() != null
						&& !config.secret().isEmpty(),
				response.updatedAt()
		);
	}

	/** Why a config cannot declare all of these, or null where it can. */
	static @Nullable String withoutEvents(List<ActualWebhook> webhooks) {
		String urls = webhooks.stream()
				.filter(webhook -> webhook.events().isEmpty())
				.map(webhook -> String.valueOf(webhook.url()))
				.sorted()
				.collect(Collectors.joining(", "));
		return urls.isEmpty() ? null
				: "no event is set on GitHub for " + urls
						+ ", which a config cannot declare";
	}

	public static ActualAutolink autolink(AutolinkResponse response) {
		return new ActualAutolink(
				response.id(),
				response.keyPrefix(),
				response.urlTemplate(),
				response.isAlphanumeric()
		);
	}

	/**
	 * Why the schema would refuse these autolinks, or null. GitHub makes no
	 * such ones today, but may have some from before.
	 */
	public static @Nullable String undeclarable(
			List<ActualAutolink> autolinks
	) {
		return autolinks.stream()
				.map(autolink -> undeclarable(autolink, autolinks))
				.filter(Objects::nonNull)
				.findFirst()
				.orElse(null);
	}

	/** Likewise for one of them, beside the others GitHub has. */
	private static @Nullable String undeclarable(
			ActualAutolink autolink,
			List<ActualAutolink> all
	) {
		String prefix = autolink.keyPrefix();
		if (prefix.matches(".*[0-9]")) {
			return "a config cannot declare the prefix " + prefix
					+ ", which ends in a digit";
		}
		for (ActualAutolink other : all) {
			if (other.id() != autolink.id()) {
				boolean first = startsWith(other.keyPrefix(), prefix);
				if (first || startsWith(prefix, other.keyPrefix())) {
					return "a config cannot declare the prefixes "
							+ (first ? prefix : other.keyPrefix()) + " and "
							+ (first ? other.keyPrefix() : prefix)
							+ ", which overlap";
				}
			}
		}
		return null;
	}

	/**
	 * Why GitHub would not create this autolink again beside the others it has,
	 * or null. Beyond what the schema refuses, GitHub wants a letter first and
	 * takes few other characters (tried on 2026-12-26).
	 */
	public static @Nullable String unrepeatable(
			ActualAutolink autolink,
			List<ActualAutolink> all
	) {
		String prefix = autolink.keyPrefix();
		if (!prefix.matches("[A-Za-z][A-Za-z0-9.\\-_+=:/#]*")) {
			return "GitHub takes no new autolink with the prefix " + prefix
					+ ": one begins with a letter and holds only letters, digits and .-_+=:/#";
		}
		return undeclarable(autolink, all);
	}

	private static boolean startsWith(String prefix, String start) {
		return prefix.toLowerCase(Locale.ROOT)
				.startsWith(start.toLowerCase(Locale.ROOT));
	}

	/** Likewise for the titles of deploy keys. */
	public static @Nullable String undeclarableTitle(
			List<ActualDeployKey> keys
	) {
		return keys.stream().filter(key -> {
			String title = key.title();
			return title.isBlank() || title.lines().count() > 1
					|| title.codePointCount(0, title.length()) > 255;
		})
				.findFirst()
				.map(
						key -> "a config cannot declare the title of the key with id "
								+ key.id()
								+ ": it is empty, too long or has a line break"
				)
				.orElse(null);
	}

	public static ActualActionsPolicy actionsPolicy(
			ActionsPolicyResponse response
	) {
		return actionsPolicy(response, null);
	}

	/** @param repositoryNames of the organization, by id */
	public static ActualActionsPolicy orgActionsPolicy(
			ActionsPolicyResponse response,
			Map<Long, String> repositoryNames
	) {
		return actionsPolicy(response, repositoryNames);
	}

	private static ActualActionsPolicy actionsPolicy(
			ActionsPolicyResponse response,
			@Nullable Map<Long, String> repositoryNames
	) {
		var conditions = response.conditions();
		var paths = conditions == null ? null : conditions.workflowPath();
		List<String> events = null;
		List<ActionsRule.RestrictActionsActors.Actor> actors = null;
		boolean lockfile = false;
		var unwritable = new ArrayList<String>();
		var types = new ArrayList<String>();
		for (ActionsRule rule : Objects
				.requireNonNullElse(response.rules(), List.<ActionsRule>of())) {
			switch (rule) {
			case ActionsRule.RestrictActionEvents restriction -> {
				types.add("restrict_action_events");
				events = restriction.parameters() == null ? List.of()
						: restriction.parameters().allowedEvents();
			}
			case ActionsRule.RestrictActionsActors restriction -> {
				types.add("restrict_actions_actors");
				actors = restriction.parameters() == null ? List.of()
						: restriction.parameters().allowedActors();
			}
			case ActionsRule.RequireLockfile _ -> {
				types.add("require_lockfile");
				lockfile = true;
			}
			case ActionsRule.Unknown unknown ->
				unwritable.add(String.valueOf(unknown.rawType()));
			}
		}
		unwritable.addAll(RepeatedRules.of(types));
		return new ActualActionsPolicy(
				response.id(),
				response.name(),
				ConfigSpelling.of(response.enforcement()),
				paths == null || paths.include()
						.contains(ActionsPolicyConditions.ALL_WORKFLOWS)
								? List.of()
								: paths.include(),
				paths == null ? List.of() : paths.exclude(),
				events,
				lockfile,
				actors == null ? null
						: actors.stream()
								.map(
										actor -> new ActualActionsPolicy.Actor(
												actor.id(),
												actor.type()
										)
								)
								.toList(),
				unwritable,
				repositoryNames == null ? null
						: repositoryCondition(conditions, repositoryNames)
		);
	}

	private static RepositoryCondition.ByName byName(
			@Nullable List<String> include,
			@Nullable List<String> exclude,
			@Nullable Boolean isProtected,
			Collection<String> repositories
	) {
		var patterns = new HashSet<>(patterns(include));
		patterns.addAll(patterns(exclude));
		return new RepositoryCondition.ByName(
				patterns(include),
				patterns(exclude),
				Boolean.TRUE.equals(isProtected),
				RepositoryCondition.misspelled(patterns, repositories)
		);
	}

	private static RepositoryCondition repositoryCondition(
			@Nullable ActionsPolicyConditions conditions,
			Map<Long, String> repositoryNames
	) {
		if (conditions == null) {
			return RepositoryCondition.NONE;
		}
		var byName = conditions.repositoryName();
		var byId = conditions.repositoryId();
		var byProperty = conditions.repositoryProperty();
		return new RepositoryCondition(
				byName == null ? null
						: byName(
								byName.include(),
								byName.exclude(),
								byName.isProtected(),
								repositoryNames.values()
						),
				byId == null ? null
						: selectedRepositories(
								byId.repositoryIds(),
								repositoryNames
						),
				byProperty == null ? null
						: new RepositoryCondition.ByProperty(
								policyProperties(byProperty.include()),
								policyProperties(byProperty.exclude())
						)
		);
	}

	private static Set<RepositoryCondition.Property> policyProperties(
			@Nullable List<RulesetRequest.Conditions.RepositoryProperty.PropertyCondition> conditions
	) {
		return conditions == null ? Set.of()
				: conditions.stream()
						.map(
								c -> property(
										c.name(),
										c.propertyValues(),
										c.source()
								)
						)
						.collect(Collectors.toSet());
	}

	/** GitHub's default source is "custom". */
	private static RepositoryCondition.Property property(
			String name,
			@Nullable List<String> values,
			@Nullable String source
	) {
		return new RepositoryCondition.Property(
				name,
				patterns(values),
				source == null ? "custom" : source
		);
	}

	public static ActualDeployKey deployKey(DeployKeyResponse response) {
		return new ActualDeployKey(
				response.id(),
				Objects.requireNonNullElse(response.title(), ""),
				publicKey(response),
				response.readOnly(),
				Boolean.FALSE.equals(response.enabled()),
				response.createdAt(),
				response.addedBy(),
				response.lastUsed()
		);
	}

	private static SshPublicKey publicKey(DeployKeyResponse response) {
		try {
			return SshPublicKey.parse(response.key());
		} catch (IllegalArgumentException e) {
			throw new UnreadableAnswerException(
					"GitHub's deploy key " + response.id() + " is "
							+ e.getMessage()
			);
		}
	}

	public static ActualLabel label(LabelResponse response) {
		String description = response.description();
		return new ActualLabel(
				response.name(),
				ActualLabel.color(response.color()),
				description == null ? "" : description,
				response.archivedAt() != null
		);
	}

	// ─── Collaborators, teams and members
	// ──────────────────────────────────────────────────────────

	/**
	 * The permission comes from the booleans, which spell triage and maintain
	 * where the legacy {@code permission} field and {@code role_name} do not
	 * agree with the config's vocabulary. Teams that reach the repository
	 * through the organization or enterprise are not direct grants and are left
	 * out; a response without {@code access_source} predates the field and
	 * lists direct grants only.
	 * <p>
	 * The account that owns the repository is left out as well. {@code
	 * affiliation=direct} still lists a personal account's owner, as admin, and
	 * that grant is the ownership itself: it cannot be granted, changed or
	 * removed. Keeping it made every personal repository drift on an extra
	 * collaborator nobody could act on and wrote the owner into every
	 * repository the export produced (issue #156). An organization login never
	 * appears in the listing, so passing the owner unconditionally is enough.
	 */
	public static ActualCollaborators collaborators(
			List<CollaboratorResponse> collaborators,
			List<RepoTeamResponse> teams,
			String owner
	) {
		var users = new LinkedHashMap<String, String>();
		for (CollaboratorResponse c : collaborators) {
			if (Names.same(c.login(), owner)) {
				continue;
			}
			users.put(
					c.login(),
					permissionLevel(c.permissions(), c.roleName())
			);
		}
		var bySlug = new LinkedHashMap<String, String>();
		for (RepoTeamResponse t : teams) {
			if (t.accessSource() != null
					&& !"direct".equals(t.accessSource())) {
				continue;
			}
			bySlug.put(
					t.slug(),
					permissionLevel(t.permissions(), t.permission())
			);
		}
		return new ActualCollaborators(users, bySlug);
	}

	/**
	 * The booleans have none for {@code moderate} or a custom role, and answer
	 * the nearest level below, so a role they cannot spell goes by its name.
	 */
	private static @Nullable String permissionLevel(
			io.github.arlol.githubcheck.client.@Nullable Permissions permissions,
			@Nullable String role
	) {
		if (role == null) {
			return permissions == null ? null : permissions.level();
		}
		return switch (role) {
		case "read", "pull", "triage", "write", "push", "maintain", "admin" -> {
			if (permissions != null) {
				yield permissions.level();
			}
			yield switch (role) {
			case "read" -> "pull";
			case "write" -> "push";
			default -> role;
			};
		}
		case "moderate" -> Drifty.CollaboratorPermission.MODERATE.toString();
		default -> ActualCollaborators.unknownRole(role);
		};
	}

	/**
	 * The listing with the role of each team in {@code roles} as GitHub names
	 * it when asked for that team alone. A team the listing leaves out has no
	 * access of its own, whatever that answer says.
	 */
	static ActualCollaborators withTeamRoles(
			ActualCollaborators listed,
			Map<String, String> roles
	) {
		Map<String, String> named = Names.map(roles);
		var teams = new LinkedHashMap<String, String>();
		listed.teams().forEach((slug, permission) -> {
			String role = teamRole(named.get(slug));
			teams.put(slug, role == null ? permission : role);
		});
		return new ActualCollaborators(listed.users(), teams);
	}

	/** Null where GitHub names no role. */
	public static @Nullable String teamRole(@Nullable String roleName) {
		return permissionLevel(null, roleName);
	}

	/** Null where GitHub names no role. */
	public static @Nullable String collaboratorRole(
			CollaboratorPermissionResponse response
	) {
		return permissionLevel(null, response.roleName());
	}

	/** Who has a role no config can declare, as the note an export writes. */
	static List<String> unreadRoles(
			ActualCollaborators collaborators,
			boolean organizationOwned
	) {
		return Stream
				.concat(
						collaborators.users().entrySet().stream(),
						collaborators.teams().entrySet().stream()
				)
				.filter(e -> ActualCollaborators.isUnknownRole(e.getValue()))
				.filter(
						e -> !organizationOwned || ActualCollaborators
								.customRole(e.getValue()) == null
				)
				.map(
						e -> e.getKey() + " has the " + e.getValue()
								+ ", which a config cannot declare"
				)
				.sorted()
				.toList();
	}

	public static ActualTeam team(TeamResponse response, TeamMembers members) {
		return new ActualTeam(
				response.id(),
				response.slug(),
				response.name(),
				Objects.toString(response.description(), ""),
				ConfigSpelling.of(response.privacy()),
				ConfigSpelling.of(response.notificationSetting()),
				response.parent() == null ? null : response.parent().slug(),
				logins(members.direct(), TeamMember.Role.MEMBER),
				logins(members.direct(), TeamMember.Role.MAINTAINER),
				Names.without(
						members.ofChildTeams(),
						members.direct()
								.stream()
								.map(TeamMember::login)
								.toList()
				)
		);
	}

	private static Set<String> logins(
			List<TeamMember> members,
			TeamMember.Role role
	) {
		return members.stream()
				.filter(member -> member.role() == role)
				.map(TeamMember::login)
				.collect(Collectors.toSet());
	}

	public static List<ActualOrgMember> orgMembers(
			List<SimpleUser> admins,
			List<SimpleUser> members
	) {
		var result = new ArrayList<ActualOrgMember>();
		for (SimpleUser user : admins) {
			result.add(new ActualOrgMember(user.login(), "admin"));
		}
		for (SimpleUser user : members) {
			result.add(new ActualOrgMember(user.login(), "member"));
		}
		return result;
	}

	// ─── Code security configurations
	// ──────────────────────────────────────────────────────────

	/**
	 * The nineteen toggles land in a map keyed by GitHub's field name; a toggle
	 * the response omits reads as {@code not_set}, which is what GitHub means
	 * by leaving it out. The attached repositories are the ones whose
	 * attachment is in place or under way — a repository GitHub is still
	 * detaching or failed to attach is not one the configuration covers.
	 *
	 * @param defaultForNewRepos from the defaults listing; {@code none} when
	 *                           the configuration is not a default
	 */
	public static ActualCodeSecurityConfiguration codeSecurityConfiguration(
			CodeSecurityConfigurationResponse response,
			@Nullable String defaultForNewRepos,
			List<CodeSecurityRepositoryResponse> repositories
	) {
		var runner = response.codeScanningDefaultSetupOptions();
		var autosubmit = response.dependencyGraphAutosubmitActionOptions();
		var codeScanning = response.codeScanningOptions();
		return new ActualCodeSecurityConfiguration(
				response.id(),
				response.name(),
				response.description() == null ? "" : response.description(),
				settings(response),
				response.enforcement(),
				autosubmit != null
						&& Boolean.TRUE.equals(autosubmit.labeledRunners()),
				runner == null || runner.runnerType() == null ? "not_set"
						: runner.runnerType(),
				runner == null ? null : runner.runnerLabel(),
				codeScanning == null ? null : codeScanning.allowAdvanced(),
				bypassReviewers(
						response.secretScanningDelegatedBypassOptions()
				),
				defaultForNewRepos == null ? "none" : defaultForNewRepos,
				attached(repositories)
		);
	}

	/**
	 * @param defaultForNewRepos null if the defaults were not read
	 * @param repositories       null if they were not read
	 */
	public static ActualGitHubCodeSecurityConfiguration githubCodeSecurityConfiguration(
			CodeSecurityConfigurationResponse response,
			@Nullable String defaultForNewRepos,
			@Nullable List<CodeSecurityRepositoryResponse> repositories
	) {
		return new ActualGitHubCodeSecurityConfiguration(
				response.id(),
				response.name(),
				defaultForNewRepos,
				repositories == null ? null : attached(repositories),
				settings(response),
				Objects.requireNonNullElse(response.enforcement(), "")
		);
	}

	private static Map<String, String> settings(
			CodeSecurityConfigurationResponse response
	) {
		var settings = new LinkedHashMap<String, String>();
		settings.put("advanced_security", response.advancedSecurity());
		settings.put("dependency_graph", response.dependencyGraph());
		settings.put(
				"dependency_graph_autosubmit_action",
				response.dependencyGraphAutosubmitAction()
		);
		settings.put("dependabot_alerts", response.dependabotAlerts());
		settings.put(
				"dependabot_security_updates",
				response.dependabotSecurityUpdates()
		);
		settings.put(
				"dependabot_delegated_alert_dismissal",
				response.dependabotDelegatedAlertDismissal()
		);
		settings.put(
				"dependabot_reachability",
				response.dependabotReachability()
		);
		settings.put(
				"code_scanning_default_setup",
				response.codeScanningDefaultSetup()
		);
		settings.put(
				"code_scanning_delegated_alert_dismissal",
				response.codeScanningDelegatedAlertDismissal()
		);
		settings.put("secret_scanning", response.secretScanning());
		settings.put(
				"secret_scanning_push_protection",
				response.secretScanningPushProtection()
		);
		settings.put(
				"secret_scanning_delegated_bypass",
				response.secretScanningDelegatedBypass()
		);
		settings.put(
				"secret_scanning_validity_checks",
				response.secretScanningValidityChecks()
		);
		settings.put(
				"secret_scanning_non_provider_patterns",
				response.secretScanningNonProviderPatterns()
		);
		settings.put(
				"secret_scanning_generic_secrets",
				response.secretScanningGenericSecrets()
		);
		settings.put(
				"secret_scanning_generic_secrets_push_protection",
				response.secretScanningGenericSecretsPushProtection()
		);
		settings.put(
				"secret_scanning_delegated_alert_dismissal",
				response.secretScanningDelegatedAlertDismissal()
		);
		settings.put(
				"secret_scanning_extended_metadata",
				response.secretScanningExtendedMetadata()
		);
		settings.put(
				"private_vulnerability_reporting",
				response.privateVulnerabilityReporting()
		);
		settings.replaceAll((_, value) -> value == null ? "not_set" : value);
		return settings;
	}

	/**
	 * The repositories GitHub lists under both kinds of configuration, in any
	 * case, such as while one is replacing the other. The schema refuses that.
	 */
	public static Set<String> attachedTwice(
			List<ActualCodeSecurityConfiguration> own,
			List<ActualGitHubCodeSecurityConfiguration> github
	) {
		Set<String> ours = Names.set(
				own.stream()
						.filter(it -> it.undeclarable() == null)
						.flatMap(it -> it.repositories().stream())
						.toList()
		);
		return Names.set(
				github.stream()
						.map(
								ActualGitHubCodeSecurityConfiguration::repositories
						)
						.filter(Objects::nonNull)
						.flatMap(Set::stream)
						.filter(ours::contains)
						.toList()
		);
	}

	private static Set<String> attached(
			List<CodeSecurityRepositoryResponse> repositories
	) {
		return repositories.stream()
				.filter(
						r -> r.repository() != null
								&& r.repository().name() != null
								&& ATTACHED.contains(r.status())
				)
				.map(r -> r.repository().name())
				.collect(Collectors.toSet());
	}

	public static ActualPushProtectionPatterns pushProtectionPatterns(
			PatternConfigurationsResponse response
	) {
		var provider = response.providerPatternOverrides();
		var custom = response.customPatternOverrides();
		return new ActualPushProtectionPatterns(
				response.patternConfigVersion(),
				provider == null ? List.of()
						: provider.stream()
								.map(
										it -> new ActualPushProtectionPatterns.Pattern(
												it.tokenType(),
												it.slug(),
												null,
												it.defaultSetting(),
												it.setting()
										)
								)
								.toList(),
				custom == null ? List.of()
						: custom.stream()
								.map(
										it -> new ActualPushProtectionPatterns.Pattern(
												it.tokenType(),
												it.slug(),
												it.customPatternVersion(),
												it.defaultSetting(),
												it.setting()
										)
								)
								.toList(),
				null
		);
	}

	private static final Set<String> ATTACHED = Set
			.of("attached", "attaching", "enforced", "updating");

	/**
	 * A reviewer without a {@code mode} predates the field; the schema's
	 * default for it is {@code ALWAYS}.
	 */
	private static @Nullable Set<ActualCodeSecurityConfiguration.BypassReviewer> bypassReviewers(
			CodeSecurityConfigurationResponse.SecretScanningDelegatedBypassOptions options
	) {
		if (options == null || options.reviewers() == null) {
			return null;
		}
		return options.reviewers()
				.stream()
				.map(
						r -> new ActualCodeSecurityConfiguration.BypassReviewer(
								r.reviewerType(),
								r.reviewerId(),
								r.mode() == null ? "ALWAYS" : r.mode()
						)
				)
				.collect(Collectors.toSet());
	}

	// ─── Custom properties
	// ──────────────────────────────────────────────────────────

	/**
	 * {@code default_value} is a list for a {@code multi_select} property and a
	 * string otherwise; each lands in its own field. A null description reads
	 * as {@code ""}, and the allowed values as an empty list when absent.
	 */
	public static ActualCustomProperty customProperty(
			CustomPropertyResponse response
	) {
		return new ActualCustomProperty(
				response.propertyName(),
				response.valueType(),
				Boolean.TRUE.equals(response.required()),
				stringValue(response.defaultValue()),
				listValue(response.defaultValue()),
				response.description() == null ? "" : response.description(),
				response.allowedValues() == null ? List.of()
						: response.allowedValues(),
				response.valuesEditableBy(),
				response.regex(),
				response.requireExplicitValues()
		);
	}

	/** Same split: a list value is a {@code multi_select} property's. */
	public static ActualCustomPropertyValue customPropertyValue(
			CustomPropertyValueResponse response
	) {
		return new ActualCustomPropertyValue(
				response.propertyName(),
				stringValue(response.value()),
				listValue(response.value())
		);
	}

	private static @Nullable String stringValue(@Nullable Object value) {
		return value instanceof String s ? s : null;
	}

	private static List<String> listValue(Object value) {
		return value instanceof List<?> list
				? list.stream().map(String::valueOf).toList()
				: List.of();
	}

	public static ActualVariable variable(VariableResponse response) {
		return new ActualVariable(response.name(), response.value());
	}

	public static ActualOrgVariable orgVariable(
			OrgVariableResponse response,
			List<String> selectedRepositories
	) {
		return new ActualOrgVariable(
				response.name(),
				response.value(),
				response.visibility(),
				selectedRepositories
		);
	}

	public static ActualWorkflowPermissions workflowPermissions(
			WorkflowPermissions response
	) {
		return new ActualWorkflowPermissions(
				response.defaultWorkflowPermissions(),
				response.canApprovePullRequestReviews()
		);
	}

	/**
	 * The workflows a config can name: those with a file in
	 * {@code .github/workflows}. GitHub lists others beside them — its own
	 * ({@code dynamic/dependabot/dependabot-updates}, CodeQL default setup,
	 * Pages), those marked deleted, and old ones with an empty path. It also
	 * lists some whose file is gone without saying so:
	 * {@code RepositoryStateReader} drops those.
	 */
	public static List<ActualWorkflow> workflows(
			List<WorkflowResponse> responses
	) {
		return responses.stream()
				.filter(
						workflow -> workflow.state() != WorkflowState.DELETED
								&& workflow.path()
										.startsWith(WORKFLOW_DIRECTORY)
				)
				.map(
						workflow -> new ActualWorkflow(
								workflow.id(),
								workflow.path()
										.substring(WORKFLOW_DIRECTORY.length()),
								workflow.state()
						)
				)
				.toList();
	}

	// ─── Organizations
	// ──────────────────────────────────────────────────────────

	public static ActualOrganization organization(
			OrganizationResponse response
	) {
		return organization(response, permission -> permission);
	}

	/**
	 * @param shownPermission applied to the default repository permission where
	 *                        GitHub shows one
	 */
	static ActualOrganization organization(
			OrganizationResponse response,
			Function<String, @Nullable String> shownPermission
	) {
		var permission = response.defaultRepositoryPermission();
		// No link is null in an owner's answer, and what is hidden is missing.
		var link = response.secretScanningPushProtectionCustomLink();
		// Every organization has one, so none is one GitHub does not show.
		var billingEmail = response.billingEmail();
		return new ActualOrganization(
				text(response.name()),
				text(response.description()),
				text(response.blog()),
				text(response.company()),
				text(response.email()),
				text(response.location()),
				text(response.twitterUsername()),
				flag(response.hasOrganizationProjects()),
				flag(response.hasRepositoryProjects()),
				permission == null ? "" : shownPermission.apply(permission),
				flag(response.membersCanCreateRepositories()),
				flag(response.membersCanCreatePublicRepositories()),
				flag(response.membersCanCreatePrivateRepositories()),
				flag(response.membersCanCreateInternalRepositories()),
				flag(response.membersCanCreatePages()),
				flag(response.membersCanCreatePublicPages()),
				flag(response.membersCanCreatePrivatePages()),
				flag(response.membersCanForkPrivateRepositories()),
				flag(response.webCommitSignoffRequired()),
				flag(response.deployKeysEnabledForRepositories()),
				permission == null && link == null ? null : text(link),
				billingEmail == null || billingEmail.isBlank() ? null
						: billingEmail,
				text(response.defaultRepositoryBranch()),
				flag(response.twoFactorRequirementEnabled()),
				flag(response.membersCanDeleteRepositories()),
				flag(response.membersCanChangeRepoVisibility()),
				flag(response.membersCanInviteOutsideCollaborators()),
				flag(response.membersCanDeleteIssues()),
				flag(response.membersCanCreateTeams()),
				flag(response.membersCanViewDependencyInsights()),
				flag(response.readersCanCreateDiscussions()),
				flag(response.displayCommenterFullNameSettingEnabled())
		);
	}

	private static String text(@Nullable String value) {
		return value == null ? "" : value;
	}

	private static boolean flag(@Nullable Boolean value) {
		return value != null && value;
	}

	/**
	 * What GitHub leaves out stays null here as well, and so does a
	 * {@code false} for the pinning while Actions is off: a repository answers
	 * that whatever is stored (tried on 2026-12-26).
	 *
	 * @param selectedRepositories the names Actions is enabled in, read only
	 *                             under {@code selected}
	 */
	public static ActualOrgActionsPermissions orgActionsPermissions(
			OrgActionsPermissionsResponse response,
			@Nullable SelectedActions selected,
			List<String> selectedRepositories
	) {
		Boolean pinning = response.shaPinningRequired();
		boolean unknown = response
				.enabledRepositories() == ActionsEnabledRepositories.NONE
				&& !flag(pinning);
		return new ActualOrgActionsPermissions(
				response.enabledRepositories(),
				response.allowedActions(),
				unknown ? null : pinning,
				selected == null ? null : selectedActions(selected),
				selectedRepositories
		);
	}

	public static ActualSelectedActions selectedActions(
			SelectedActions response
	) {
		return new ActualSelectedActions(
				response.githubOwnedAllowed(),
				response.verifiedAllowed(),
				response.patternsAllowed()
		);
	}

	/**
	 * What GitHub leaves out stays null rather than reading as {@code false}.
	 * So does the pinning while Actions is off: GitHub answers {@code false}
	 * then, also where it holds {@code true} and applies it once Actions is on
	 * again.
	 */
	public static ActualRepositoryActionsPermissions actionsPermissions(
			RepositoryActionsPermissions response,
			@Nullable SelectedActions selected
	) {
		return new ActualRepositoryActionsPermissions(
				response.enabled(),
				response.allowedActions(),
				response.enabled() ? response.shaPinningRequired() : null,
				selected == null ? null : selectedActions(selected)
		);
	}

	public static ActualArtifactAndLogRetention artifactAndLogRetention(
			ArtifactAndLogRetentionResponse response
	) {
		return new ActualArtifactAndLogRetention(
				response.days(),
				response.maximumAllowedDays()
		);
	}

	public static ActualAiScan aiScan(AiScanSettings response) {
		return new ActualAiScan(
				enabled(response.prScan()),
				enabled(response.repositoryScan())
		);
	}

	/** Without a scan of the whole repository there is no weekly one. */
	public static ActualRepositoryAiScan repositoryAiScan(
			RepositoryAiScanSettings response
	) {
		Boolean repository = enabled(response.repositoryScan());
		Boolean scheduled = enabled(response.scheduledRepositoryScan());
		return new ActualRepositoryAiScan(
				enabled(response.prScan()),
				repository,
				scheduled == null && Boolean.FALSE.equals(repository)
						? Boolean.FALSE
						: scheduled
		);
	}

	private static @Nullable Boolean enabled(
			AiScanSettings.@Nullable Scan scan
	) {
		return scan == null ? null : scan == AiScanSettings.Scan.ENABLED;
	}

	/**
	 * Why the approval for outsiders' pull requests cannot be set, or
	 * {@code null} when it can. A private repository's forks answer to another
	 * endpoint, {@code fork-pr-workflows-private-repos}.
	 */
	public static @Nullable String forkPullRequestApprovalUnavailable(
			RepositoryDetailsResponse details
	) {
		return repository(details).visibility() == RepositoryVisibility.PUBLIC
				? null
				: "GitHub offers this approval on public repositories only";
	}

	public static ActualPrivateForkPullRequestWorkflows privateForkPullRequestWorkflows(
			PrivateForkPullRequestWorkflows response
	) {
		return new ActualPrivateForkPullRequestWorkflows(
				response.runWorkflowsFromForkPullRequests(),
				response.sendWriteTokensToWorkflows(),
				response.sendSecretsAndVariables(),
				response.requireApprovalForForkPrWorkflows()
		);
	}

	public static ActualIssueCreationPolicy issueCreationPolicy(
			RepositorySetting<String> setting
	) {
		return new ActualIssueCreationPolicy(
				setting.repositoryId(),
				issueCreationPolicy(setting.value())
		);
	}

	/** A policy GitHub adds later goes by its own name. */
	public static String issueCreationPolicy(String name) {
		for (IssueCreationPolicy policy : IssueCreationPolicy.values()) {
			if (policy.name().equals(name)) {
				return ConfigSpelling.of(policy);
			}
		}
		return name;
	}

	public static ActualSponsorships sponsorships(
			RepositorySetting<Boolean> setting
	) {
		return new ActualSponsorships(setting.repositoryId(), setting.value());
	}

	/** Not saying whether the default applies is not saying it does. */
	public static ActualOidcSubjectClaim oidcSubjectClaim(
			OidcSubjectClaimResponse response
	) {
		return new ActualOidcSubjectClaim(
				response.useDefault(),
				response.includeClaimKeys(),
				response.useImmutableSubject()
		);
	}

	/** @param org whose repositories a config names without the owner */
	public static ActualDependabotRepositoryAccess dependabotRepositoryAccess(
			String org,
			DependabotRepositoryAccessResponse response
	) {
		var ids = new LinkedHashMap<String, Long>();
		int unnamed = 0;
		for (var repository : response.accessibleRepositories()) {
			if (repository == null) {
				unnamed++;
				continue;
			}
			boolean own = repository.fullName()
					.equalsIgnoreCase(org + "/" + repository.name());
			ids.put(
					own ? repository.name() : repository.fullName(),
					repository.id()
			);
		}
		return new ActualDependabotRepositoryAccess(ids, unnamed);
	}

	public static ActualOrgOidcSubjectClaim orgOidcSubjectClaim(
			OrgOidcSubjectClaim response
	) {
		return new ActualOrgOidcSubjectClaim(
				response.includeClaimKeys(),
				response.useImmutableSubject()
		);
	}

	public static ActualOidcCustomProperties oidcCustomProperties(
			List<OidcCustomPropertyResponse> response
	) {
		var bySource = response.stream()
				.collect(
						Collectors.partitioningBy(
								p -> "enterprise".equals(p.inclusionSource()),
								Collectors.mapping(
										OidcCustomPropertyResponse::customPropertyName,
										Collectors.toList()
								)
						)
				);
		return new ActualOidcCustomProperties(
				bySource.getOrDefault(false, List.of()),
				bySource.getOrDefault(true, List.of())
		);
	}

	public static ActualIssueType issueType(IssueTypeResponse response) {
		return new ActualIssueType(
				response.id(),
				response.name(),
				Objects.requireNonNullElse(response.description(), ""),
				response.color(),
				response.isEnabled()
		);
	}

	public static ActualIssueField issueField(IssueFieldResponse response) {
		return new ActualIssueField(
				response.id(),
				response.name(),
				Objects.requireNonNullElse(response.description(), ""),
				response.dataType(),
				response.visibility(),
				Objects.requireNonNullElse(
						response.options(),
						List.<IssueFieldResponse.Option>of()
				)
						.stream()
						.sorted(
								Comparator.comparing(
										IssueFieldResponse.Option::priority,
										Comparator.nullsLast(
												Comparator.naturalOrder()
										)
								)
						)
						.map(
								option -> new ActualIssueField.Option(
										option.id(),
										option.name(),
										Objects.requireNonNullElse(
												option.description(),
												""
										),
										option.color()
								)
						)
						.toList()
		);
	}

	/** Who has the role through a team only is left to that team. */
	public static ActualOrganizationRole organizationRole(
			OrganizationRolesResponse.Role role,
			List<RoleTeamResponse> teams,
			List<RoleUserResponse> users
	) {
		return new ActualOrganizationRole(
				role.id(),
				role.name(),
				teams.stream()
						.filter(
								team -> team
										.assignment() != RoleAssignment.INDIRECT
						)
						.map(RoleTeamResponse::slug)
						.toList(),
				users.stream()
						.filter(
								user -> user
										.assignment() != RoleAssignment.INDIRECT
						)
						.map(RoleUserResponse::login)
						.toList()
		);
	}

	public static Long actionsCacheRetention(ActionsCacheRetention response) {
		return response.maxCacheRetentionDays();
	}

	public static Long actionsCacheStorage(ActionsCacheStorage response) {
		return response.maxCacheSizeGb();
	}

	public static ActualPullRequestLimit.Cap pullRequestCap(
			PullRequestCreationCapResponse response
	) {
		return new ActualPullRequestLimit.Cap(
				response.enabled(),
				response.maxOpenPullRequests(),
				response.includeDrafts()
		);
	}

	/**
	 * Why outsiders' open pull requests cannot be limited, or {@code null} when
	 * they can. GitHub answers 405 on a private repository: "Interaction limits
	 * are not available for private repositories."
	 */
	public static @Nullable String pullRequestLimitUnavailable(
			RepositoryDetailsResponse details
	) {
		return repository(details).visibility() == RepositoryVisibility.PUBLIC
				? null
				: "GitHub limits pull requests in public repositories only";
	}

	/** Why a repository cannot switch immutable releases off, or null. */
	public static @Nullable String immutableReleasesOffUnavailable(
			ImmutableReleasesResponse response
	) {
		return response.enabled() && response.enforcedByOwner()
				? "the organization enforces immutable releases for this repository"
				: null;
	}

	/** A blank group is no group, as GitHub describes the request. */
	public static ActualDependabotRunner dependabotRunner(
			DependabotRunnerSettingsResponse response
	) {
		List<String> labels = response.runnerLabels();
		String group = response.runnerGroup();
		return new ActualDependabotRunner(
				dependabotRunnerType(response.runnerType()),
				labels == null ? List.of() : labels,
				group == null || group.isBlank() ? null : group
		);
	}

	private static String dependabotRunnerType(String type) {
		String known = ConfigSpelling.of(switch (type) {
		case "standard" -> DependabotRunnerSettingsRequest.RunnerType.STANDARD;
		case "labeled" -> DependabotRunnerSettingsRequest.RunnerType.LABELED;
		default -> null;
		});
		return known != null ? known
				: "\"" + type + "\", which drifty does not know";
	}

	public static ActualCopilotCodeReview copilotCodeReview(
			CopilotCodeReviewResponse response
	) {
		var effort = response.reviewEffort();
		return new ActualCopilotCodeReview(
				Objects.requireNonNullElse(
						effort.configured(),
						ActualCopilotCodeReview.INHERIT
				),
				response.availableReviewEfforts(),
				response.severityFilter(),
				response.customInstructionsEnabled(),
				response.mcpEnabled(),
				response.crossRepoContextEnabled()
		);
	}

	public static ActualOrgCopilotReviewPolicy copilotReviewPolicy(
			CopilotCodeReviewPolicyResponse response
	) {
		return new ActualOrgCopilotReviewPolicy(
				enabled(response.configuredState()),
				enabled(response.effectiveState()),
				Boolean.TRUE.equals(response.editable()),
				response.managedBy()
		);
	}

	public static ActualOrgCopilotReviewEffort copilotReviewEffort(
			CopilotCodeReviewOrgSettingsResponse response
	) {
		var effort = Objects.requireNonNullElseGet(
				response.defaultReviewEffort(),
				() -> new CopilotCodeReviewOrgSettingsResponse.DefaultReviewEffort(
						null,
						null,
						null,
						null
				)
		);
		return new ActualOrgCopilotReviewEffort(
				Objects.requireNonNullElse(
						effort.configured(),
						ActualCopilotCodeReview.INHERIT
				),
				effort.effective(),
				Objects.requireNonNullElse(
						response.availableReviewEfforts(),
						List.of()
				),
				Boolean.TRUE.equals(effort.editable()),
				effort.managedBy()
		);
	}

	/**
	 * GitHub describes plain paths alone in its answer, but takes rules in
	 * other forms too.
	 */
	public static ActualCopilotContentExclusion copilotContentExclusion(
			JsonNode response
	) {
		var rules = new LinkedHashMap<String, List<String>>();
		var unknown = new ArrayList<String>();
		for (var rule : response.properties()) {
			var paths = new ArrayList<String>();
			boolean plain = rule.getValue().isArray();
			for (JsonNode path : rule.getValue()) {
				plain &= path.isTextual();
				paths.add(path.asText());
			}
			if (plain) {
				rules.put(rule.getKey(), paths);
			} else {
				unknown.add(rule.getKey());
			}
		}
		return new ActualCopilotContentExclusion(rules, unknown);
	}

	private static @Nullable Boolean enabled(
			CopilotCodeReviewPolicyRequest.@Nullable State state
	) {
		return state == null ? null
				: state == CopilotCodeReviewPolicyRequest.State.ENABLED;
	}

	public static ActualCodeQuality codeQuality(
			CodeQualitySetupResponse response
	) {
		return new ActualCodeQuality(
				response.state(),
				response.runnerType(),
				response.runnerLabel(),
				response.aiFindingsOption(),
				null
		);
	}

	/**
	 * Why neither sharing the repository's actions, nor the workflows of a
	 * fork's pull request, nor a labeled runner for Dependabot can be set, or
	 * {@code null} when they can. On a public repository GitHub answers 422 for
	 * the first two, since everybody may use its actions and
	 * {@link #forkPullRequestApprovalUnavailable} is about its forks, and
	 * {@code standard} for the third whatever it is told.
	 */
	public static @Nullable String privateActionsUnavailable(
			RepositoryDetailsResponse details
	) {
		return repository(details).visibility() == RepositoryVisibility.PUBLIC
				? "GitHub offers this on private and internal repositories only"
				: null;
	}

	/**
	 * @param selectedRepositories the names the group is visible to, read only
	 *                             under {@code selected} visibility
	 * @param selfHostedRunners    null where they were not read
	 */
	public static ActualRunnerGroup runnerGroup(
			RunnerGroupResponse response,
			List<String> selectedRepositories,
			@Nullable Reading<List<String>> selfHostedRunners
	) {
		String network = response.networkConfigurationId();
		return new ActualRunnerGroup(
				response.id(),
				response.name(),
				response.visibility(),
				Boolean.TRUE.equals(response.isDefault()),
				Boolean.TRUE.equals(response.allowsPublicRepositories()),
				Boolean.TRUE.equals(response.restrictedToWorkflows()),
				new HashSet<>(response.selectedWorkflows()),
				selectedRepositories,
				network != null && !network.isBlank(),
				selfHostedRunners
		);
	}

	/**
	 * GitHub calls {@code token} the default of a login that is not named.
	 *
	 * @param repositoryNames the organization's repositories by id
	 */
	public static ActualPrivateRegistry privateRegistry(
			PrivateRegistryResponse response,
			Map<Long, String> repositoryNames
	) {
		var ids = response.visibility() == SecretVisibility.SELECTED
				? Objects.requireNonNullElse(
						response.selectedRepositoryIds(),
						List.<Long>of()
				) : List.<Long>of();
		var login = new LinkedHashMap<String, @Nullable String>();
		login.put("tenantId", response.tenantId());
		login.put("clientId", response.clientId());
		login.put("awsRegion", response.awsRegion());
		login.put("accountId", response.accountId());
		login.put("roleName", response.roleName());
		login.put("domain", response.domain());
		login.put("domainOwner", response.domainOwner());
		login.put("jfrogOidcProviderName", response.jfrogOidcProviderName());
		login.put("audience", response.audience());
		login.put("identityMappingName", response.identityMappingName());
		login.put("namespace", response.namespace());
		login.put("serviceSlug", response.serviceSlug());
		login.put("apiHost", response.apiHost());
		login.put(
				"workloadIdentityProvider",
				response.workloadIdentityProvider()
		);
		login.put("serviceAccount", response.serviceAccount());
		var given = new LinkedHashMap<String, String>();
		login.forEach((field, value) -> {
			if (value != null && !value.isBlank()) {
				given.put(field, value);
			}
		});
		// GitHub takes it for one that is not given, and may then show it.
		given.remove("apiHost", ActualPrivateRegistry.DEFAULT_API_HOST);
		String username = response.username();
		return new ActualPrivateRegistry(
				response.name(),
				response.updatedAt(),
				response.registryType(),
				Objects.requireNonNullElse(
						response.authType(),
						Drifty.PrivateRegistryAuthType.TOKEN.toString()
				),
				response.url(),
				username == null || username.isBlank() ? null : username,
				Boolean.TRUE.equals(response.replacesBase()),
				response.visibility(),
				ids.stream()
						.map(repositoryNames::get)
						.filter(Objects::nonNull)
						.toList(),
				ids.stream()
						.filter(id -> !repositoryNames.containsKey(id))
						.toList(),
				given
		);
	}

	/** @param groups the names of the runner groups by id */
	public static ActualLargerRunner largerRunner(
			HostedRunnerResponse response,
			Map<Long, String> groups
	) {
		var image = response.imageDetails();
		var size = response.machineSizeDetails();
		Long groupId = response.runnerGroupId();
		return new ActualLargerRunner(
				response.id(),
				response.name(),
				response.status(),
				image == null ? null : image.id(),
				image == null ? null : image.source(),
				image == null
						|| !Drifty.LargerRunnerImageSource.CUSTOM.toString()
								.equals(image.source()) ? null
										: image.version(),
				size == null ? null : size.id(),
				groupId,
				groupId == null ? null : groups.get(groupId),
				response.maximumRunners(),
				response.publicIpEnabled()
		);
	}

	/** Without the enterprise's, which the organization cannot change. */
	public static List<ActualBudget> budgets(
			String org,
			List<OrgBudget> budgets
	) {
		return budgets.stream()
				.filter(
						budget -> !ENTERPRISE_BUDGET_SCOPES.contains(
								Objects.requireNonNullElse(
										budget.budgetScope(),
										""
								)
						)
				)
				.map(budget -> budget(org, budget))
				.toList();
	}

	/** What a write left, or empty where GitHub's answer does not say it. */
	public static Optional<ActualBudget> budget(
			String org,
			BudgetWriteResponse response
	) {
		return Optional.ofNullable(response.budget())
				.filter(
						budget -> budget.id() != null
								&& budget.budgetAmount() != null
								&& budget.preventFurtherUsage() != null
				)
				.map(budget -> budget(org, budget));
	}

	private static ActualBudget budget(String org, OrgBudget budget) {
		String scope = budget.budgetScope();
		String entity = null;
		if ("user".equals(scope)) {
			entity = budget.user();
		} else if ("repository".equals(scope)) {
			entity = budget.budgetEntityName();
			// GitHub's examples have it with the owner and without.
			if (entity != null && entity
					.regionMatches(true, 0, org + "/", 0, org.length() + 1)) {
				entity = entity.substring(org.length() + 1);
			}
		}
		BudgetAlerting alerting = budget.budgetAlerting();
		List<String> recipients = alerting == null ? null
				: alerting.alertRecipients();
		return new ActualBudget(
				budget.id(),
				BudgetTarget.of(budget.budgetProductSku(), scope, entity),
				budget.budgetType(),
				budget.budgetProductSku(),
				scope,
				entity,
				budget.budgetAmount(),
				budget.preventFurtherUsage(),
				alerting == null ? null : alerting.willAlert(),
				recipients == null ? null : Set.copyOf(recipients)
		);
	}

	public static ActualOrgSecret orgSecret(
			OrgSecretResponse response,
			List<String> selectedRepositories
	) {
		return new ActualOrgSecret(
				response.name(),
				response.updatedAt(),
				response.visibility(),
				selectedRepositories
		);
	}

}
