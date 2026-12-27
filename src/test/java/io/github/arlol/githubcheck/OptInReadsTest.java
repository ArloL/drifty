package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.GraphQlStub;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;

@ExtendWith(LoopbackWireMock.class)
class OptInReadsTest {

	private static final String WIDGET = "/repos/acme/widget";
	static final String PUBLIC = PatchResponse.REPOSITORY;
	/** Some settings exist only on one. GitHub leaves its switches out. */
	private static final String PRIVATE = PUBLIC
			.replace("\"private\": false", "\"private\": true")
			.replace(
					"\"visibility\": \"public\"",
					"\"visibility\": \"private\""
			);

	private static final Map<String, String> ANSWERS = Map.ofEntries(
			Map.entry("/actions/permissions", """
					{"enabled": true, "allowed_actions": "selected",
					 "sha_pinning_required": false}
					"""),
			Map.entry("/actions/permissions/selected-actions", """
					{"github_owned_allowed": true, "verified_allowed": true,
					 "patterns_allowed": ["octo/*"]}
					"""),
			Map.entry("/actions/permissions/fork-pr-contributor-approval", """
					{"approval_policy": "first_time_contributors"}
					"""),
			Map.entry("/actions/permissions/artifact-and-log-retention", """
					{"days": 90, "maximum_allowed_days": 400}
					"""),
			Map.entry("/actions/permissions/access", """
					{"access_level": "none"}
					"""),
			Map.entry(
					"/actions/permissions/fork-pr-workflows-private-repos",
					"""
							{"run_workflows_from_fork_pull_requests": true,
							 "send_write_tokens_to_workflows": true,
							 "send_secrets_and_variables": true,
							 "require_approval_for_fork_pr_workflows": false}
							"""
			),
			Map.entry("/autolinks", "[]"),
			Map.entry("/actions/policies", """
					{"total_count": 0, "policies": []}
					"""),
			Map.entry("/labels", "[]"),
			Map.entry("/keys", "[]"),
			Map.entry("/actions/oidc/customization/sub", """
					{"use_default": false, "include_claim_keys": ["repo"],
					 "use_immutable_subject": false}
					"""),
			Map.entry("/actions/cache/retention-limit", """
					{"max_cache_retention_days": 7}
					"""),
			Map.entry("/actions/cache/storage-limit", """
					{"max_cache_size_gb": 10}
					"""),
			Map.entry("/interaction-limits/pulls/creation-cap", """
					{"enabled": false, "max_open_pull_requests": 1,
					 "include_drafts": false}
					"""),
			Map.entry("/interaction-limits/pulls/bypass-list", "[]"),
			Map.entry("/codespaces/secrets", "{\"secrets\": []}"),
			Map.entry("/agents/secrets", "{\"secrets\": []}"),
			Map.entry("/agents/variables", "{\"variables\": []}"),
			Map.entry("/dependabot/runner-settings", """
					{"runner_type": "standard"}
					"""),
			Map.entry("/copilot/code-review/settings", """
					{"review_effort": {"configured": null},
					 "available_review_efforts": ["lite"],
					 "severity_filter": "no_filter",
					 "custom_instructions_enabled": true,
					 "mcp_enabled": true, "cross_repo_context_enabled": true}
					"""),
			Map.entry("/code-quality/setup", """
					{"state": "configured", "runner_type": "standard",
					 "runner_label": null, "ai_findings_option": "disabled"}
					"""),
			Map.entry("/code-scanning/ai-scan", """
					{"pr_scan": "enabled", "repository_scan": "enabled",
					 "scheduled_repository_scan": "enabled"}
					"""),
			Map.entry("/automated-security-fixes", "{\"enabled\": true}"),
			Map.entry(
					"/immutable-releases",
					"{\"enabled\": true, \"enforced_by_owner\": false}"
			),
			Map.entry("/private-vulnerability-reporting", """
					{"enabled": true}
					"""),
			Map.entry("/code-scanning/default-setup", """
					{"state": "configured", "query_suite": "default",
					 "threat_model": "remote", "runner_type": "standard"}
					"""),
			Map.entry("/collaborators", "[]"),
			Map.entry("/teams", "[]")
	);

