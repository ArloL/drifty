package io.github.arlol.githubcheck.testsupport;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.pkl.config.java.Config;
import org.pkl.config.java.ConfigEvaluator;
import org.pkl.core.ModuleSource;

import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Desired-state fixtures for tests: the Pkl-generated {@code Drifty.*} types
 * with the defaults {@code config/drifty.pkl} gives them.
 * <p>
 * The defaults are evaluated from the schema itself, once per JVM, rather than
 * restated here. Tests take one of these and change what they care about with
 * the generated {@code withX} methods — {@code Desired.repository("r")
 * .withArchived(true)} — so adding a field to the schema adds nothing here. The
 * previous hand-written builders were a 1,900-line second copy of the schema
 * that had to be extended field by field alongside it.
 * <p>
 * Types with no defaulted properties ({@link Drifty.BypassActor},
 * {@link Drifty.SecretScanningBypassReviewer}) are built directly.
 */
public final class Desired {

	private static final Path DEFAULTS = Path
			.of("src/test/resources/desired-defaults.pkl")
			.toAbsolutePath();

	private static final Drifty.Organization ORGANIZATION;
	private static final Drifty.Repository REPOSITORY;
	private static final Drifty.Ruleset RULESET;
	private static final Drifty.PullRequestRule PULL_REQUEST_RULE;
	private static final Drifty.MergeQueueRule MERGE_QUEUE_RULE;
	private static final Drifty.CodeCoverageRule CODE_COVERAGE_RULE;
	private static final Drifty.CopilotCodeReviewRule COPILOT_CODE_REVIEW_RULE;
	private static final Drifty.WorkflowRule WORKFLOW_RULE;
	private static final Drifty.BranchProtection BRANCH_PROTECTION;
	private static final Drifty.Environment ENVIRONMENT;
	private static final Drifty.Pages PAGES;
	private static final Drifty.StatusCheck STATUS_CHECK;
	private static final Drifty.CodeScanningTool CODE_SCANNING_TOOL;
	private static final Drifty.RulePattern RULE_PATTERN;
	private static final Drifty.ActionsPermissions ACTIONS_PERMISSIONS;
	private static final Drifty.SelectedActions SELECTED_ACTIONS;
	private static final Drifty.RepositorySelectedActions REPOSITORY_SELECTED_ACTIONS;
	private static final Drifty.OrgSecret ORG_SECRET;
	private static final Drifty.OrgVariable ORG_VARIABLE;
	private static final Drifty.PrivateRegistry PRIVATE_REGISTRY;
	private static final Drifty.Webhook WEBHOOK;
	private static final Drifty.ActionsPolicy ACTIONS_POLICY;
	private static final Drifty.OrgActionsPolicy ORG_ACTIONS_POLICY;
	private static final Drifty.Autolink AUTOLINK;
	private static final Drifty.DeployKey DEPLOY_KEY;
	private static final Drifty.Label LABEL;
	private static final Drifty.IssueType ISSUE_TYPE;
	private static final Drifty.LargerRunner LARGER_RUNNER;
	private static final Drifty.Budget BUDGET;
	private static final Drifty.IssueField ISSUE_FIELD;
	private static final Drifty.IssueFieldOption ISSUE_FIELD_OPTION;
	private static final Drifty.CustomProperty CUSTOM_PROPERTY;
	private static final Drifty.OrgRuleset ORG_RULESET;
	private static final Drifty.PropertyCondition PROPERTY_CONDITION;
	private static final Drifty.CodeSecurityConfiguration CODE_SECURITY_CONFIGURATION;
	private static final Drifty.Team TEAM;
	private static final Drifty.RunnerGroup RUNNER_GROUP;

