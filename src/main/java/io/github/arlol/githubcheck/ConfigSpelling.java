package io.github.arlol.githubcheck;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.client.ActionsAccessLevel;
import io.github.arlol.githubcheck.client.ActionsEnabledRepositories;
import io.github.arlol.githubcheck.client.AllowedActions;
import io.github.arlol.githubcheck.client.CodeQualitySetupRequest;
import io.github.arlol.githubcheck.client.CodeScanningDefaultSetupResponse;
import io.github.arlol.githubcheck.client.CopilotCodeReviewRequest;
import io.github.arlol.githubcheck.client.DependabotRunnerSettingsRequest;
import io.github.arlol.githubcheck.client.ForkPullRequestApproval;
import io.github.arlol.githubcheck.client.IssueCreationPolicy;
import io.github.arlol.githubcheck.client.IssueFieldDataType;
import io.github.arlol.githubcheck.client.IssueFieldVisibility;
import io.github.arlol.githubcheck.client.IssueTypeColor;
import io.github.arlol.githubcheck.client.PagesBuildType;
import io.github.arlol.githubcheck.client.PullRequestCreationPolicy;
import io.github.arlol.githubcheck.client.RepositoryVisibility;
import io.github.arlol.githubcheck.client.Rule;
import io.github.arlol.githubcheck.client.RulePatternOperator;
import io.github.arlol.githubcheck.client.RulesetDetailsResponse;
import io.github.arlol.githubcheck.client.RulesetEnforcement;
import io.github.arlol.githubcheck.client.RulesetTarget;
import io.github.arlol.githubcheck.client.SecretVisibility;
import io.github.arlol.githubcheck.client.SecurityAndAnalysis;
import io.github.arlol.githubcheck.client.TeamResponse;
import io.github.arlol.githubcheck.client.WorkflowPermissions;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Spells a client enum the way {@code config/drifty.pkl} declares it. The
 * inverse of {@link PklTypes}, which reads the same unions the other way.
 * <p>
 * Three vocabularies name the same value and only one of them belongs in an
 * exported file or an {@code actual/*} record: the Java constant name
 * ({@code ORGANIZATION_ADMIN}), GitHub's wire spelling ({@code @JsonProperty}),
 * and the schema's own literal ({@code "OrganizationAdmin"}). The export writes
 * the third, because the adopter loads the file back through Pkl; the
 * comparison uses it too, so both sides of a drift are held to the one
 * vocabulary rather than agreeing by coincidence.
 * <p>
 * Every arm answers a {@code Drifty} constant rather than a string, and
 * {@code Drifty.java} is generated from the schema at build time. A misspelling
 * therefore cannot compile, and renaming a union member breaks the build here
 * instead of producing a file that does not evaluate. Two rules this replaced
 * did neither: lower-casing the constant name, which is wrong for 13 of the 111
 * spellings GitHub uses, and seven hand-written tables of string literals.
 */
public final class ConfigSpelling {

	private ConfigSpelling() {
	}

	public static @Nullable String of(@Nullable RulesetTarget value) {
		return value == null ? null : (switch (value) {
		case BRANCH -> Drifty.RulesetTarget.BRANCH;
		case TAG -> Drifty.RulesetTarget.TAG;
		case PUSH -> Drifty.RulesetTarget.PUSH;
		case REPOSITORY -> Drifty.RulesetTarget.REPOSITORY;
		}).toString();
	}

	public static @Nullable String of(@Nullable RulesetEnforcement value) {
		return value == null ? null : (switch (value) {
		case ACTIVE -> Drifty.RulesetEnforcement.ACTIVE;
		case EVALUATE -> Drifty.RulesetEnforcement.EVALUATE;
		case DISABLED -> Drifty.RulesetEnforcement.DISABLED;
		}).toString();
	}

	public static @Nullable String of(@Nullable RulePatternOperator value) {
		return value == null ? null : (switch (value) {
		case STARTS_WITH -> Drifty.PatternOperator.STARTS_WITH;
		case ENDS_WITH -> Drifty.PatternOperator.ENDS_WITH;
		case CONTAINS -> Drifty.PatternOperator.CONTAINS;
		case REGEX -> Drifty.PatternOperator.REGEX;
		}).toString();
	}

	public static @Nullable String of(Rule.@Nullable AlertsThreshold value) {
		return value == null ? null : (switch (value) {
		case NONE -> Drifty.AlertsThreshold.NONE;
		case ERRORS -> Drifty.AlertsThreshold.ERRORS;
		case ERRORS_AND_WARNINGS -> Drifty.AlertsThreshold.ERRORS_AND_WARNINGS;
		case ALL -> Drifty.AlertsThreshold.ALL;
		}).toString();
	}

	public static @Nullable String of(
			Rule.@Nullable SecurityAlertsThreshold value
	) {
		return value == null ? null : (switch (value) {
		case NONE -> Drifty.SecurityAlertsThreshold.NONE;
		case CRITICAL -> Drifty.SecurityAlertsThreshold.CRITICAL;
		case HIGH_OR_HIGHER -> Drifty.SecurityAlertsThreshold.HIGH_OR_HIGHER;
		case MEDIUM_OR_HIGHER ->
			Drifty.SecurityAlertsThreshold.MEDIUM_OR_HIGHER;
		case ALL -> Drifty.SecurityAlertsThreshold.ALL;
		}).toString();
	}

	public static @Nullable String of(
			Rule.CodeQuality.@Nullable Severity value
	) {
		return value == null ? null : (switch (value) {
		case ERRORS -> Drifty.CodeQualitySeverity.ERRORS;
		case WARNINGS -> Drifty.CodeQualitySeverity.WARNINGS;
		case NOTES -> Drifty.CodeQualitySeverity.NOTES;
		case ALL -> Drifty.CodeQualitySeverity.ALL;
		}).toString();
	}

	public static @Nullable String of(
			Rule.PullRequest.DismissalRestriction.Actor.@Nullable ActorType value
	) {
		return value == null ? null : (switch (value) {
		case USER -> Drifty.DismissalActorType.USER;
		case TEAM -> Drifty.DismissalActorType.TEAM;
		case INTEGRATION_INSTALLATION ->
			Drifty.DismissalActorType.INTEGRATION_INSTALLATION;
		case REPOSITORY_ROLE -> Drifty.DismissalActorType.REPOSITORY_ROLE;
		}).toString();
	}

	public static @Nullable String of(
			RulesetDetailsResponse.BypassActor.@Nullable ActorType value
	) {
		return value == null ? null : (switch (value) {
		case INTEGRATION -> Drifty.ActorType.INTEGRATION;
		case ORGANIZATION_ADMIN -> Drifty.ActorType.ORGANIZATION_ADMIN;
		case REPOSITORY_ROLE -> Drifty.ActorType.REPOSITORY_ROLE;
		case TEAM -> Drifty.ActorType.TEAM;
		case DEPLOY_KEY -> Drifty.ActorType.DEPLOY_KEY;
		case USER -> Drifty.ActorType.USER;
		}).toString();
	}

	public static @Nullable String of(
			RulesetDetailsResponse.BypassActor.@Nullable BypassMode value
	) {
		return value == null ? null : (switch (value) {
		case ALWAYS -> Drifty.BypassMode.ALWAYS;
		case PULL_REQUEST -> Drifty.BypassMode.PULL_REQUEST;
		case EXEMPT -> Drifty.BypassMode.EXEMPT;
		}).toString();
	}

	public static @Nullable String of(
			SecurityAndAnalysis.BypassReviewer.@Nullable ReviewerType value
	) {
		return value == null ? null : (switch (value) {
		case TEAM -> Drifty.SecretScanningBypassReviewerType.TEAM;
		case ROLE -> Drifty.SecretScanningBypassReviewerType.ROLE;
		}).toString();
	}

	public static @Nullable String of(
			SecurityAndAnalysis.BypassReviewer.@Nullable Mode value
	) {
		return value == null ? null : (switch (value) {
		case ALWAYS -> Drifty.SecretScanningBypassReviewerMode.ALWAYS;
		case EXEMPT -> Drifty.SecretScanningBypassReviewerMode.EXEMPT;
		}).toString();
	}

	public static @Nullable String of(TeamResponse.@Nullable Privacy value) {
		return value == null ? null : (switch (value) {
		case CLOSED -> Drifty.TeamPrivacy.CLOSED;
		case SECRET -> Drifty.TeamPrivacy.SECRET;
		}).toString();
	}

	public static @Nullable String of(
			TeamResponse.@Nullable NotificationSetting value
	) {
		return value == null ? null : (switch (value) {
		case NOTIFICATIONS_ENABLED ->
			Drifty.TeamNotificationSetting.NOTIFICATIONS_ENABLED;
		case NOTIFICATIONS_DISABLED ->
			Drifty.TeamNotificationSetting.NOTIFICATIONS_DISABLED;
		}).toString();
	}

	public static @Nullable String of(
			@Nullable ActionsEnabledRepositories value
	) {
		return value == null ? null : (switch (value) {
		case ALL -> Drifty.ActionsEnabledRepositories.ALL;
		case NONE -> Drifty.ActionsEnabledRepositories.NONE;
		case SELECTED -> Drifty.ActionsEnabledRepositories.SELECTED;
		}).toString();
	}

	public static @Nullable String of(@Nullable AllowedActions value) {
		return value == null ? null : (switch (value) {
		case ALL -> Drifty.AllowedActions.ALL;
		case LOCAL_ONLY -> Drifty.AllowedActions.LOCAL_ONLY;
		case SELECTED -> Drifty.AllowedActions.SELECTED;
		}).toString();
	}

	public static @Nullable String of(
			ActionsAccessLevel.@Nullable Level value
	) {
		return value == null ? null : (switch (value) {
		case NONE -> Drifty.ActionsAccessLevel.NONE;
		case USER -> Drifty.ActionsAccessLevel.USER;
		case ORGANIZATION -> Drifty.ActionsAccessLevel.ORGANIZATION;
		case ENTERPRISE -> Drifty.ActionsAccessLevel.ENTERPRISE;
		}).toString();
	}

	public static @Nullable String of(
			ForkPullRequestApproval.@Nullable Policy value
	) {
		return value == null ? null : (switch (value) {
		case FIRST_TIME_CONTRIBUTORS_NEW_TO_GITHUB ->
			Drifty.ForkPullRequestApproval.FIRST_TIME_CONTRIBUTORS_NEW_TO_GITHUB;
		case FIRST_TIME_CONTRIBUTORS ->
			Drifty.ForkPullRequestApproval.FIRST_TIME_CONTRIBUTORS;
		case ALL_EXTERNAL_CONTRIBUTORS ->
			Drifty.ForkPullRequestApproval.ALL_EXTERNAL_CONTRIBUTORS;
		}).toString();
	}

	public static @Nullable String of(@Nullable SecretVisibility value) {
		return value == null ? null : (switch (value) {
		case ALL -> Drifty.SecretVisibility.ALL;
		case PRIVATE -> Drifty.SecretVisibility.PRIVATE;
		case SELECTED -> Drifty.SecretVisibility.SELECTED;
		}).toString();
	}

	public static @Nullable String of(
			WorkflowPermissions.@Nullable DefaultWorkflowPermissions value
	) {
		return value == null ? null : (switch (value) {
		case READ -> Drifty.WorkflowPermissions.READ;
		case WRITE -> Drifty.WorkflowPermissions.WRITE;
		}).toString();
	}

	public static @Nullable String of(@Nullable RepositoryVisibility value) {
		return value == null ? null : (switch (value) {
		case PUBLIC -> Drifty.Visibility.PUBLIC;
		case PRIVATE -> Drifty.Visibility.PRIVATE;
		case INTERNAL -> Drifty.Visibility.INTERNAL;
		}).toString();
	}

	public static @Nullable String of(
			@Nullable PullRequestCreationPolicy value
	) {
		return value == null ? null : (switch (value) {
		case ALL -> Drifty.PullRequestCreationPolicy.ALL;
		case COLLABORATORS_ONLY ->
			Drifty.PullRequestCreationPolicy.COLLABORATORS_ONLY;
		}).toString();
	}

	public static String of(IssueCreationPolicy value) {
		return (switch (value) {
		case ALL -> Drifty.IssueCreationPolicy.ALL;
		case COLLABORATORS_ONLY ->
			Drifty.IssueCreationPolicy.COLLABORATORS_ONLY;
		}).toString();
	}

	/**
	 * The one spelling here with no {@code Drifty} constant to point at:
	 * {@code Pages.buildType} is declared as an inline union in
	 * {@code config/drifty.pkl}, so the code generator writes it as a
	 * {@code String} field and there is nothing for an arm to name. Renaming
	 * either member of that union is the one vocabulary change this class does
	 * not catch at compile time.
	 */
	public static @Nullable String of(@Nullable PagesBuildType value) {
		return value == null ? null : switch (value) {
		case WORKFLOW -> "workflow";
		case LEGACY -> "legacy";
		};
	}

	public static @Nullable String of(
			CodeScanningDefaultSetupResponse.@Nullable QuerySuite value
	) {
		return value == null ? null : (switch (value) {
		case DEFAULT -> Drifty.CodeScanningQuerySuite.DEFAULT;
		case EXTENDED -> Drifty.CodeScanningQuerySuite.EXTENDED;
		}).toString();
	}

	public static @Nullable String of(
			CodeScanningDefaultSetupResponse.@Nullable ThreatModel value
	) {
		return value == null ? null : (switch (value) {
		case REMOTE -> Drifty.CodeScanningThreatModel.REMOTE;
		case REMOTE_AND_LOCAL ->
			Drifty.CodeScanningThreatModel.REMOTE_AND_LOCAL;
		}).toString();
	}

	public static @Nullable String of(
			CodeScanningDefaultSetupResponse.@Nullable RunnerType value
	) {
		return value == null ? null : (switch (value) {
		case STANDARD -> Drifty.RepositoryCodeScanningRunnerType.STANDARD;
		case LABELED -> Drifty.RepositoryCodeScanningRunnerType.LABELED;
		}).toString();
	}

	public static @Nullable String of(
			DependabotRunnerSettingsRequest.@Nullable RunnerType value
	) {
		return value == null ? null : (switch (value) {
		case STANDARD -> Drifty.DependabotRunnerType.STANDARD;
		case LABELED -> Drifty.DependabotRunnerType.LABELED;
		}).toString();
	}

	public static @Nullable String of(
			CopilotCodeReviewRequest.@Nullable SeverityFilter value
	) {
		return value == null ? null : (switch (value) {
		case NO_FILTER -> Drifty.CopilotReviewSeverityFilter.NO_FILTER;
		case LOW -> Drifty.CopilotReviewSeverityFilter.LOW;
		case LOW_AND_MEDIUM ->
			Drifty.CopilotReviewSeverityFilter.LOW_AND_MEDIUM;
		}).toString();
	}

	public static @Nullable String of(
			CodeQualitySetupRequest.@Nullable AiFindings value
	) {
		return value == null ? null : (switch (value) {
		case DISABLED -> Drifty.CodeQualityAiFindings.DISABLED;
		case ON_PUSH -> Drifty.CodeQualityAiFindings.ON_PUSH;
		}).toString();
	}

	public static String of(IssueFieldDataType value) {
		return (switch (value) {
		case TEXT -> Drifty.IssueFieldDataType.TEXT;
		case NUMBER -> Drifty.IssueFieldDataType.NUMBER;
		case DATE -> Drifty.IssueFieldDataType.DATE;
		case SINGLE_SELECT -> Drifty.IssueFieldDataType.SINGLE_SELECT;
		case MULTI_SELECT -> Drifty.IssueFieldDataType.MULTI_SELECT;
		}).toString();
	}

	public static @Nullable String of(@Nullable IssueFieldVisibility value) {
		return value == null ? null : (switch (value) {
		case ORGANIZATION_MEMBERS_ONLY, RESTRICTED ->
			Drifty.IssueFieldVisibility.RESTRICTED;
		case ALL -> Drifty.IssueFieldVisibility.ALL;
		}).toString();
	}

	public static @Nullable String of(@Nullable IssueTypeColor value) {
		return value == null ? null : (switch (value) {
		case GRAY -> Drifty.IssueTypeColor.GRAY;
		case BLUE -> Drifty.IssueTypeColor.BLUE;
		case GREEN -> Drifty.IssueTypeColor.GREEN;
		case YELLOW -> Drifty.IssueTypeColor.YELLOW;
		case ORANGE -> Drifty.IssueTypeColor.ORANGE;
		case RED -> Drifty.IssueTypeColor.RED;
		case PINK -> Drifty.IssueTypeColor.PINK;
		case PURPLE -> Drifty.IssueTypeColor.PURPLE;
		}).toString();
	}

}
