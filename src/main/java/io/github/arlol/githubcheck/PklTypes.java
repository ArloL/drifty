package io.github.arlol.githubcheck;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Locale;

import io.github.arlol.githubcheck.client.ActionsAccessLevel;
import io.github.arlol.githubcheck.client.ActionsEnabledRepositories;
import io.github.arlol.githubcheck.client.AllowedActions;
import io.github.arlol.githubcheck.client.BudgetScope;
import io.github.arlol.githubcheck.client.BudgetType;
import io.github.arlol.githubcheck.client.CodeQualitySetupRequest;
import io.github.arlol.githubcheck.client.CodeScanningDefaultSetupResponse;
import io.github.arlol.githubcheck.client.CopilotCodeReviewRequest;
import io.github.arlol.githubcheck.client.DependabotRunnerSettingsRequest;
import io.github.arlol.githubcheck.client.ForkPullRequestApproval;
import io.github.arlol.githubcheck.client.HostedRunnerImageSource;
import io.github.arlol.githubcheck.client.IssueCreationPolicy;
import io.github.arlol.githubcheck.client.IssueFieldDataType;
import io.github.arlol.githubcheck.client.IssueFieldVisibility;
import io.github.arlol.githubcheck.client.IssueTypeColor;
import io.github.arlol.githubcheck.client.MergeCommitMessage;
import io.github.arlol.githubcheck.client.MergeCommitTitle;
import io.github.arlol.githubcheck.client.PagesBuildType;
import io.github.arlol.githubcheck.client.PrivateRegistryAuthType;
import io.github.arlol.githubcheck.client.PrivateRegistryType;
import io.github.arlol.githubcheck.client.PullRequestCreationPolicy;
import io.github.arlol.githubcheck.client.RepositoryVisibility;
import io.github.arlol.githubcheck.client.Rule;
import io.github.arlol.githubcheck.client.RulePatternOperator;
import io.github.arlol.githubcheck.client.RulesetDetailsResponse;
import io.github.arlol.githubcheck.client.RulesetEnforcement;
import io.github.arlol.githubcheck.client.RulesetTarget;
import io.github.arlol.githubcheck.client.SecretVisibility;
import io.github.arlol.githubcheck.client.SecurityAndAnalysis;
import io.github.arlol.githubcheck.client.SquashMergeCommitMessage;
import io.github.arlol.githubcheck.client.SquashMergeCommitTitle;
import io.github.arlol.githubcheck.client.WorkflowPermissions;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Converts the Pkl-generated {@code Drifty.*} string-enums into the GitHub
 * client enums the drift comparison and request paths use. The Pkl-generated
 * configuration types are the single source of desired state; these are the
 * only translations the consuming code needs.
 */
public final class PklTypes {

	private static final List<String> GITHUBS_WEBHOOK_EVENTS = List.of("push");

	private PklTypes() {
	}

	/**
	 * Not a default in the schema, because {@code events { "release" }} adds to
	 * one.
	 */
	public static List<String> webhookEvents(Drifty.Webhook webhook) {
		return webhook.events == null ? GITHUBS_WEBHOOK_EVENTS : webhook.events;
	}

	public static PagesBuildType pagesBuildType(String buildType) {
		return PagesBuildType.valueOf(buildType.toUpperCase(Locale.ROOT));
	}

	public static RepositoryVisibility visibility(Drifty.Visibility v) {
		return switch (v) {
		case PUBLIC -> RepositoryVisibility.PUBLIC;
		case PRIVATE -> RepositoryVisibility.PRIVATE;
		case INTERNAL -> RepositoryVisibility.INTERNAL;
		};
	}

	public static WorkflowPermissions.DefaultWorkflowPermissions workflowPermissions(
			Drifty.WorkflowPermissions v
	) {
		return switch (v) {
		case READ -> WorkflowPermissions.DefaultWorkflowPermissions.READ;
		case WRITE -> WorkflowPermissions.DefaultWorkflowPermissions.WRITE;
		};
	}

	public static Rule.AlertsThreshold alertsThreshold(
			Drifty.AlertsThreshold t
	) {
		return switch (t) {
		case NONE -> Rule.AlertsThreshold.NONE;
		case ERRORS -> Rule.AlertsThreshold.ERRORS;
		case ERRORS_AND_WARNINGS -> Rule.AlertsThreshold.ERRORS_AND_WARNINGS;
		case ALL -> Rule.AlertsThreshold.ALL;
		};
	}