	/** A field missing from {@code declaredBy} would never be compared. */
	@ParameterizedTest
	@MethodSource
	void oneDeclaredFieldIsEnoughToCompareIt(
			String drift,
			String repository,
			UnaryOperator<Drifty.Repository> declare,
			WireMockRuntimeInfo wm
	) throws Exception {
		stubFor(any(anyUrl()).willReturn(ok()));
		stubFor(get(urlPathEqualTo("/orgs/acme/repos")).willReturn(okJson("""
				[{"name": "widget", "archived": false, "visibility": "public"}]
				""")));
		stubFor(get(urlPathEqualTo(WIDGET)).willReturn(okJson(repository)));
		stubFor(
				GraphQlStub
						.answering(GraphQlStub.sections(null, null, null, true))
		);
		ANSWERS.forEach(
				(path, answer) -> stubFor(
						get(urlPathEqualTo(WIDGET + path))
								.willReturn(okJson(answer))
				)
		);
		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		var managed = new Drifty.Managed(
				Drifty.ManageMode.ONLY,
				List.of(group(drift))
		);

		var entry = new RepositoryChecker(client, false)
				.check(
						"acme",
						client.listOrgRepos("acme").orElseThrow(),
						List.of(
								declare.apply(Desired.repository("widget"))
										.withManaged(managed)
						)
				)
				.getFirst();

		assertThat(entry.error()).isNull();
		assertThat(entry.diffs()).containsExactly(drift.split("\n"));
	}

	static Drifty.GroupName group(String drift) {
		return Stream.of(Drifty.GroupName.values())
				.filter(
						group -> drift.split("[.:]")[0].equals(group.toString())
				)
				.findAny()
				.orElseThrow();
	}

