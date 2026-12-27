package io.github.arlol.githubcheck.drift;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeSet;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * What the config declares of a group that is read only when declared, for the
 * report of one GitHub refused to show. The paths are those of the group's own
 * comparison; of what is keyed by name, only the names are given, since a value
 * may be a secret or a key.
 */
public final class DeclaredSettings {

	private static final String ENABLED = "enabled";
	private static final String RUNNER_TYPE = "runner_type";
	private static final String RUNNER_LABEL = "runner_label";
	private static final String ALLOWED_ACTIONS = "allowed_actions";
	private static final String SHA_PINNING = "sha_pinning_required";

	private final Map<String, Object> wanted = new LinkedHashMap<>();

	private DeclaredSettings() {
	}

	/**
	 * What {@code desired} declares of {@code group}, by path.
	 *
	 * @throws IllegalArgumentException for a group that every check compares
	 */
	public static Map<String, Object> of(
			Drifty.GroupName group,
			Drifty.Repository desired
	) {
		var it = new DeclaredSettings();
		switch (group) {
		case ACTIONS_PERMISSIONS -> it.actions(desired.actionsPermissions);
		case FORK_PULL_REQUEST_APPROVAL ->
			it.add("", desired.forkPullRequestApproval);
		case ARTIFACT_AND_LOG_RETENTION ->
			it.add("days", desired.artifactAndLogRetentionDays);
		case ACTIONS_ACCESS_LEVEL -> it.add("", desired.actionsAccessLevel);
		case PRIVATE_FORK_PULL_REQUEST_WORKFLOWS ->
			it.forks(desired.privateForkPullRequestWorkflows);
		case ACTIONS_POLICIES -> it.names(desired.actionsPolicies);
		case AUTOLINKS -> it.names(desired.autolinks);
		case LABELS -> it.names(desired.labels);
		case DEPLOY_KEYS -> {
			if (desired.deployKeys != null) {
				it.names(
						desired.deployKeys.stream()
								.map(key -> key.title)
								.toList()
				);
			}
		}
		case CODESPACES_SECRETS -> it.names(desired.codespacesSecrets);
		case AGENTS_SECRETS -> it.names(desired.agentsSecrets);
		case AGENTS_VARIABLES -> it.names(desired.agentsVariables);
		case OIDC_SUBJECT_CLAIM ->
			it.add("use_default", desired.oidcSubjectClaim.useDefault)
					.add(
							"include_claim_keys",
							desired.oidcSubjectClaim.includeClaimKeys
					)
					.add(
							"use_immutable_subject",
							desired.oidcSubjectClaim.useImmutableSubject
					);
		case ACTIONS_CACHE ->
			it.add("retention_days", desired.actionsCache.retentionDays)
					.add("max_size_gb", desired.actionsCache.maxSizeGb);
		case PULL_REQUEST_LIMIT -> it
				.add(ENABLED, desired.pullRequestLimit.enabled)
				.add(
						"max_open_pull_requests",
						desired.pullRequestLimit.maxOpenPullRequests
				)
				.add("include_drafts", desired.pullRequestLimit.includeDrafts)
				.add("bypass_users", desired.pullRequestLimit.bypassUsers);
		case DEPENDABOT_RUNNER -> it.runner(desired.dependabotRunner);
		case COPILOT_CODE_REVIEW -> it.review(desired.copilotCodeReview);
		case CODE_QUALITY -> it.add(ENABLED, desired.codeQuality.enabled)
				.add(RUNNER_TYPE, desired.codeQuality.runnerType)
				.add(RUNNER_LABEL, desired.codeQuality.runnerLabel)
				.add("ai_findings", desired.codeQuality.aiFindings);
		case ISSUE_CREATION_POLICY -> it.add("", desired.issueCreationPolicy);
		case SPONSORSHIPS -> it.add("", desired.hasSponsorships);
		case VULNERABILITY_ALERTS ->
			it.add(ENABLED, desired.vulnerabilityAlerts);
		case AUTOMATED_SECURITY_FIXES ->
			it.add(ENABLED, desired.automatedSecurityFixes);
		case IMMUTABLE_RELEASES -> it.add(ENABLED, desired.immutableReleases);
		case PRIVATE_VULNERABILITY_REPORTING ->
			it.add(ENABLED, desired.privateVulnerabilityReporting);
		case CODE_SCANNING_DEFAULT_SETUP -> it.scanning(desired);
		default -> throw new IllegalArgumentException(
				group + " is compared whether or not it is declared"
		);
		}
		return Collections.unmodifiableMap(it.wanted);
	}