	public static Rule.SecurityAlertsThreshold securityAlertsThreshold(
			Drifty.SecurityAlertsThreshold t
	) {
		return switch (t) {
		case NONE -> Rule.SecurityAlertsThreshold.NONE;
		case CRITICAL -> Rule.SecurityAlertsThreshold.CRITICAL;
		case HIGH_OR_HIGHER -> Rule.SecurityAlertsThreshold.HIGH_OR_HIGHER;
		case MEDIUM_OR_HIGHER -> Rule.SecurityAlertsThreshold.MEDIUM_OR_HIGHER;
		case ALL -> Rule.SecurityAlertsThreshold.ALL;
		};
	}

	public static RulePatternOperator patternOperator(
			Drifty.PatternOperator op
	) {
		return switch (op) {
		case STARTS_WITH -> RulePatternOperator.STARTS_WITH;
		case ENDS_WITH -> RulePatternOperator.ENDS_WITH;
		case CONTAINS -> RulePatternOperator.CONTAINS;
		case REGEX -> RulePatternOperator.REGEX;
		};
	}

	public static SecurityAndAnalysis.BypassReviewer.ReviewerType reviewerType(
			Drifty.SecretScanningBypassReviewerType t
	) {
		return switch (t) {
		case TEAM -> SecurityAndAnalysis.BypassReviewer.ReviewerType.TEAM;
		case ROLE -> SecurityAndAnalysis.BypassReviewer.ReviewerType.ROLE;
		};
	}

	public static SecurityAndAnalysis.BypassReviewer.Mode reviewerMode(
			Drifty.SecretScanningBypassReviewerMode m
	) {
		return switch (m) {
		case ALWAYS -> SecurityAndAnalysis.BypassReviewer.Mode.ALWAYS;
		case EXEMPT -> SecurityAndAnalysis.BypassReviewer.Mode.EXEMPT;
		};
	}

	public static Rule.CodeQuality.Severity codeQualitySeverity(
			Drifty.CodeQualitySeverity s
	) {
		return switch (s) {
		case ERRORS -> Rule.CodeQuality.Severity.ERRORS;
		case WARNINGS -> Rule.CodeQuality.Severity.WARNINGS;
		case NOTES -> Rule.CodeQuality.Severity.NOTES;
		case ALL -> Rule.CodeQuality.Severity.ALL;
		};
	}

	public static Rule.PullRequest.DismissalRestriction.Actor.ActorType dismissalActorType(
			Drifty.DismissalActorType t
	) {
		return switch (t) {
		case USER -> Rule.PullRequest.DismissalRestriction.Actor.ActorType.USER;
		case TEAM -> Rule.PullRequest.DismissalRestriction.Actor.ActorType.TEAM;
		case INTEGRATION_INSTALLATION ->
			Rule.PullRequest.DismissalRestriction.Actor.ActorType.INTEGRATION_INSTALLATION;
		case REPOSITORY_ROLE ->
			Rule.PullRequest.DismissalRestriction.Actor.ActorType.REPOSITORY_ROLE;
		};
	}

	public static RulesetDetailsResponse.BypassActor.ActorType actorType(
			Drifty.ActorType t
	) {
		return switch (t) {
		case INTEGRATION ->
			RulesetDetailsResponse.BypassActor.ActorType.INTEGRATION;
		case ORGANIZATION_ADMIN ->
			RulesetDetailsResponse.BypassActor.ActorType.ORGANIZATION_ADMIN;
		case REPOSITORY_ROLE ->
			RulesetDetailsResponse.BypassActor.ActorType.REPOSITORY_ROLE;
		case TEAM -> RulesetDetailsResponse.BypassActor.ActorType.TEAM;
		case DEPLOY_KEY ->
			RulesetDetailsResponse.BypassActor.ActorType.DEPLOY_KEY;
		case USER -> RulesetDetailsResponse.BypassActor.ActorType.USER;
		};
	}