	static Stream<Arguments> oneDeclaredFieldIsEnoughToCompareIt() {
		return Stream.of(
				actions(
						"enabled: want=false got=true",
						c -> c.withEnabled(false)
				),
				actions(
						"allowed_actions: want=all got=selected",
						c -> c.withAllowedActions(Drifty.AllowedActions.ALL)
				),
				actions(
						"sha_pinning_required: want=true got=false",
						c -> c.withShaPinningRequired(true)
				),
				allowList(
						"github_owned_allowed: want=false got=true",
						c -> c.withGithubOwnedAllowed(false)
				),
				allowList(
						"verified_allowed: want=false got=true",
						c -> c.withVerifiedAllowed(false)
				),
				allowList(
						"patterns_allowed extra: [octo/*]",
						c -> c.withPatternsAllowed(List.of())
				),
				publicly(
						"fork_pull_request_approval: want=all_external_contributors got=first_time_contributors",
						r -> r.withForkPullRequestApproval(
								Drifty.ForkPullRequestApproval.ALL_EXTERNAL_CONTRIBUTORS
						)
				),
				publicly(
						"artifact_and_log_retention.days: want=30 got=90",
						r -> r.withArtifactAndLogRetentionDays(30L)
				),
				privately(
						"actions_access_level: want=user got=none",
						r -> r.withActionsAccessLevel(
								Drifty.ActionsAccessLevel.USER
						)
				),
				forks(
						"run_workflows: want=false got=true",
						c -> c.withRunWorkflows(false)
				),
				forks(
						"send_write_tokens: want=false got=true",
						c -> c.withSendWriteTokens(false)
				),
				forks(
						"send_secrets_and_variables: want=false got=true",
						c -> c.withSendSecretsAndVariables(false)
				),
				forks(
						"require_approval: want=true got=false",
						c -> c.withRequireApproval(true)
				),
				publicly(
						"actions_policies.ci: missing",
						r -> r.withActionsPolicies(
								Map.of(
										"ci",
										Desired.actionsPolicy()
												.withRequireLockfile(true)
								)
						)
				),
				publicly(
						"autolinks.BUG-: missing",
						r -> r.withAutolinks(
								Map.of(
										"BUG-",
										Desired.autolink(
												"https://example.com/<num>"
										)
								)
						)
				),
				publicly(
						"labels.bug: missing",
						r -> r.withLabels(Map.of("bug", Desired.label()))
				),
				oidc(
						"use_default: want=true got=false",
						c -> c.withUseDefault(true)
				),
				oidc(
						"include_claim_keys: want=[actor] got=[repo]",
						c -> c.withIncludeClaimKeys(List.of("actor"))
				),
				oidc(
						"use_immutable_subject: want=true got=false",
						c -> c.withUseImmutableSubject(true)
				),
				publicly(
						"actions_cache.retention_days: want=3 got=7",
						r -> r.withActionsCache(
								r.actionsCache.withRetentionDays(3L)
						)
				),
				publicly(
						"actions_cache.max_size_gb: want=5 got=10",
						r -> r.withActionsCache(
								r.actionsCache.withMaxSizeGb(5L)
						)
				),
				limit("enabled: want=true got=false", c -> c.withEnabled(true)),
				limit(
						"max_open_pull_requests: want=5 got=1",
						c -> c.withMaxOpenPullRequests(5L)
				),
				limit(
						"include_drafts: want=true got=false",
						c -> c.withIncludeDrafts(true)
				),
				limit(
						"bypass_users.octocat: missing",
						c -> c.withBypassUsers(List.of("octocat"))
				),
				publicly(
						"deploy_keys.ci: missing",
						r -> r.withDeployKeys(
								List.of(
										Desired.deployKey(
												"ci",
												"ssh-ed25519 AAAA"
										)
								)
						)
				),
				publicly(
						"codespaces_secrets.TOKEN: missing",
						r -> r.withCodespacesSecrets(List.of("TOKEN"))
				),
				publicly(
						"agents_secrets.TOKEN: missing",
						r -> r.withAgentsSecrets(List.of("TOKEN"))
				),
				publicly(
						"agents_variables.STAGE: missing",
						r -> r.withAgentsVariables(Map.of("STAGE", "test"))
				),
				privately(
						"dependabot_runner.runner_type: want=labeled got=standard\n"
								+ "dependabot_runner.runner_label: want=big got=null",
						r -> r.withDependabotRunner(
								new Drifty.DependabotRunner(
										Drifty.DependabotRunnerType.LABELED,
										"big",
										null
								)
						)
				),
				publicly(
						"issue_creation_policy: want=collaborators_only got=all",
						r -> r.withIssueCreationPolicy(
								Drifty.IssueCreationPolicy.COLLABORATORS_ONLY
						)
				),
				publicly(
						"sponsorships: want=true got=false",
						r -> r.withHasSponsorships(true)
				),
				publicly(
						"vulnerability_alerts.enabled: want=false got=true",
						r -> r.withVulnerabilityAlerts(false)
				),
				privately(
						"automated_security_fixes.enabled: want=false got=true",
						r -> r.withAutomatedSecurityFixes(false)
				),
				publicly(
						"immutable_releases.enabled: want=false got=true",
						r -> r.withImmutableReleases(false)
				),
				publicly(
						"private_vulnerability_reporting.enabled: want=false got=true",
						r -> r.withPrivateVulnerabilityReporting(false)
				),
				publicly(
						"code_scanning_default_setup.enabled: want=false got=true",
						r -> r.withCodeScanningDefaultSetup(false)
				),
				scanning(
						"query_suite: want=extended got=default",
						c -> c.withQuerySuite(
								Drifty.CodeScanningQuerySuite.EXTENDED
						)
				),
				scanning(
						"threat_model: want=remote_and_local got=remote",
						c -> c.withThreatModel(
								Drifty.CodeScanningThreatModel.REMOTE_AND_LOCAL
						)
				),
				scanning(
						"runner_type: want=labeled got=standard",
						c -> c.withRunnerType(
								Drifty.RepositoryCodeScanningRunnerType.LABELED
						)
				),
				publicly(
						"collaborators.alice: want=role \"Reviewer\" got=null",
						r -> r.withCollaboratorCustomRoles(
								Map.of("alice", "Reviewer")
						)
				),
				publicly(
						"collaborators.teams.core: want=role \"Reviewer\" got=null",
						r -> r.withTeamCustomRoles(Map.of("core", "Reviewer"))
				),
				review(
						"review_effort: want=lite got=inherit",
						c -> c.withReviewEffort("lite")
				),
				review(
						"severity_filter: want=low got=no_filter",
						c -> c.withSeverityFilter(
								Drifty.CopilotReviewSeverityFilter.LOW
						)
				),
				review(
						"custom_instructions: want=false got=true",
						c -> c.withCustomInstructions(false)
				),
				review("mcp: want=false got=true", c -> c.withMcp(false)),
				review(
						"public_repository_search: want=false got=true",
						c -> c.withPublicRepositorySearch(false)
				),
				quality(
						"enabled: want=false got=true",
						c -> c.withEnabled(false)
				),
				quality(
						"runner_type: want=labeled got=standard",
						c -> c.withRunnerType(
								Drifty.RepositoryCodeScanningRunnerType.LABELED
						)
				),
				quality(
						"runner_label: want=quality got=null",
						c -> c.withRunnerLabel("quality")
				),
				quality(
						"ai_findings: want=on_push got=disabled",
						c -> c.withAiFindings(
								Drifty.CodeQualityAiFindings.ON_PUSH
						)
				),
				aiScan(
						"pull_requests: want=false got=true",
						c -> c.withPullRequests(false)
				),
				aiScan(
						"repository: want=false got=true",
						c -> c.withRepository(false)
				),
				aiScan(
						"scheduled: want=false got=true",
						c -> c.withScheduled(false)
				)
		);
	}

