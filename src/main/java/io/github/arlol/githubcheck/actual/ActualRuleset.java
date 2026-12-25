package io.github.arlol.githubcheck.actual;

import java.util.List;
import java.util.Set;

import org.jspecify.annotations.Nullable;

/**
 * A ruleset as it exists on GitHub, flattened to the settings drifty compares.
 * Repository and organization rulesets share the shape; the repository
 * conditions at the end are empty on a repository ruleset, which has none.
 * <p>
 * GitHub returns rulesets as a list of typed rule objects, each with its own
 * nested parameters. Unpicking that shape is the client's job, not the drift
 * comparison's — see {@code ActualTypes}. This record is the vocabulary the
 * comparison works in, so a change to the read path stops at the translator.
 *
 * @param doNotEnforceWorkflowsOnCreate null without a workflows rule, or when
 *                                      GitHub leaves the flag out of it
 * @param unknownRules                  the types of the rules drifty does not
 *                                      know. No update can carry one, and an
 *                                      update replaces every rule.
 * @param bypassActors                  null when GitHub withheld the list,
 *                                      which it does from a token that cannot
 *                                      edit the ruleset; empty means nobody
 * @param unknownBypassActors           the actors of a kind drifty does not
 *                                      know, rendered like the others. No
 *                                      request can name one, so the list is
 *                                      never written while there are any.
 */