	public static RulesetDetailsResponse.BypassActor.BypassMode bypassMode(
			Drifty.BypassMode m
	) {
		return switch (m) {
		case ALWAYS -> RulesetDetailsResponse.BypassActor.BypassMode.ALWAYS;
		case PULL_REQUEST ->
			RulesetDetailsResponse.BypassActor.BypassMode.PULL_REQUEST;
		case EXEMPT -> RulesetDetailsResponse.BypassActor.BypassMode.EXEMPT;
		};
	}

	public static RulesetTarget rulesetTarget(Drifty.RulesetTarget t) {
		return switch (t) {
		case BRANCH -> RulesetTarget.BRANCH;
		case TAG -> RulesetTarget.TAG;
		case PUSH -> RulesetTarget.PUSH;
		case REPOSITORY -> RulesetTarget.REPOSITORY;
		};
	}

	public static RulesetEnforcement rulesetEnforcement(
			Drifty.RulesetEnforcement e
	) {
		return switch (e) {
		case ACTIVE -> RulesetEnforcement.ACTIVE;
		case EVALUATE -> RulesetEnforcement.EVALUATE;
		case DISABLED -> RulesetEnforcement.DISABLED;
		};
	}

	public static SquashMergeCommitTitle squashMergeCommitTitle(
			Drifty.SquashMergeCommitTitle v
	) {
		return SquashMergeCommitTitle.valueOf(v.name());
	}

	public static SquashMergeCommitMessage squashMergeCommitMessage(
			Drifty.SquashMergeCommitMessage v
	) {
		return SquashMergeCommitMessage.valueOf(v.name());
	}

	public static MergeCommitTitle mergeCommitTitle(Drifty.MergeCommitTitle v) {
		return MergeCommitTitle.valueOf(v.name());
	}

	public static MergeCommitMessage mergeCommitMessage(
			Drifty.MergeCommitMessage v
	) {
		return MergeCommitMessage.valueOf(v.name());
	}

	public static PullRequestCreationPolicy pullRequestCreationPolicy(
			Drifty.PullRequestCreationPolicy v
	) {
		return switch (v) {
		case ALL -> PullRequestCreationPolicy.ALL;
		case COLLABORATORS_ONLY -> PullRequestCreationPolicy.COLLABORATORS_ONLY;
		};
	}

	public static IssueCreationPolicy issueCreationPolicy(
			Drifty.IssueCreationPolicy v
	) {
		return switch (v) {
		case ALL -> IssueCreationPolicy.ALL;
		case COLLABORATORS_ONLY -> IssueCreationPolicy.COLLABORATORS_ONLY;
		};
	}

	/**
	 * The wire spelling of an organization's default repository permission. A
	 * String rather than a client enum, because GitHub's four values are read
	 * and written as a plain field on {@code /orgs/{org}} and nothing else in
	 * the client branches on them.
	 */
	public static String repositoryPermission(Drifty.RepositoryPermission p) {
		return p.toString();
	}

	public static ActionsEnabledRepositories enabledRepositories(
			Drifty.ActionsEnabledRepositories r
	) {
		return switch (r) {
		case ALL -> ActionsEnabledRepositories.ALL;
		case NONE -> ActionsEnabledRepositories.NONE;
		case SELECTED -> ActionsEnabledRepositories.SELECTED;
		};
	}

	public static SecretVisibility secretVisibility(Drifty.SecretVisibility v) {
		return switch (v) {
		case ALL -> SecretVisibility.ALL;
		case PRIVATE -> SecretVisibility.PRIVATE;
		case SELECTED -> SecretVisibility.SELECTED;
		};
	}