	static {
		try (var evaluator = ConfigEvaluator.preconfigured()) {
			Config root = evaluator.evaluate(ModuleSource.path(DEFAULTS));
			ORGANIZATION = root.get("organization")
					.as(Drifty.Organization.class);
			REPOSITORY = root.get("repository").as(Drifty.Repository.class);
			RULESET = root.get("ruleset").as(Drifty.Ruleset.class);
			PULL_REQUEST_RULE = root.get("pullRequestRule")
					.as(Drifty.PullRequestRule.class);
			MERGE_QUEUE_RULE = root.get("mergeQueueRule")
					.as(Drifty.MergeQueueRule.class);
			CODE_COVERAGE_RULE = root.get("codeCoverageRule")
					.as(Drifty.CodeCoverageRule.class);
			COPILOT_CODE_REVIEW_RULE = root.get("copilotCodeReviewRule")
					.as(Drifty.CopilotCodeReviewRule.class);
			WORKFLOW_RULE = root.get("workflowRule")
					.as(Drifty.WorkflowRule.class);
			BRANCH_PROTECTION = root.get("branchProtection")
					.as(Drifty.BranchProtection.class);
			ENVIRONMENT = root.get("environment").as(Drifty.Environment.class);
			PAGES = root.get("pages").as(Drifty.Pages.class);
			STATUS_CHECK = root.get("statusCheck").as(Drifty.StatusCheck.class);
			CODE_SCANNING_TOOL = root.get("codeScanningTool")
					.as(Drifty.CodeScanningTool.class);
			RULE_PATTERN = root.get("rulePattern").as(Drifty.RulePattern.class);
			ACTIONS_PERMISSIONS = root.get("actionsPermissions")
					.as(Drifty.ActionsPermissions.class);
			SELECTED_ACTIONS = root.get("selectedActions")
					.as(Drifty.SelectedActions.class);
			REPOSITORY_SELECTED_ACTIONS = root.get("repositorySelectedActions")
					.as(Drifty.RepositorySelectedActions.class);
			ORG_SECRET = root.get("orgSecret").as(Drifty.OrgSecret.class);
			ORG_VARIABLE = root.get("orgVariable").as(Drifty.OrgVariable.class);
			PRIVATE_REGISTRY = root.get("privateRegistry")
					.as(Drifty.PrivateRegistry.class);
			WEBHOOK = root.get("webhook").as(Drifty.Webhook.class);
			ACTIONS_POLICY = root.get("actionsPolicy")
					.as(Drifty.ActionsPolicy.class);
			ORG_ACTIONS_POLICY = root.get("orgActionsPolicy")
					.as(Drifty.OrgActionsPolicy.class);
			AUTOLINK = root.get("autolink").as(Drifty.Autolink.class);
			DEPLOY_KEY = root.get("deployKey").as(Drifty.DeployKey.class);
			LABEL = root.get("label").as(Drifty.Label.class);
			ISSUE_TYPE = root.get("issueType").as(Drifty.IssueType.class);
			LARGER_RUNNER = root.get("largerRunner")
					.as(Drifty.LargerRunner.class);
			BUDGET = root.get("budget").as(Drifty.Budget.class);
			ISSUE_FIELD = root.get("issueField").as(Drifty.IssueField.class);
			ISSUE_FIELD_OPTION = root.get("issueFieldOption")
					.as(Drifty.IssueFieldOption.class);
			CUSTOM_PROPERTY = root.get("customProperty")
					.as(Drifty.CustomProperty.class);
			ORG_RULESET = root.get("orgRuleset").as(Drifty.OrgRuleset.class);
			PROPERTY_CONDITION = root.get("propertyCondition")
					.as(Drifty.PropertyCondition.class);
			CODE_SECURITY_CONFIGURATION = root.get("codeSecurityConfiguration")
					.as(Drifty.CodeSecurityConfiguration.class);
			TEAM = root.get("team").as(Drifty.Team.class);
			RUNNER_GROUP = root.get("runnerGroup").as(Drifty.RunnerGroup.class);
		}
	}

	private Desired() {
	}

	/**
	 * An organization with GitHub's defaults, which is what the schema
	 * declares.
	 */
	public static Drifty.Organization organization() {
		return ORGANIZATION;
	}

	/**
	 * A repository with GitHub's defaults, which is what the schema declares.
	 */
	public static Drifty.Repository repository(String name) {
		return REPOSITORY.withName(name);
	}

	public static Drifty.Ruleset ruleset() {
		return RULESET;
	}

	/** A pull_request rule with GitHub's defaults for a new one. */
	public static Drifty.PullRequestRule pullRequestRule() {
		return PULL_REQUEST_RULE;
	}