	/** Likewise for the one group of an organization that has no other way. */
	public static Map<String, Object> of(Drifty.ActionsPermissions desired) {
		var it = new DeclaredSettings()
				.add("enabled_repositories", desired.enabledRepositories)
				.add(ALLOWED_ACTIONS, desired.allowedActions)
				.add(SHA_PINNING, desired.shaPinningRequired);
		var list = desired.selectedActions;
		if (list != null) {
			it.allowList(
					list.githubOwnedAllowed,
					list.verifiedAllowed,
					list.patternsAllowed
			);
		}
		it.add("selected_repositories", desired.selectedRepositories);
		return Collections.unmodifiableMap(it.wanted);
	}

	private void actions(Drifty.RepositoryActionsPermissions actions) {
		add(ENABLED, actions.enabled)
				.add(ALLOWED_ACTIONS, actions.allowedActions)
				.add(SHA_PINNING, actions.shaPinningRequired);
		var list = actions.selectedActions;
		if (list != null) {
			allowList(
					list.githubOwnedAllowed,
					list.verifiedAllowed,
					list.patternsAllowed
			);
		}
	}

	private void allowList(
			@Nullable Boolean githubOwned,
			@Nullable Boolean verified,
			@Nullable Collection<String> patterns
	) {
		add("selected_actions.github_owned_allowed", githubOwned)
				.add("selected_actions.verified_allowed", verified)
				.add("selected_actions.patterns_allowed", patterns);
	}

	private void forks(Drifty.PrivateForkPullRequestWorkflows forks) {
		add("run_workflows", forks.runWorkflows)
				.add("send_write_tokens", forks.sendWriteTokens)
				.add(
						"send_secrets_and_variables",
						forks.sendSecretsAndVariables
				)
				.add("require_approval", forks.requireApproval);
	}

	private void runner(Drifty.@Nullable DependabotRunner runner) {
		if (runner != null) {
			add(RUNNER_TYPE, runner.runnerType)
					.add(RUNNER_LABEL, runner.runnerLabel)
					.add("runner_group", runner.runnerGroup);
		}
	}

	private void review(Drifty.CopilotCodeReview review) {
		add("review_effort", review.reviewEffort)
				.add("severity_filter", review.severityFilter)
				.add("custom_instructions", review.customInstructions)
				.add("mcp", review.mcp)
				.add("public_repository_search", review.publicRepositorySearch);
	}

	private void scanning(Drifty.Repository desired) {
		var options = desired.codeScanningDefaultSetupOptions;
		add(ENABLED, desired.codeScanningDefaultSetup)
				.add("query_suite", options.querySuite)
				.add("threat_model", options.threatModel)
				.add(RUNNER_TYPE, options.runnerType)
				.add(RUNNER_LABEL, options.runnerLabel);
	}

	private void names(@Nullable Map<String, ?> declared) {
		if (declared != null) {
			names(declared.keySet());
		}
	}

	private void names(@Nullable Collection<String> declared) {
		if (declared != null) {
			add("", new TreeSet<>(declared));
		}
	}

	private DeclaredSettings add(String path, @Nullable Object value) {
		if (value != null) {
			wanted.put(path, value);
		}
		return this;
	}

}