	public static PrivateRegistryType privateRegistryType(
			Drifty.PrivateRegistryType t
	) {
		return switch (t) {
		case MAVEN_REPOSITORY -> PrivateRegistryType.MAVEN_REPOSITORY;
		case NUGET_FEED -> PrivateRegistryType.NUGET_FEED;
		case GOPROXY_SERVER -> PrivateRegistryType.GOPROXY_SERVER;
		case NPM_REGISTRY -> PrivateRegistryType.NPM_REGISTRY;
		case RUBYGEMS_SERVER -> PrivateRegistryType.RUBYGEMS_SERVER;
		case CARGO_REGISTRY -> PrivateRegistryType.CARGO_REGISTRY;
		case COMPOSER_REPOSITORY -> PrivateRegistryType.COMPOSER_REPOSITORY;
		case DOCKER_REGISTRY -> PrivateRegistryType.DOCKER_REGISTRY;
		case GIT_SOURCE -> PrivateRegistryType.GIT_SOURCE;
		case HELM_REGISTRY -> PrivateRegistryType.HELM_REGISTRY;
		case HEX_ORGANIZATION -> PrivateRegistryType.HEX_ORGANIZATION;
		case HEX_REPOSITORY -> PrivateRegistryType.HEX_REPOSITORY;
		case PUB_REPOSITORY -> PrivateRegistryType.PUB_REPOSITORY;
		case PYTHON_INDEX -> PrivateRegistryType.PYTHON_INDEX;
		case TERRAFORM_REGISTRY -> PrivateRegistryType.TERRAFORM_REGISTRY;
		};
	}

	public static PrivateRegistryAuthType privateRegistryAuthType(
			Drifty.PrivateRegistryAuthType t
	) {
		return switch (t) {
		case TOKEN -> PrivateRegistryAuthType.TOKEN;
		case USERNAME_PASSWORD -> PrivateRegistryAuthType.USERNAME_PASSWORD;
		case OIDC_AZURE -> PrivateRegistryAuthType.OIDC_AZURE;
		case OIDC_AWS -> PrivateRegistryAuthType.OIDC_AWS;
		case OIDC_JFROG -> PrivateRegistryAuthType.OIDC_JFROG;
		case OIDC_CLOUDSMITH -> PrivateRegistryAuthType.OIDC_CLOUDSMITH;
		case OIDC_GCP -> PrivateRegistryAuthType.OIDC_GCP;
		case ANONYMOUS -> PrivateRegistryAuthType.ANONYMOUS;
		};
	}

	public static AllowedActions allowedActions(Drifty.AllowedActions a) {
		return switch (a) {
		case ALL -> AllowedActions.ALL;
		case LOCAL_ONLY -> AllowedActions.LOCAL_ONLY;
		case SELECTED -> AllowedActions.SELECTED;
		};
	}

	public static ActionsAccessLevel.Level actionsAccessLevel(
			Drifty.ActionsAccessLevel a
	) {
		return switch (a) {
		case NONE -> ActionsAccessLevel.Level.NONE;
		case USER -> ActionsAccessLevel.Level.USER;
		case ORGANIZATION -> ActionsAccessLevel.Level.ORGANIZATION;
		case ENTERPRISE -> ActionsAccessLevel.Level.ENTERPRISE;
		};
	}

	public static ForkPullRequestApproval.Policy forkPullRequestApproval(
			Drifty.ForkPullRequestApproval a
	) {
		return switch (a) {
		case FIRST_TIME_CONTRIBUTORS_NEW_TO_GITHUB ->
			ForkPullRequestApproval.Policy.FIRST_TIME_CONTRIBUTORS_NEW_TO_GITHUB;
		case FIRST_TIME_CONTRIBUTORS ->
			ForkPullRequestApproval.Policy.FIRST_TIME_CONTRIBUTORS;
		case ALL_EXTERNAL_CONTRIBUTORS ->
			ForkPullRequestApproval.Policy.ALL_EXTERNAL_CONTRIBUTORS;
		};
	}

	public static CodeScanningDefaultSetupResponse.@Nullable QuerySuite querySuite(
			Drifty.@Nullable CodeScanningQuerySuite v
	) {
		return v == null ? null : switch (v) {
		case DEFAULT -> CodeScanningDefaultSetupResponse.QuerySuite.DEFAULT;
		case EXTENDED -> CodeScanningDefaultSetupResponse.QuerySuite.EXTENDED;
		};
	}

	public static CodeScanningDefaultSetupResponse.@Nullable ThreatModel threatModel(
			Drifty.@Nullable CodeScanningThreatModel v
	) {
		return v == null ? null : switch (v) {
		case REMOTE -> CodeScanningDefaultSetupResponse.ThreatModel.REMOTE;
		case REMOTE_AND_LOCAL ->
			CodeScanningDefaultSetupResponse.ThreatModel.REMOTE_AND_LOCAL;
		};
	}