	/** A merge_queue rule with GitHub's defaults for a new one. */
	public static Drifty.MergeQueueRule mergeQueueRule() {
		return MERGE_QUEUE_RULE;
	}

	/** A code_coverage rule with neither bound set. */
	public static Drifty.CodeCoverageRule codeCoverageRule() {
		return CODE_COVERAGE_RULE;
	}

	public static Drifty.CopilotCodeReviewRule copilotCodeReviewRule() {
		return COPILOT_CODE_REVIEW_RULE;
	}

	public static Drifty.WorkflowRule workflowRule(
			String path,
			long repositoryId
	) {
		return WORKFLOW_RULE.withPath(path).withRepositoryId(repositoryId);
	}

	public static Drifty.BranchProtection branchProtection() {
		return BRANCH_PROTECTION;
	}

	public static Drifty.Environment environment() {
		return ENVIRONMENT;
	}

	/** A workflow-built Pages site, the schema's default build type. */
	public static Drifty.Pages pages() {
		return PAGES;
	}

	public static Drifty.Pages legacyPages(
			String sourceBranch,
			String sourcePath
	) {
		return PAGES.withBuildType("legacy")
				.withSourceBranch(sourceBranch)
				.withSourcePath(sourcePath);
	}

	/** A status check any app may report. */
	public static Drifty.StatusCheck statusCheck(String context) {
		return STATUS_CHECK.withContext(context);
	}

	public static Drifty.StatusCheck statusCheck(String context, long appId) {
		return STATUS_CHECK.withContext(context).withAppId(appId);
	}

	public static Drifty.CodeScanningTool codeScanningTool(String tool) {
		return CODE_SCANNING_TOOL.withTool(tool);
	}

	public static Drifty.RulePattern rulePattern(
			Drifty.PatternOperator operator,
			String pattern
	) {
		return RULE_PATTERN.withOperator(operator).withPattern(pattern);
	}

	/** An organization's Actions policy with GitHub's defaults. */
	public static Drifty.ActionsPermissions actionsPermissions() {
		return ACTIONS_PERMISSIONS;
	}

	/** An Actions allow-list with GitHub's defaults. */
	public static Drifty.SelectedActions selectedActions() {
		return SELECTED_ACTIONS;
	}

	/** A repository's Actions allow-list that declares nothing yet. */
	public static Drifty.RepositorySelectedActions repositorySelectedActions() {
		return REPOSITORY_SELECTED_ACTIONS;
	}

	/** An organization secret with the default {@code private} visibility. */
	public static Drifty.OrgSecret orgSecret() {
		return ORG_SECRET;
	}

	/** An organization variable with the default {@code private} visibility. */
	public static Drifty.OrgVariable orgVariable(String value) {
		return ORG_VARIABLE.withValue(value);
	}

	/** A registry with a token, for the private repositories. */
	public static Drifty.PrivateRegistry privateRegistry(
			Drifty.PrivateRegistryType type,
			String url
	) {
		return PRIVATE_REGISTRY.withType(type).withUrl(url);
	}

	/** A webhook with GitHub's defaults: form content, push events, active. */
	public static Drifty.Webhook webhook(String url) {
		return WEBHOOK.withUrl(url);
	}

	/** A deploy key that can only read. */
	public static Drifty.DeployKey deployKey(String title, String key) {
		return DEPLOY_KEY.withTitle(title).withKey(key);
	}

	/** Without a rule, which the schema refuses until one is added. */
	public static Drifty.ActionsPolicy actionsPolicy() {
		return ACTIONS_POLICY;
	}

	/** One without repositories, which the schema refuses. */
	public static Drifty.OrgActionsPolicy orgActionsPolicy() {
		return ORG_ACTIONS_POLICY;
	}

	/** An autolink with GitHub's default, which matches letters too. */
	public static Drifty.Autolink autolink(String urlTemplate) {
		return AUTOLINK.withUrlTemplate(urlTemplate);
	}

	/** A label of which only the name counts. */
	public static Drifty.Label label() {
		return LABEL;
	}

	/** An issue type of which only the name counts. */
	public static Drifty.IssueType issueType() {
		return ISSUE_TYPE;
	}

	/** Eight cores with Ubuntu, at most four, in the group "gpu". */
	public static Drifty.LargerRunner largerRunner() {
		return LARGER_RUNNER;
	}