	/** What the parameters above leave out would go unnoticed otherwise. */
	@Test
	void everyReadIsDeclaredByACase() {
		var declared = oneDeclaredFieldIsEnoughToCompareIt()
				.map(OptInReadsTest::declaredBy)
				.flatMap(reads -> fields("(\\w+)=(?:true|\\[[^\\]]+])", reads))
				.toList();

		assertThat(fields("(\\w+)=", OptInReads.ALL)).isNotEmpty()
				.isSubsetOf(declared);
	}

	/** By the record's own text, since a native image has no reflection. */
	private static Stream<String> fields(String pattern, OptInReads reads) {
		return Pattern.compile(pattern)
				.matcher(reads.toString())
				.results()
				.map(match -> match.group(1));
	}

	@SuppressWarnings("unchecked")
	private static OptInReads declaredBy(Arguments arguments) {
		var declare = (UnaryOperator<Drifty.Repository>) arguments.get()[2];
		return OptInReads
				.declaredBy(declare.apply(Desired.repository("widget")));
	}

	private static Arguments publicly(
			String drift,
			UnaryOperator<Drifty.Repository> declare
	) {
		return Arguments.of(drift, PUBLIC, declare);
	}

	private static Arguments privately(
			String drift,
			UnaryOperator<Drifty.Repository> declare
	) {
		return Arguments.of(drift, PRIVATE, declare);
	}

	private static Arguments actions(
			String drift,
			UnaryOperator<Drifty.RepositoryActionsPermissions> declare
	) {
		return publicly(
				"actions_permissions." + drift,
				r -> r.withActionsPermissions(
						declare.apply(r.actionsPermissions)
				)
		);
	}

	private static Arguments allowList(
			String drift,
			UnaryOperator<Drifty.RepositorySelectedActions> declare
	) {
		return actions(
				"selected_actions." + drift,
				c -> c.withSelectedActions(
						declare.apply(Desired.repositorySelectedActions())
				)
		);
	}

	private static Arguments forks(
			String drift,
			UnaryOperator<Drifty.PrivateForkPullRequestWorkflows> declare
	) {
		return privately(
				"private_fork_pull_request_workflows." + drift,
				r -> r.withPrivateForkPullRequestWorkflows(
						declare.apply(r.privateForkPullRequestWorkflows)
				)
		);
	}

	private static Arguments oidc(
			String drift,
			UnaryOperator<Drifty.OidcSubjectClaim> declare
	) {
		return publicly(
				"oidc_subject_claim." + drift,
				r -> r.withOidcSubjectClaim(declare.apply(r.oidcSubjectClaim))
		);
	}

	private static Arguments limit(
			String drift,
			UnaryOperator<Drifty.PullRequestLimit> declare
	) {
		return publicly(
				"pull_request_limit." + drift,
				r -> r.withPullRequestLimit(declare.apply(r.pullRequestLimit))
		);
	}

	private static Arguments scanning(
			String drift,
			UnaryOperator<Drifty.RepositoryCodeScanningDefaultSetupOptions> declare
	) {
		return publicly(
				"code_scanning_default_setup." + drift,
				r -> r.withCodeScanningDefaultSetupOptions(
						declare.apply(r.codeScanningDefaultSetupOptions)
				)
		);
	}

	private static Arguments review(
			String drift,
			UnaryOperator<Drifty.CopilotCodeReview> declare
	) {
		return publicly(
				"copilot_code_review." + drift,
				r -> r.withCopilotCodeReview(declare.apply(r.copilotCodeReview))
		);
	}

	private static Arguments aiScan(
			String drift,
			UnaryOperator<Drifty.RepositoryAiScan> declare
	) {
		return publicly(
				"ai_scan." + drift,
				r -> r.withAiScan(declare.apply(r.aiScan))
		);
	}

	private static Arguments quality(
			String drift,
			UnaryOperator<Drifty.CodeQuality> declare
	) {
		return publicly(
				"code_quality." + drift,
				r -> r.withCodeQuality(declare.apply(r.codeQuality))
		);
	}

}