	public static CodeScanningDefaultSetupResponse.@Nullable RunnerType runnerType(
			Drifty.@Nullable RepositoryCodeScanningRunnerType v
	) {
		return v == null ? null : switch (v) {
		case STANDARD -> CodeScanningDefaultSetupResponse.RunnerType.STANDARD;
		case LABELED -> CodeScanningDefaultSetupResponse.RunnerType.LABELED;
		};
	}

	public static DependabotRunnerSettingsRequest.RunnerType dependabotRunnerType(
			Drifty.DependabotRunnerType v
	) {
		return switch (v) {
		case STANDARD -> DependabotRunnerSettingsRequest.RunnerType.STANDARD;
		case LABELED -> DependabotRunnerSettingsRequest.RunnerType.LABELED;
		};
	}

	public static CopilotCodeReviewRequest.SeverityFilter copilotReviewSeverityFilter(
			Drifty.CopilotReviewSeverityFilter v
	) {
		return switch (v) {
		case NO_FILTER -> CopilotCodeReviewRequest.SeverityFilter.NO_FILTER;
		case LOW -> CopilotCodeReviewRequest.SeverityFilter.LOW;
		case LOW_AND_MEDIUM ->
			CopilotCodeReviewRequest.SeverityFilter.LOW_AND_MEDIUM;
		};
	}

	public static CodeQualitySetupRequest.@Nullable AiFindings codeQualityAiFindings(
			Drifty.@Nullable CodeQualityAiFindings v
	) {
		return v == null ? null : switch (v) {
		case DISABLED -> CodeQualitySetupRequest.AiFindings.DISABLED;
		case ON_PUSH -> CodeQualitySetupRequest.AiFindings.ON_PUSH;
		};
	}

	public static IssueFieldDataType issueFieldDataType(
			Drifty.IssueFieldDataType v
	) {
		return switch (v) {
		case TEXT -> IssueFieldDataType.TEXT;
		case NUMBER -> IssueFieldDataType.NUMBER;
		case DATE -> IssueFieldDataType.DATE;
		case SINGLE_SELECT -> IssueFieldDataType.SINGLE_SELECT;
		case MULTI_SELECT -> IssueFieldDataType.MULTI_SELECT;
		};
	}

	public static IssueFieldVisibility issueFieldVisibility(
			Drifty.IssueFieldVisibility v
	) {
		return switch (v) {
		case RESTRICTED -> IssueFieldVisibility.RESTRICTED;
		case ALL -> IssueFieldVisibility.ALL;
		};
	}

	public static IssueTypeColor issueTypeColor(Drifty.IssueTypeColor v) {
		return switch (v) {
		case GRAY -> IssueTypeColor.GRAY;
		case BLUE -> IssueTypeColor.BLUE;
		case GREEN -> IssueTypeColor.GREEN;
		case YELLOW -> IssueTypeColor.YELLOW;
		case ORANGE -> IssueTypeColor.ORANGE;
		case RED -> IssueTypeColor.RED;
		case PINK -> IssueTypeColor.PINK;
		case PURPLE -> IssueTypeColor.PURPLE;
		};
	}

	public static BudgetScope budgetScope(Drifty.BudgetScope v) {
		return switch (v) {
		case ORGANIZATION -> BudgetScope.ORGANIZATION;
		case REPOSITORY -> BudgetScope.REPOSITORY;
		case MULTI_USER_CUSTOMER -> BudgetScope.MULTI_USER_CUSTOMER;
		case USER -> BudgetScope.USER;
		};
	}

	public static HostedRunnerImageSource hostedRunnerImageSource(
			Drifty.LargerRunnerImageSource v
	) {
		return switch (v) {
		case GITHUB -> HostedRunnerImageSource.GITHUB;
		case PARTNER -> HostedRunnerImageSource.PARTNER;
		case CUSTOM -> HostedRunnerImageSource.CUSTOM;
		};
	}

	/** GitHub has a type of its own for all AI credits together. */
	public static BudgetType budgetType(Drifty.Budget budget) {
		if (budget.sku != null) {
			return BudgetType.SKU_PRICING;
		}
		return "ai_credits".equals(budget.product) ? BudgetType.BUNDLE_PRICING
				: BudgetType.PRODUCT_PRICING;
	}

}