	/** $50 for Actions in the whole organization, then usage stops. */
	public static Drifty.Budget budget() {
		return BUDGET;
	}

	/** An issue field of which only the name and the type count. */
	public static Drifty.IssueField issueField(Drifty.IssueFieldDataType type) {
		return ISSUE_FIELD.withDataType(type);
	}

	/** An option of an issue field of which only the name counts. */
	public static Drifty.IssueFieldOption issueFieldOption(String name) {
		return ISSUE_FIELD_OPTION.withName(name);
	}

	/** A custom property definition of the given type with the defaults. */
	public static Drifty.CustomProperty customProperty(
			Drifty.CustomPropertyValueType valueType
	) {
		return CUSTOM_PROPERTY.withValueType(valueType);
	}

	/**
	 * An organization ruleset with the defaults and no rules, for every
	 * repository: one that does not say which would not load.
	 */
	public static Drifty.OrgRuleset orgRuleset() {
		return ORG_RULESET.withRepositoryNameInclude(List.of("~ALL"));
	}

	/** A custom-source property condition on {@code name}. */
	public static Drifty.PropertyCondition propertyCondition(
			String name,
			List<String> values
	) {
		return PROPERTY_CONDITION.withName(name).withPropertyValues(values);
	}

	/** A code security configuration with GitHub's POST defaults. */
	public static Drifty.CodeSecurityConfiguration codeSecurityConfiguration() {
		return CODE_SECURITY_CONFIGURATION;
	}

	/** A team with the defaults: notifications on, no members. */
	public static Drifty.Team team() {
		return TEAM;
	}

	/** A runner group with the defaults: visible to all, no restrictions. */
	public static Drifty.RunnerGroup runnerGroup() {
		return RUNNER_GROUP;
	}

	public static Drifty.BypassActor bypassActor(
			long actorId,
			Drifty.ActorType actorType,
			Drifty.BypassMode bypassMode
	) {
		return new Drifty.BypassActor(actorId, actorType, bypassMode);
	}

	public static Drifty.DismissalActor dismissalActor(
			long actorId,
			Drifty.DismissalActorType actorType
	) {
		return new Drifty.DismissalActor(actorId, actorType);
	}

	/** At the schema's default of no required approvals. */
	public static Drifty.RequiredReviewer requiredReviewer(
			long teamId,
			List<String> filePatterns
	) {
		return new Drifty.RequiredReviewer(teamId, filePatterns, 0L);
	}

	/** In the mode GitHub gives one by default. */
	public static Drifty.SecretScanningBypassReviewer bypassReviewer(
			long reviewerId,
			Drifty.SecretScanningBypassReviewerType reviewerType
	) {
		return new Drifty.SecretScanningBypassReviewer(
				reviewerId,
				reviewerType,
				Drifty.SecretScanningBypassReviewerMode.ALWAYS
		);
	}

	// ─── Keyed sections
	// ──────────────────────────────────────────────────────
	//
	// Branch protections, rulesets and environments are maps keyed by pattern
	// or name. These add one entry, keeping whatever the repository already
	// declares, which is what most tests want when they build on a base
	// repository.

	public static Drifty.Repository withBranchProtection(
			Drifty.Repository repository,
			String pattern,
			Drifty.BranchProtection branchProtection
	) {
		return repository.withBranchProtections(
				plus(repository.branchProtections, pattern, branchProtection)
		);
	}

	public static Drifty.Repository withRuleset(
			Drifty.Repository repository,
			String name,
			Drifty.Ruleset ruleset
	) {
		var copy = new LinkedHashMap<String, Drifty.Ruleset>(
				repository.rulesets
		);
		copy.put(name, ruleset);
		return repository.withRulesets(Map.copyOf(copy));
	}

	public static Drifty.Repository withEnvironment(
			Drifty.Repository repository,
			String name,
			Drifty.Environment environment
	) {
		return repository.withEnvironments(
				plus(repository.environments, name, environment)
		);
	}

	private static <V> Map<String, V> plus(
			Map<String, V> map,
			String key,
			V value
	) {
		var copy = new LinkedHashMap<>(map);
		copy.put(key, value);
		return Map.copyOf(copy);
	}

}
