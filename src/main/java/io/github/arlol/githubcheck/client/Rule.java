package io.github.arlol.githubcheck.client;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

import org.jspecify.annotations.Nullable;

@JsonTypeInfo(
		use = JsonTypeInfo.Id.NAME,
		property = "type",
		defaultImpl = Rule.Unknown.class,
		visible = true
)
// @formatter:off
@JsonSubTypes({
	@JsonSubTypes.Type(value = Rule.RequiredLinearHistory.class, name = "required_linear_history"),
	@JsonSubTypes.Type(value = Rule.NonFastForward.class, name = "non_fast_forward"),
	@JsonSubTypes.Type(value = Rule.RequiredStatusChecks.class, name = "required_status_checks"),
	@JsonSubTypes.Type(value = Rule.PullRequest.class, name = "pull_request"),
	@JsonSubTypes.Type(value = Rule.CodeScanning.class, name = "code_scanning"),
	@JsonSubTypes.Type(value = Rule.Creation.class, name = "creation"),
	@JsonSubTypes.Type(value = Rule.Update.class, name = "update"),
	@JsonSubTypes.Type(value = Rule.Deletion.class, name = "deletion"),
	@JsonSubTypes.Type(value = Rule.RequiredSignatures.class, name = "required_signatures"),
	@JsonSubTypes.Type(value = Rule.CommitMessagePattern.class, name = "commit_message_pattern"),
	@JsonSubTypes.Type(value = Rule.CommitAuthorEmailPattern.class, name = "commit_author_email_pattern"),
	@JsonSubTypes.Type(value = Rule.CommitterEmailPattern.class, name = "committer_email_pattern"),
	@JsonSubTypes.Type(value = Rule.BranchNamePattern.class, name = "branch_name_pattern"),
	@JsonSubTypes.Type(value = Rule.TagNamePattern.class, name = "tag_name_pattern"),
	@JsonSubTypes.Type(value = Rule.RequiredDeployments.class, name = "required_deployments"),
	@JsonSubTypes.Type(value = Rule.MergeQueue.class, name = "merge_queue"),
	@JsonSubTypes.Type(value = Rule.Workflows.class, name = "workflows"),
	@JsonSubTypes.Type(value = Rule.FilePathRestriction.class, name = "file_path_restriction"),
	@JsonSubTypes.Type(value = Rule.MaxFilePathLength.class, name = "max_file_path_length"),
	@JsonSubTypes.Type(value = Rule.FileExtensionRestriction.class, name = "file_extension_restriction"),
	@JsonSubTypes.Type(value = Rule.MaxFileSize.class, name = "max_file_size"),
	@JsonSubTypes.Type(value = Rule.CodeQuality.class, name = "code_quality"),
	@JsonSubTypes.Type(value = Rule.CodeCoverage.class, name = "code_coverage"),
	@JsonSubTypes.Type(value = Rule.CopilotCodeReview.class, name = "copilot_code_review"),
	@JsonSubTypes.Type(value = Rule.LicenseComplianceScanning.class, name = "license_compliance_scanning"),
})
// @formatter:on
public sealed interface Rule permits Rule.RequiredLinearHistory,
		Rule.NonFastForward, Rule.RequiredStatusChecks, Rule.PullRequest,
		Rule.CodeScanning, Rule.Creation, Rule.Update, Rule.Deletion,
		Rule.RequiredSignatures, Rule.CommitMessagePattern,
		Rule.CommitAuthorEmailPattern, Rule.CommitterEmailPattern,
		Rule.BranchNamePattern, Rule.TagNamePattern, Rule.RequiredDeployments,
		Rule.MergeQueue, Rule.Workflows, Rule.FilePathRestriction,
		Rule.MaxFilePathLength, Rule.FileExtensionRestriction, Rule.MaxFileSize,
		Rule.CodeQuality, Rule.CodeCoverage, Rule.CopilotCodeReview,
		Rule.LicenseComplianceScanning, Rule.Unknown {

	@JsonIgnore
	@Nullable
	RulesetRuleType type();

	record RequiredLinearHistory(
	) implements Rule {

		public @Nullable RulesetRuleType type() {
			return RulesetRuleType.REQUIRED_LINEAR_HISTORY;
		}

	}

	record NonFastForward(
	) implements Rule {

		public RulesetRuleType type() {
			return RulesetRuleType.NON_FAST_FORWARD;
		}

	}

	record RequiredStatusChecks(
			Parameters parameters
	) implements Rule {

		public RulesetRuleType type() {
			return RulesetRuleType.REQUIRED_STATUS_CHECKS;
		}

		@JsonInclude(JsonInclude.Include.NON_NULL)
		public record Parameters(
				@JsonProperty(
						required = true
				) @Nullable List<StatusCheck> requiredStatusChecks,
				@JsonProperty(
						required = true
				) @Nullable Boolean strictRequiredStatusChecksPolicy,
				@Nullable Boolean doNotEnforceOnCreate
		) {

			public Parameters {
				requiredStatusChecks = requiredStatusChecks == null ? null
						: List.copyOf(requiredStatusChecks);
			}

			public Parameters(
					@Nullable List<StatusCheck> requiredStatusChecks,
					@Nullable Boolean strictRequiredStatusChecksPolicy
			) {
				this(
						requiredStatusChecks,
						strictRequiredStatusChecksPolicy,
						null
				);
			}

		}

	}

	record PullRequest(
			Parameters parameters
	) implements Rule {

		public RulesetRuleType type() {
			return RulesetRuleType.PULL_REQUEST;
		}

		@JsonInclude(JsonInclude.Include.NON_NULL)
		public record Parameters(
				@Nullable Integer requiredApprovingReviewCount,
				@Nullable Boolean dismissStaleReviewsOnPush,
				@Nullable Boolean requireCodeOwnerReview,
				@Nullable Boolean requireLastPushApproval,
				@Nullable Boolean requireExtraApprovalForUnattributedChanges,
				@Nullable Boolean requiredReviewThreadResolution,
				@Nullable List<String> allowedMergeMethods,
				@Nullable DismissalRestriction dismissalRestriction,
				@Nullable List<RequiredReviewer> requiredReviewers
		) {

			public Parameters {
				allowedMergeMethods = allowedMergeMethods == null ? null
						: List.copyOf(allowedMergeMethods);
				requiredReviewers = requiredReviewers == null ? null
						: List.copyOf(requiredReviewers);
			}

			public Parameters(
					@Nullable Integer requiredApprovingReviewCount,
					@Nullable Boolean dismissStaleReviewsOnPush,
					@Nullable Boolean requireCodeOwnerReview,
					@Nullable Boolean requireLastPushApproval,
					@Nullable Boolean requireExtraApprovalForUnattributedChanges,
					@Nullable Boolean requiredReviewThreadResolution,
					@Nullable List<String> allowedMergeMethods
			) {
				this(
						requiredApprovingReviewCount,
						dismissStaleReviewsOnPush,
						requireCodeOwnerReview,
						requireLastPushApproval,
						requireExtraApprovalForUnattributedChanges,
						requiredReviewThreadResolution,
						allowedMergeMethods,
						null,
						null
				);
			}

			public Parameters(
					Integer requiredApprovingReviewCount,
					Boolean dismissStaleReviewsOnPush,
					Boolean requireCodeOwnerReview,
					Boolean requireLastPushApproval
			) {
				this(
						requiredApprovingReviewCount,
						dismissStaleReviewsOnPush,
						requireCodeOwnerReview,
						requireLastPushApproval,
						null,
						null,
						null
				);
			}

		}

		/**
		 * {@code dismissal_restriction}. GraphQL names the actors by node id,
		 * so its answer carries {@code enabled} alone and the reader asks REST
		 * for the actors.
		 */
		@JsonInclude(JsonInclude.Include.NON_NULL)
		public record DismissalRestriction(
				@Nullable Boolean enabled,
				@Nullable List<Actor> allowedActors
		) {

			public DismissalRestriction {
				allowedActors = allowedActors == null ? null
						: List.copyOf(allowedActors);
			}

			public record Actor(
					Long id,
					ActorType type
			) {

				public enum ActorType {
					@JsonProperty("User")
					USER, @JsonProperty("Team")
					TEAM, @JsonProperty("IntegrationInstallation")
					INTEGRATION_INSTALLATION, @JsonProperty("RepositoryRole")
					REPOSITORY_ROLE
				}

			}

		}

		/**
		 * One of {@code required_reviewers}. GraphQL names the team by node id,
		 * so its answer carries no {@code reviewer} and the reader asks REST
		 * for it.
		 */
		@JsonInclude(JsonInclude.Include.NON_NULL)
		public record RequiredReviewer(
				@Nullable List<String> filePatterns,
				@Nullable Integer minimumApprovals,
				@Nullable Reviewer reviewer
		) {

			public RequiredReviewer {
				filePatterns = filePatterns == null ? null
						: List.copyOf(filePatterns);
			}

			public record Reviewer(
					Long id,
					ReviewerType type
			) {

				public enum ReviewerType {
					@JsonProperty("Team")
					TEAM
				}

			}

		}

	}

	record CodeScanning(
			Parameters parameters
	) implements Rule {

		public RulesetRuleType type() {
			return RulesetRuleType.CODE_SCANNING;
		}

		@JsonInclude(JsonInclude.Include.NON_NULL)
		public record Parameters(
				List<CodeScanningTool> codeScanningTools
		) {

			public Parameters {
				codeScanningTools = codeScanningTools == null ? null
						: List.copyOf(codeScanningTools);
			}

		}

	}

	record Creation(
	) implements Rule {

		public RulesetRuleType type() {
			return RulesetRuleType.CREATION;
		}

	}

	record Deletion(
	) implements Rule {

		public RulesetRuleType type() {
			return RulesetRuleType.DELETION;
		}

	}

	record RequiredSignatures(
	) implements Rule {

		public RulesetRuleType type() {
			return RulesetRuleType.REQUIRED_SIGNATURES;
		}

	}

	record Update(
			Parameters parameters
	) implements Rule {

		public RulesetRuleType type() {
			return RulesetRuleType.UPDATE;
		}

		@JsonInclude(JsonInclude.Include.NON_NULL)
		public record Parameters(
				Boolean updateAllowsFetchAndMerge
		) {
		}

	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	record PatternParameters(
			@Nullable String name,
			Boolean negate,
			@JsonProperty(required = true) RulePatternOperator operator,
			@JsonProperty(required = true) String pattern
	) {
	}

	record CommitMessagePattern(
			PatternParameters parameters
	) implements Rule {

		public RulesetRuleType type() {
			return RulesetRuleType.COMMIT_MESSAGE_PATTERN;
		}

	}

	record CommitAuthorEmailPattern(
			PatternParameters parameters
	) implements Rule {

		public RulesetRuleType type() {
			return RulesetRuleType.COMMIT_AUTHOR_EMAIL_PATTERN;
		}

	}

	record CommitterEmailPattern(
			PatternParameters parameters
	) implements Rule {

		public RulesetRuleType type() {
			return RulesetRuleType.COMMITTER_EMAIL_PATTERN;
		}

	}

	record BranchNamePattern(
			PatternParameters parameters
	) implements Rule {

		public RulesetRuleType type() {
			return RulesetRuleType.BRANCH_NAME_PATTERN;
		}

	}

	record TagNamePattern(
			PatternParameters parameters
	) implements Rule {

		public RulesetRuleType type() {
			return RulesetRuleType.TAG_NAME_PATTERN;
		}

	}

	record RequiredDeployments(
			Parameters parameters
	) implements Rule {

		public RulesetRuleType type() {
			return RulesetRuleType.REQUIRED_DEPLOYMENTS;
		}

		@JsonInclude(JsonInclude.Include.NON_NULL)
		public record Parameters(
				List<String> requiredDeploymentEnvironments
		) {

			public Parameters {
				requiredDeploymentEnvironments = requiredDeploymentEnvironments == null
						? null
						: List.copyOf(requiredDeploymentEnvironments);
			}

		}

	}

	record MergeQueue(
			Parameters parameters
	) implements Rule {

		public RulesetRuleType type() {
			return RulesetRuleType.MERGE_QUEUE;
		}

		@JsonInclude(JsonInclude.Include.NON_NULL)
		public record Parameters(
				Integer checkResponseTimeoutMinutes,
				String groupingStrategy,
				Integer maxEntriesToBuild,
				Integer maxEntriesToMerge,
				String mergeMethod,
				Integer minEntriesToMerge,
				Integer minEntriesToMergeWaitMinutes
		) {
		}

	}

	record Workflows(
			Parameters parameters
	) implements Rule {

		public RulesetRuleType type() {
			return RulesetRuleType.WORKFLOWS;
		}

		@JsonInclude(JsonInclude.Include.NON_NULL)
		public record Parameters(
				@Nullable Boolean doNotEnforceOnCreate,
				List<Workflow> workflows
		) {

			public Parameters {
				workflows = workflows == null ? null : List.copyOf(workflows);
			}

		}

		@JsonInclude(JsonInclude.Include.NON_NULL)
		public record Workflow(
				String path,
				Long repositoryId,
				@Nullable String ref,
				@Nullable String sha
		) {
		}

	}

	record FilePathRestriction(
			Parameters parameters
	) implements Rule {

		public RulesetRuleType type() {
			return RulesetRuleType.FILE_PATH_RESTRICTION;
		}

		public record Parameters(
				List<String> restrictedFilePaths,
				@Nullable List<String> ignoredFilePaths
		) {

			public Parameters {
				restrictedFilePaths = restrictedFilePaths == null ? null
						: List.copyOf(restrictedFilePaths);
				ignoredFilePaths = ignoredFilePaths == null ? null
						: List.copyOf(ignoredFilePaths);
			}

			public Parameters(List<String> restrictedFilePaths) {
				this(restrictedFilePaths, null);
			}

		}

	}

	record MaxFilePathLength(
			Parameters parameters
	) implements Rule {

		public RulesetRuleType type() {
			return RulesetRuleType.MAX_FILE_PATH_LENGTH;
		}

		public record Parameters(
				Integer maxFilePathLength
		) {
		}

	}

	record FileExtensionRestriction(
			Parameters parameters
	) implements Rule {

		public RulesetRuleType type() {
			return RulesetRuleType.FILE_EXTENSION_RESTRICTION;
		}

		public record Parameters(
				List<String> restrictedFileExtensions
		) {

			public Parameters {
				restrictedFileExtensions = restrictedFileExtensions == null
						? null
						: List.copyOf(restrictedFileExtensions);
			}

		}

	}

	record MaxFileSize(
			Parameters parameters
	) implements Rule {

		public RulesetRuleType type() {
			return RulesetRuleType.MAX_FILE_SIZE;
		}

		public record Parameters(
				Integer maxFileSize,
				@Nullable List<String> ignoredFilePaths
		) {

			public Parameters {
				ignoredFilePaths = ignoredFilePaths == null ? null
						: List.copyOf(ignoredFilePaths);
			}

			public Parameters(Integer maxFileSize) {
				this(maxFileSize, null);
			}

		}

	}

	record CodeQuality(
			Parameters parameters
	) implements Rule {

		public RulesetRuleType type() {
			return RulesetRuleType.CODE_QUALITY;
		}

		public record Parameters(
				Severity severity
		) {
		}

		public enum Severity {
			@JsonProperty("errors")
			ERRORS, @JsonProperty("warnings")
			WARNINGS, @JsonProperty("notes")
			NOTES, @JsonProperty("all")
			ALL
		}

	}

	record CodeCoverage(
			Parameters parameters
	) implements Rule {

		public RulesetRuleType type() {
			return RulesetRuleType.CODE_COVERAGE;
		}

		@JsonInclude(JsonInclude.Include.NON_NULL)
		public record Parameters(
				@Nullable Double maxCoverageDrop,
				@Nullable Double minimumCoverage
		) {
		}

	}

	record CopilotCodeReview(
			Parameters parameters
	) implements Rule {

		public RulesetRuleType type() {
			return RulesetRuleType.COPILOT_CODE_REVIEW;
		}

		@JsonInclude(JsonInclude.Include.NON_NULL)
		public record Parameters(
				@Nullable Boolean reviewOnPush,
				@Nullable Boolean reviewDraftPullRequests
		) {
		}

	}

	record LicenseComplianceScanning(
	) implements Rule {

		public RulesetRuleType type() {
			return RulesetRuleType.LICENSE_COMPLIANCE_SCANNING;
		}

	}

	record Unknown(
			@JsonProperty("type") @Nullable String rawType
	) implements Rule {

		public @Nullable RulesetRuleType type() {
			return null;
		}

	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	record StatusCheck(
			@JsonProperty(required = true) String context,
			@Nullable Integer integrationId
	) {
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	record CodeScanningTool(
			String tool,
			AlertsThreshold alertsThreshold,
			SecurityAlertsThreshold securityAlertsThreshold
	) {
	}

	enum AlertsThreshold {
		@JsonProperty("none")
		NONE, @JsonProperty("errors")
		ERRORS, @JsonProperty("errors_and_warnings")
		ERRORS_AND_WARNINGS, @JsonProperty("all")
		ALL
	}

	enum SecurityAlertsThreshold {
		@JsonProperty("none")
		NONE, @JsonProperty("critical")
		CRITICAL, @JsonProperty("high_or_higher")
		HIGH_OR_HIGHER, @JsonProperty("medium_or_higher")
		MEDIUM_OR_HIGHER, @JsonProperty("all")
		ALL
	}

}