public record ActualRuleset(
		long id,
		String name,
		@Nullable String target,
		@Nullable String enforcement,
		Set<String> includePatterns,
		Set<String> excludePatterns,
		boolean creation,
		boolean deletion,
		boolean update,
		boolean updateAllowsFetchAndMerge,
		boolean requiredSignatures,
		boolean requiredLinearHistory,
		boolean noForcePushes,
		boolean strictRequiredStatusChecks,
		boolean doNotEnforceStatusChecksOnCreate,
		Set<StatusCheck> requiredStatusChecks,
		@Nullable PullRequest pullRequest,
		Set<CodeScanningTool> requiredCodeScanningTools,
		Set<String> requiredDeployments,
		@Nullable RulePattern commitMessagePattern,
		@Nullable RulePattern commitAuthorEmailPattern,
		@Nullable RulePattern committerEmailPattern,
		@Nullable RulePattern branchNamePattern,
		@Nullable RulePattern tagNamePattern,
		@Nullable MergeQueue mergeQueue,
		Set<Workflow> workflows,
		@Nullable Boolean doNotEnforceWorkflowsOnCreate,
		Set<String> filePathRestrictions,
		Set<String> filePathRestrictionsIgnoredPaths,
		@Nullable Integer maxFilePathLength,
		Set<String> fileExtensionRestrictions,
		@Nullable Integer maxFileSize,
		Set<String> maxFileSizeIgnoredPaths,
		@Nullable String codeQualitySeverity,
		@Nullable CodeCoverage codeCoverage,
		@Nullable CopilotCodeReview copilotCodeReview,
		boolean licenseComplianceScanning,
		Set<String> unknownRules,
		@Nullable List<BypassActor> bypassActors,
		Set<String> unknownBypassActors,
		Set<String> repositoryNameInclude,
		Set<String> repositoryNameExclude,
		boolean repositoryNameProtected,
		Set<PropertyCondition> repositoryPropertyInclude,
		Set<PropertyCondition> repositoryPropertyExclude
) {

	/**
	 * A commit message, author email, committer email, branch name or tag name
	 * pattern rule's parameters; null when the rule is absent, the same way
	 * every other rule here reads. {@code operator} is the wire spelling
	 * ({@code starts_with}, {@code regex}, ...), matching how every other
	 * enum-shaped field on this record is compared and exported as a plain
	 * string. A reviewer without a {@code negate} defaults to {@code false},
	 * the schema's own default for the field; a rule without a name has null,
	 * never the empty string.
	 */
	public record RulePattern(
			@Nullable String name,
			boolean negate,
			@Nullable String operator,
			String pattern
	) {
	}

	/**
	 * A tool the code_scanning rule requires results from. Rendered as
	 * {@code <tool>:<alertsThreshold>:<securityAlertsThreshold>} when compared.
	 */
	public record CodeScanningTool(
			String tool,
			@Nullable String alertsThreshold,
			@Nullable String securityAlertsThreshold
	) {

		@Override
		public String toString() {
			return tool + ":" + alertsThreshold + ":" + securityAlertsThreshold;
		}

	}

	/** The pull_request rule's parameters; null when the rule is absent. */
	public record PullRequest(
			int requiredApprovingReviewCount,
			boolean dismissStaleReviewsOnPush,
			boolean requireCodeOwnerReview,
			boolean requireLastPushApproval,
			boolean requireExtraApprovalForUnattributedChanges,
			boolean requiredReviewThreadResolution,
			Set<String> allowedMergeMethods,
			boolean restrictReviewDismissals,
			Set<DismissalActor> reviewDismissalActors,
			Set<RequiredReviewer> requiredReviewers
	) {

		public PullRequest {
			allowedMergeMethods = Set.copyOf(allowedMergeMethods);
			reviewDismissalActors = Set.copyOf(reviewDismissalActors);
			requiredReviewers = Set.copyOf(requiredReviewers);
		}

	}

	/**
	 * An actor allowed to dismiss reviews. Rendered as {@code <type>:<id>} when
	 * compared.
	 *
	 * @param actorType the schema's spelling, e.g. {@code Team}
	 */
	public record DismissalActor(
			@Nullable String actorType,
			long actorId
	) {

		@Override
		public String toString() {
			return actorType + ":" + actorId;
		}

	}

	/**
	 * A team that must review matching files. Rendered as
	 * {@code <teamId>:<minimumApprovals>:<sorted patterns>} when compared.
	 */
	public record RequiredReviewer(
			long teamId,
			Set<String> filePatterns,
			int minimumApprovals
	) {

		public RequiredReviewer {
			filePatterns = Set.copyOf(filePatterns);
		}

		@Override
		public String toString() {
			return teamId + ":" + minimumApprovals + ":"
					+ filePatterns.stream().sorted().toList();
		}

	}

	/** The code_coverage rule's parameters; null when the rule is absent. */
	public record CodeCoverage(
			@Nullable Double maxCoverageDrop,
			@Nullable Double minimumCoverage
	) {
	}

	/**
	 * The copilot_code_review rule's parameters; null when the rule is absent.
	 */
	public record CopilotCodeReview(
			boolean reviewOnPush,
			boolean reviewDraftPullRequests
	) {
	}

	/** The merge_queue rule's parameters; null when the rule is absent. */
	public record MergeQueue(
			int checkResponseTimeoutMinutes,
			String groupingStrategy,
			int maxEntriesToBuild,
			int maxEntriesToMerge,
			String mergeMethod,
			int minEntriesToMerge,
			int minEntriesToMergeWaitMinutes
	) {
	}

	/**
	 * One required workflow. Rendered as
	 * {@code <path>@<ref>#<repositoryId> sha=<sha>} when compared, without the
	 * ref or the sha when none is set.
	 */
	public record Workflow(
			String path,
			long repositoryId,
			@Nullable String ref,
			@Nullable String sha
	) {

		@Override
		public String toString() {
			return path + (ref == null ? "" : "@" + ref) + "#" + repositoryId
					+ (sha == null ? "" : " sha=" + sha);
		}

	}

	/**
	 * A repository property an organization ruleset selects by. Rendered as
	 * {@code <source>:<name>=<values>} when compared.
	 */
	public record PropertyCondition(
			String name,
			Set<String> propertyValues,
			String source
	) {

		public PropertyCondition {
			propertyValues = Set.copyOf(propertyValues);
		}

		@Override
		public String toString() {
			return source + ":" + name + "="
					+ propertyValues.stream().sorted().toList();
		}

	}

	/**
	 * An actor allowed to bypass the ruleset. Rendered as a single string when
	 * compared, so the comparison does not depend on GitHub's field names.
	 *
	 * @param actorType  wire spelling, e.g. {@code Team}
	 * @param actorId    the actor's numeric id; null for an
	 *                   {@code OrganizationAdmin} or {@code DeployKey}
	 * @param bypassMode wire spelling, e.g. {@code pull_request}
	 */
	public record BypassActor(
			@Nullable String actorType,
			@Nullable Long actorId,
			@Nullable String bypassMode
	) {

		@Override
		public String toString() {
			return actorType + ":" + actorId + ":" + bypassMode;
		}

	}

	public ActualRuleset {
		includePatterns = Set.copyOf(includePatterns);
		excludePatterns = Set.copyOf(excludePatterns);
		requiredStatusChecks = Set.copyOf(requiredStatusChecks);
		requiredCodeScanningTools = Set.copyOf(requiredCodeScanningTools);
		requiredDeployments = Set.copyOf(requiredDeployments);
		workflows = Set.copyOf(workflows);
		filePathRestrictions = Set.copyOf(filePathRestrictions);
		filePathRestrictionsIgnoredPaths = Set
				.copyOf(filePathRestrictionsIgnoredPaths);
		maxFileSizeIgnoredPaths = Set.copyOf(maxFileSizeIgnoredPaths);
		fileExtensionRestrictions = Set.copyOf(fileExtensionRestrictions);
		unknownRules = Set.copyOf(unknownRules);
		bypassActors = bypassActors == null ? null : List.copyOf(bypassActors);
		unknownBypassActors = Set.copyOf(unknownBypassActors);
		repositoryNameInclude = Set.copyOf(repositoryNameInclude);
		repositoryNameExclude = Set.copyOf(repositoryNameExclude);
		repositoryPropertyInclude = Set.copyOf(repositoryPropertyInclude);
		repositoryPropertyExclude = Set.copyOf(repositoryPropertyExclude);
	}

}
