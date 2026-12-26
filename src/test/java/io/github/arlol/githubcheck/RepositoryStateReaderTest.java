package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.actual.ActualAutolink;
import io.github.arlol.githubcheck.actual.ActualCustomPropertyValue;
import io.github.arlol.githubcheck.actual.ActualRuleset;
import io.github.arlol.githubcheck.actual.ActualVariable;
import io.github.arlol.githubcheck.actual.ActualWebhook;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.actual.ActualWorkflow;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.WorkflowState;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.RepositorySummaryResponse;
import io.github.arlol.githubcheck.client.WorkflowPermissions;
import io.github.arlol.githubcheck.drift.ManagedGroups;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.GraphQlStub;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

/**
 * Covers {@link RepositoryChecker#fetchState}, which fans out across the whole
 * read side of the GitHub API. The three cases are the three shapes that
 * fan-out takes: a public repository (everything is fetched), a private one
 * (branch protections are skipped) and an archived one (GitHub does not expose
 * the security settings, so they all read false).
 */
@ExtendWith(LoopbackWireMock.class)
class RepositoryStateReaderTest {

	private static final ObjectMapper MAPPER = new ObjectMapper()
			.setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
			.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
			.configure(
					DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
					false
			);

	/**
	 * The primitive fields the client's strict mapper requires; the tests vary
	 * only the {@code security_and_analysis} block on top of this.
	 */
	private static final String REPO_DETAILS_FIELDS = """
			"id": 1,
			"name": "repo",
			"private": false,
			"fork": false,
			"archived": false,
			"disabled": false,
			"is_template": false,
			"visibility": "public",
			"default_branch": "main",
			"has_issues": true,
			"has_projects": true,
			"has_wiki": true,
			"has_discussions": false,
			"has_pages": %s,
			"allow_forking": true,
			"web_commit_signoff_required": false,
			"allow_squash_merge": true,
			"allow_merge_commit": true,
			"allow_rebase_merge": true,
			"allow_auto_merge": false,
			"delete_branch_on_merge": false,
			"allow_update_branch": false,
			"squash_merge_commit_title": "COMMIT_OR_PR_TITLE",
			"squash_merge_commit_message": "COMMIT_MESSAGES",
			"merge_commit_title": "MERGE_MESSAGE",
			"merge_commit_message": "PR_TITLE"
			""";

	private static final RepoRef REF = new RepoRef("owner", "repo");

	private RepositoryStateReader reader;

	@BeforeEach
	void setUp(WireMockRuntimeInfo wm) {
		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		reader = new RepositoryStateReader(client, FetchFailures.STRICT);
		// Four groups read one query; a test about any other group only needs
		// it not to fail.
		stubFor(GraphQlStub.atDefaults());
	}

	@Test
	void publicRepo_fetchesEverything() throws Exception {
		stubRepoDetails("""
				,"owner": {"login": "owner", "type": "Organization"}
				,"security_and_analysis": {
					"secret_scanning": {"status": "enabled"},
					"secret_scanning_push_protection": {"status": "enabled"},
					"secret_scanning_non_provider_patterns": {
						"status": "disabled"
					},
					"secret_scanning_validity_checks": {"status": "enabled"},
					"dependabot_security_updates": {"status": "enabled"}
				}
				""", true);
		stubSecurityEndpoints();
		stubStandardEndpoints();
		stubFor(
				GraphQlStub.answering(
						GraphQlStub.sections(
								"""
										{
										  "databaseId": 42, "name": "main-rules",
										  "target": "BRANCH", "enforcement": "ACTIVE",
										  "source": {"__typename": "Repository"},
										  "bypassActors": {"nodes": []},
										  "rules": {"nodes": []}
										}
										""",
								"""
										{
										  "pattern": "main",
										  "matchingRefs": {"nodes": [{"name": "main"}]},
										  "isAdminEnforced": true, "requiresLinearHistory": true,
										  "requiresStatusChecks": false, "requiresApprovingReviews": false,
										  "restrictsPushes": false
										}
										""",
								"""
										{"permission": "WRITE", "node": {"login": "alice"}}
										""",
								true
						)
				)
		);

		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/teams"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/pages"))
						.willReturn(okJson("""
										{
									"build_type": "workflow",
									"custom_404": false,
									"public": true,
									"https_enforced": true
								}
										"""))
		);

		RepositoryState state = reader.fetchState(
				REF,
				summary(false, "public"),
				ManagedGroups.all(Drifty.GroupName.class)
		);

		assertThat(state.workflows()).containsExactly(
				new ActualWorkflow(3L, "main.yaml", WorkflowState.ACTIVE)
		);
		assertThat(state.name()).isEqualTo("repo");
		assertThat(state.vulnerabilityAlerts()).isTrue();
		assertThat(state.automatedSecurityFixes()).isTrue();
		assertThat(state.immutableReleases()).isTrue();
		assertThat(state.privateVulnerabilityReporting()).isTrue();
		assertThat(state.codeScanningDefaultSetup()).isTrue();
		assertThat(state.securityAndAnalysis().secretScanning()).isTrue();
		assertThat(state.securityAndAnalysis().secretScanningPushProtection())
				.isTrue();
		assertThat(
				state.securityAndAnalysis().secretScanningNonProviderPatterns()
		).isFalse();
		assertThat(state.securityAndAnalysis().secretScanningValidityChecks())
				.isTrue();

		assertThat(state.branchProtections()).containsOnlyKeys("main");
		assertThat(state.branchProtections().get("main").enforceAdmins())
				.isTrue();
		assertThat(state.rulesets()).singleElement()
				.satisfies(r -> assertThat(r.name()).isEqualTo("main-rules"));
		assertThat(state.pages()).isPresent();
		assertThat(state.actionSecrets()).singleElement()
				.satisfies(s -> assertThat(s.name()).isEqualTo("TOKEN"));
		assertThat(state.environments()).containsOnlyKeys("prod");
		assertThat(state.environmentSecrets().get("prod")).singleElement()
				.satisfies(s -> assertThat(s.name()).isEqualTo("DEPLOY_KEY"));
		assertThat(state.actionVariables()).singleElement()
				.extracting(ActualVariable::value)
				.isEqualTo("eu");
		assertThat(state.environmentVariables().get("prod")).singleElement()
				.extracting(ActualVariable::name)
				.isEqualTo("TIER");
		assertThat(state.webhooks()).singleElement()
				.extracting(ActualWebhook::url)
				.isEqualTo("https://example.com/hook");
		assertThat(state.collaborators().users())
				.containsExactly(Map.entry("alice", "push"));
		assertThat(state.collaborators().teams()).isEmpty();
		assertThat(state.customPropertyValues()).containsExactly(
				new ActualCustomPropertyValue("tier", "gold", List.of()),
				new ActualCustomPropertyValue("tags", null, List.of("a", "b")),
				new ActualCustomPropertyValue("unset", null, List.of())
		);
		assertThat(state.workflowPermissions().defaultWorkflowPermissions())
				.isEqualTo(
						WorkflowPermissions.DefaultWorkflowPermissions.WRITE
				);
		assertThat(state.workflowPermissions().canApprovePullRequestReviews())
				.isTrue();
	}

	/**
	 * Every other managed group is stubbed with a valid response so the
	 * branch-protection read is the only one that can fail — proving the
	 * default {@link FetchFailures#STRICT} still lets a group's failure end the
	 * whole read, the way it always has. Only {@code --export} passes a
	 * {@link FetchFailures#collecting()} that tolerates this.
	 */
	@Test
	void aForbiddenGroupStillFailsFetchStateByDefault() throws Exception {
		stubRepoDetails("""
				,"security_and_analysis": {
					"secret_scanning": {"status": "enabled"},
					"secret_scanning_push_protection": {"status": "enabled"},
					"secret_scanning_non_provider_patterns": {
						"status": "disabled"
					},
					"secret_scanning_validity_checks": {"status": "enabled"}
				}
				""");
		stubSecurityEndpoints();
		stubStandardEndpoints();

		stubFor(
				GraphQlStub.answering(
						"""
								{
								  "data": {
								    "rs": {"rulesets": {"nodes": []}},
								    "bp": null,
								    "co": {"collaborators": {"edges": []}},
								    "va": {"hasVulnerabilityAlertsEnabled": true}
								  },
								  "errors": [{
								    "type": "FORBIDDEN",
								    "path": ["bp", "branchProtectionRules"],
								    "message": "Resource not accessible by personal access token"
								  }]
								}
								"""
				)
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/pages"))
						.willReturn(aResponse().withStatus(404))
		);

		assertThatThrownBy(
				() -> reader.fetchState(
						REF,
						summary(false, "public"),
						ManagedGroups.all(Drifty.GroupName.class)
				)
		).isInstanceOf(GitHubApiException.class)
				.hasMessageContaining("not accessible");
	}

	@Test
	void aRepositoryWithNothingConfigured_readsAsEmpty() throws Exception {
		stubRepoDetails("");
		stubSecurityEndpoints();
		stubStandardEndpoints();
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/rulesets"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/pages"))
						.willReturn(aResponse().withStatus(404))
		);

		RepositoryState state = reader.fetchState(
				REF,
				summary(false, "private"),
				ManagedGroups.all(Drifty.GroupName.class)
		);

		assertThat(state.branchProtections()).isEmpty();
		assertThat(state.rulesets()).isEmpty();
		assertThat(state.pages()).isEmpty();
		// A repository with no security_and_analysis block reads as disabled
		// rather than blowing up on the missing object.
		assertThat(state.securityAndAnalysis().secretScanning()).isFalse();
		assertThat(state.securityAndAnalysis().secretScanningPushProtection())
				.isFalse();
		assertThat(
				state.securityAndAnalysis().secretScanningNonProviderPatterns()
		).isFalse();
		assertThat(state.securityAndAnalysis().secretScanningValidityChecks())
				.isFalse();
		assertThat(state.vulnerabilityAlerts()).isFalse();
	}

	@Test
	void archivedRepo_skipsSecuritySettings() throws Exception {
		stubRepoDetails("""
				,"security_and_analysis": {
					"secret_scanning": {"status": "enabled"}
				}
				""");
		stubStandardEndpoints();

		RepositoryState state = reader.fetchState(
				REF,
				summary(true, "public"),
				ManagedGroups.all(Drifty.GroupName.class)
		);

		// None of the security endpoints are stubbed: reaching any of them
		// would fail the request, so passing proves they are all skipped.
		assertThat(state.vulnerabilityAlerts()).isNull();
		assertThat(state.automatedSecurityFixes()).isFalse();
		assertThat(state.immutableReleases()).isNull();
		assertThat(state.privateVulnerabilityReporting()).isNull();
		assertThat(state.codeScanningDefaultSetup()).isNull();

		// The secret-scanning toggles ride along on the repository response,
		// which is fetched for archived repos too, so they report what it says
		// rather than being zeroed. Zeroing them made an archived repo that
		// config wants unarchived report drift on settings that were already
		// correct.
		assertThat(state.securityAndAnalysis().secretScanning()).isTrue();
		assertThat(state.securityAndAnalysis().secretScanningPushProtection())
				.isFalse();
		assertThat(
				state.securityAndAnalysis().secretScanningNonProviderPatterns()
		).isFalse();
		assertThat(state.securityAndAnalysis().secretScanningValidityChecks())
				.isFalse();

		assertThat(state.branchProtections()).isEmpty();
		assertThat(state.rulesets()).isEmpty();
		assertThat(state.pages()).isEmpty();
		// Secrets, environments and workflow permissions are still read.
		assertThat(state.actionSecrets()).hasSize(1);
		assertThat(state.environments()).containsOnlyKeys("prod");
		verify(
				0,
				getRequestedFor(
						urlPathEqualTo("/repos/owner/repo/actions/workflows")
				)
		);
	}

	@Test
	void immutableReleasesAbsent_readsAsDisabled() throws Exception {
		stubRepoDetails("");
		stubSecurityEndpoints();
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/immutable-releases"))
						.willReturn(aResponse().withStatus(404))
		);
		stubStandardEndpoints();
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/rulesets"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/pages"))
						.willReturn(aResponse().withStatus(404))
		);

		RepositoryState state = reader.fetchState(
				REF,
				summary(false, "private"),
				ManagedGroups.all(Drifty.GroupName.class)
		);

		assertThat(state.immutableReleases()).isFalse();
	}

	@Test
	void orgLevelRulesets_areNotFetchedOrReported() throws Exception {
		stubRepoDetails("");
		stubSecurityEndpoints();
		stubStandardEndpoints();
		stubFor(GraphQlStub.answering(GraphQlStub.sections("""
				{
				  "databaseId": 42, "name": "repo-rules",
				  "target": "BRANCH", "enforcement": "ACTIVE",
				  "source": {"__typename": "Repository"},
				  "bypassActors": {"nodes": []},
				  "rules": {"nodes": []}
				}, {
				  "databaseId": 99, "name": "org-rules",
				  "target": "BRANCH", "enforcement": "ACTIVE",
				  "source": {"__typename": "Organization"},
				  "bypassActors": {"nodes": []},
				  "rules": {"nodes": []}
				}
				""", null, null, true)));
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/pages"))
						.willReturn(aResponse().withStatus(404))
		);

		RepositoryState state = reader.fetchState(
				REF,
				summary(false, "public"),
				ManagedGroups.all(Drifty.GroupName.class)
		);

		assertThat(state.rulesets()).singleElement()
				.satisfies(r -> assertThat(r.name()).isEqualTo("repo-rules"));
		verify(
				0,
				getRequestedFor(urlPathEqualTo("/repos/owner/repo/rulesets/99"))
		);
	}

	/**
	 * GraphQL names dismissal actors and required reviewers by node id, so a
	 * ruleset that has either is read again over REST, and only that one.
	 */
	@Test
	void aRulesetWithReviewersOrDismissalActors_isReadAgainOverRest()
			throws Exception {
		stubRepoDetails("");
		stubSecurityEndpoints();
		stubStandardEndpoints();
		stubFor(GraphQlStub.answering(GraphQlStub.sections("""
				{
				  "databaseId": 42, "name": "reviewed",
				  "target": "BRANCH", "enforcement": "ACTIVE",
				  "source": {"__typename": "Repository"},
				  "bypassActors": {"nodes": []},
				  "rules": {"nodes": [{"type": "PULL_REQUEST", "parameters": {
				    "__typename": "PullRequestParameters",
				    "requiredApprovingReviewCount": 1,
				    "dismissalRestriction": {"enabled": true},
				    "requiredReviewers": [{"minimumApprovals": 1}]
				  }}]}
				}, {
				  "databaseId": 43, "name": "plain",
				  "target": "BRANCH", "enforcement": "ACTIVE",
				  "source": {"__typename": "Repository"},
				  "bypassActors": {"nodes": []},
				  "rules": {"nodes": [{"type": "PULL_REQUEST", "parameters": {
				    "__typename": "PullRequestParameters",
				    "requiredApprovingReviewCount": 1,
				    "dismissalRestriction": {"enabled": false},
				    "requiredReviewers": []
				  }}]}
				}
				""", null, null, true)));
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/rulesets/42")).willReturn(
						okJson(
								"""
										{"id": 42, "name": "reviewed", "target": "branch",
										 "enforcement": "active", "source_type": "Repository",
										 "rules": [{"type": "pull_request", "parameters": {
										   "required_approving_review_count": 1,
										   "dismissal_restriction": {"enabled": true,
										     "allowed_actors": [{"id": 7, "type": "Team"}]},
										   "required_reviewers": [{"file_patterns": ["src/**"],
										     "minimum_approvals": 1,
										     "reviewer": {"id": 8, "type": "Team"}}]
										 }}]}
										"""
						)
				)
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/pages"))
						.willReturn(aResponse().withStatus(404))
		);

		RepositoryState state = reader.fetchState(
				REF,
				summary(false, "public"),
				ManagedGroups.all(Drifty.GroupName.class)
		);

		var reviewed = state.rulesets()
				.stream()
				.filter(r -> r.name().equals("reviewed"))
				.findFirst()
				.orElseThrow()
				.pullRequest();
		assertThat(reviewed).isNotNull();
		assertThat(reviewed.restrictReviewDismissals()).isTrue();
		assertThat(reviewed.reviewDismissalActors())
				.containsExactly(new ActualRuleset.DismissalActor("Team", 7L));
		// REST left the bypass list out, GraphQL had said it was empty.
		assertThat(state.rulesets()).extracting(ActualRuleset::bypassActors)
				.containsOnly(List.of());
		assertThat(reviewed.requiredReviewers()).containsExactly(
				new ActualRuleset.RequiredReviewer(8L, Set.of("src/**"), 1)
		);
		verify(
				0,
				getRequestedFor(urlPathEqualTo("/repos/owner/repo/rulesets/43"))
		);
	}

	/**
	 * REST's description lists fewer rules and kinds of bypass actor than
	 * GraphQL names, so the second read may leave out what the first one saw.
	 */
	@Test
	void whatOnlyGraphQlAnswers_survivesTheSecondRead() throws Exception {
		stubRepoDetails("");
		stubSecurityEndpoints();
		stubStandardEndpoints();
		stubFor(GraphQlStub.answering(GraphQlStub.sections("""
				{
				  "databaseId": 42, "name": "reviewed",
				  "target": "BRANCH", "enforcement": "ACTIVE",
				  "source": {"__typename": "Repository"},
				  "bypassActors": {"nodes": [
				    {"bypassMode": "ALWAYS", "enterpriseOwner": true},
				    {"bypassMode": "ALWAYS",
				     "actor": {"__typename": "Team", "databaseId": 5}}]},
				  "rules": {"nodes": [
				    {"type": "SECRET_SCANNING", "parameters": null},
				    {"type": "PULL_REQUEST", "parameters": {
				      "__typename": "PullRequestParameters",
				      "requiredReviewers": [{"minimumApprovals": 1}]}}]}
				}
				""", null, null, true)));
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/rulesets/42")).willReturn(
						okJson(
								"""
										{"id": 42, "name": "reviewed", "target": "branch",
										 "enforcement": "active", "source_type": "Repository",
										 "bypass_actors": [{"actor_id": 5,
										   "actor_type": "Team", "bypass_mode": "always"}],
										 "rules": [{"type": "pull_request", "parameters": {
										   "required_reviewers": [{"file_patterns": ["src/**"],
										     "minimum_approvals": 1,
										     "reviewer": {"id": 8, "type": "Team"}}]}}]}
										"""
						)
				)
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/pages"))
						.willReturn(aResponse().withStatus(404))
		);

		RepositoryState state = reader.fetchState(
				REF,
				summary(false, "public"),
				ManagedGroups.all(Drifty.GroupName.class)
		);

		assertThat(state.rulesets()).singleElement().satisfies(ruleset -> {
			assertThat(ruleset.unknownRules())
					.containsExactly("secret_scanning");
			assertThat(ruleset.unknownBypassActors())
					.containsExactly("EnterpriseOwner:null:always");
			assertThat(ruleset.bypassActors()).hasSize(1);
			assertThat(ruleset.pullRequest().requiredReviewers()).hasSize(1);
		});
	}

	@Test
	void unmanagedGroups_endpointsAreNeverRequested() throws Exception {
		stubRepoDetails("");
		stubSecurityEndpoints();
		stubStandardEndpoints();
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/actions/secrets"))
						.willReturn(aResponse().withStatus(403))
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/dependabot/secrets"))
						.willReturn(aResponse().withStatus(403))
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/rulesets"))
						.willReturn(aResponse().withStatus(403))
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/actions/variables"))
						.willReturn(aResponse().withStatus(403))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/owner/repo/environments/prod/variables"
						)
				).willReturn(aResponse().withStatus(403))
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/hooks"))
						.willReturn(aResponse().withStatus(403))
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/properties/values"))
						.willReturn(aResponse().withStatus(403))
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/branches"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/pages"))
						.willReturn(aResponse().withStatus(404))
		);

		ManagedGroups<Drifty.GroupName> managed = ManagedGroups.of(
				new Drifty.Managed(
						Drifty.ManageMode.ALL_EXCEPT,
						List.of(
								Drifty.GroupName.ACTION_SECRETS,
								Drifty.GroupName.DEPENDABOT_SECRETS,
								Drifty.GroupName.RULESETS,
								Drifty.GroupName.ACTION_VARIABLES,
								Drifty.GroupName.ENVIRONMENT_VARIABLES,
								Drifty.GroupName.WEBHOOKS,
								Drifty.GroupName.CUSTOM_PROPERTIES,
								Drifty.GroupName.COLLABORATORS,
								Drifty.GroupName.WORKFLOW_STATE
						)
				)
		);

		RepositoryState state = reader
				.fetchState(REF, summary(false, "public"), managed);

		assertThat(state.actionSecrets()).isEmpty();
		assertThat(state.dependabotSecrets()).isEmpty();
		verify(
				0,
				getRequestedFor(
						urlPathEqualTo("/repos/owner/repo/dependabot/secrets")
				)
		);
		assertThat(state.rulesets()).isEmpty();
		assertThat(state.actionVariables()).isEmpty();
		assertThat(state.environmentVariables()).isEmpty();
		assertThat(state.webhooks()).isEmpty();
		verify(0, getRequestedFor(urlPathEqualTo("/repos/owner/repo/hooks")));
		assertThat(state.customPropertyValues()).isEmpty();
		assertThat(state.collaborators()).isNull();
		verify(
				0,
				getRequestedFor(
						urlPathEqualTo("/repos/owner/repo/actions/workflows")
				)
		);
		verify(
				0,
				getRequestedFor(
						urlPathEqualTo("/repos/owner/repo/collaborators")
				)
		);
		verify(
				0,
				getRequestedFor(
						urlPathEqualTo("/repos/owner/repo/properties/values")
				)
		);
		verify(
				0,
				getRequestedFor(
						urlPathEqualTo("/repos/owner/repo/actions/variables")
				)
		);
		verify(
				0,
				getRequestedFor(
						urlPathEqualTo(
								"/repos/owner/repo/environments/prod/variables"
						)
				)
		);
		verify(
				0,
				getRequestedFor(
						urlPathEqualTo("/repos/owner/repo/actions/secrets")
				)
		);
		verify(
				0,
				getRequestedFor(urlPathEqualTo("/repos/owner/repo/rulesets"))
		);
	}

	/**
	 * The policy listing 404s on an environment without custom policies, so it
	 * is only sent for the one that has them — and not at all when only
	 * {@code environment_secrets} wants the environments.
	 */
	@Test
	void branchPoliciesAreReadOnlyForEnvironmentsWithCustomPolicies()
			throws Exception {
		stubRepoDetails("");
		stubSecurityEndpoints();
		stubStandardEndpoints();
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/environments"))
						.willReturn(
								okJson(
										"""
												{"environments": [
												  {"name": "prod", "deployment_branch_policy": {"protected_branches": false, "custom_branch_policies": true}},
												  {"name": "staging"}
												]}
												"""
								)
						)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/owner/repo/environments/prod/deployment-branch-policies"
						)
				).willReturn(
						okJson(
								"""
										{"total_count": 1, "branch_policies": [{"id": 5, "name": "main", "type": "branch"}]}
										"""
						)
				)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/owner/repo/environments/staging/secrets"
						)
				).willReturn(okJson("{\"secrets\": []}"))
		);

		ManagedGroups<Drifty.GroupName> environments = ManagedGroups.of(
				new Drifty.Managed(
						Drifty.ManageMode.ONLY,
						List.of(
								Drifty.GroupName.ENVIRONMENT_CONFIG,
								Drifty.GroupName.ENVIRONMENT_SECRETS
						)
				)
		);
		RepositoryState state = reader
				.fetchState(REF, summary(false, "public"), environments);

		assertThat(state.environments().get("prod").branchPolicies())
				.extracting(Object::toString)
				.containsExactly("branch:main");
		assertThat(state.environments().get("staging").branchPolicies())
				.isEmpty();
		verify(
				0,
				getRequestedFor(
						urlPathEqualTo(
								"/repos/owner/repo/environments/staging/deployment-branch-policies"
						)
				)
		);

		ManagedGroups<Drifty.GroupName> secretsOnly = ManagedGroups.of(
				new Drifty.Managed(
						Drifty.ManageMode.ONLY,
						List.of(Drifty.GroupName.ENVIRONMENT_SECRETS)
				)
		);
		reader.fetchState(REF, summary(false, "public"), secretsOnly);
		verify(
				1,
				getRequestedFor(
						urlPathEqualTo(
								"/repos/owner/repo/environments/prod/deployment-branch-policies"
						)
				)
		);
	}

	private static RepositorySummaryResponse summary(
			boolean archived,
			String visibility
	) throws Exception {
		return MAPPER.readValue(
				"""
						{
							"name": "repo",
							"archived": %s,
							"visibility": "%s"
						}
						""".formatted(archived, visibility),
				RepositorySummaryResponse.class
		);
	}

	/**
	 * Team access exists only under an organization, so the teams listing is
	 * sent for an organization-owned repository and skipped for a personal one.
	 */
	@Test
	void organizationRepo_readsTeamAccess() throws Exception {
		stubRepoDetails(
				", \"owner\": {\"login\": \"owner\", \"type\": \"Organization\"}"
		);
		stubSecurityEndpoints();
		stubStandardEndpoints();
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/branches"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/rulesets"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/pages"))
						.willReturn(aResponse().withStatus(404))
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/teams")).willReturn(
						okJson(
								"""
										[
										  {"slug": "core", "permission": "push", "access_source": "direct",
										   "permissions": {"pull": true, "triage": true, "push": true, "maintain": true, "admin": false}},
										  {"slug": "everyone", "permission": "pull", "access_source": "organization",
										   "permissions": {"pull": true, "triage": false, "push": false, "maintain": false, "admin": false}}
										]
										"""
						)
				)
		);

		RepositoryState state = reader.fetchState(
				REF,
				summary(false, "public"),
				ManagedGroups.of(
						new Drifty.Managed(
								Drifty.ManageMode.ONLY,
								List.of(Drifty.GroupName.COLLABORATORS)
						)
				)
		);

		assertThat(state.collaborators().teams())
				.containsExactly(Map.entry("core", "maintain"));
	}

	/**
	 * Custom property values are an organization feature: {@code GET
	 * /repos/{owner}/{repo}/properties/values} answers 404 for a user-owned
	 * repository whatever the token can do, and reading it unconditionally
	 * aborted every check of a personal account. It is skipped for the same
	 * reason the teams listing next to it is.
	 */
	@Test
	void personalRepo_skipsTheOrganizationOnlyEndpoints() throws Exception {
		stubRepoDetails(
				", \"owner\": {\"login\": \"owner\", \"type\": \"User\"}"
		);
		stubSecurityEndpoints();
		stubStandardEndpoints();
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/branches"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/rulesets"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/pages"))
						.willReturn(aResponse().withStatus(404))
		);
		// The 404 GitHub really answers, so the test fails the way a run did
		// if the guard goes away rather than passing on a friendly stub.
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/properties/values"))
						.willReturn(aResponse().withStatus(404))
		);

		RepositoryState state = reader.fetchState(
				REF,
				summary(false, "public"),
				ManagedGroups.all(Drifty.GroupName.class)
		);

		assertThat(state.customPropertyValues()).isEmpty();
		verify(
				0,
				getRequestedFor(
						urlPathEqualTo("/repos/owner/repo/properties/values")
				)
		);
		verify(0, getRequestedFor(urlPathEqualTo("/repos/owner/repo/teams")));
	}

	/**
	 * {@code security_and_analysis.dependabot_security_updates} on {@code GET
	 * /repos/\{owner\}/\{repo\}} is the same bit {@code
	 * /automated-security-fixes} answers, and the details response is read for
	 * eight other security groups anyway. The endpoint is stubbed to the
	 * opposite answer so the test says which of the two the state took, not
	 * merely that it got one.
	 */
	@Test
	void automatedSecurityFixesIsReadFromTheRepositoryDetails()
			throws Exception {
		stubRepoDetails("""
				,"owner": {"login": "owner", "type": "User"}
				,"security_and_analysis": {
					"dependabot_security_updates": {"status": "enabled"}
				}
				""");
		stubSecurityEndpoints();
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/owner/repo/automated-security-fixes"
						)
				).willReturn(okJson("{\"enabled\": false}"))
		);
		stubStandardEndpoints();
		stubEmptyListings();

		RepositoryState state = reader.fetchState(
				REF,
				summary(false, "public"),
				ManagedGroups.all(Drifty.GroupName.class)
		);

		assertThat(state.automatedSecurityFixes()).isTrue();
		verify(
				0,
				getRequestedFor(
						urlPathEqualTo(
								"/repos/owner/repo/automated-security-fixes"
						)
				)
		);
	}

	/**
	 * GitHub omits {@code security_and_analysis} altogether on a private
	 * repository of an organization without the security features — every
	 * repository of one Free-plan organization, checked under a token with full
	 * administration. Reading the absent section as {@code false} reported
	 * drift on four repositories that had Dependabot security updates on, and a
	 * {@code --fix} would have re-sent the same PUT on every run.
	 */
	@Test
	void automatedSecurityFixesIsAskedForWhenTheDetailsOmitSecurityAndAnalysis()
			throws Exception {
		stubRepoDetails(
				", \"owner\": {\"login\": \"owner\", \"type\": \"User\"}"
		);
		stubSecurityEndpoints();
		stubStandardEndpoints();
		stubEmptyListings();

		RepositoryState state = reader.fetchState(
				REF,
				summary(false, "public"),
				ManagedGroups.all(Drifty.GroupName.class)
		);

		assertThat(state.automatedSecurityFixes()).isTrue();
		verify(
				1,
				getRequestedFor(
						urlPathEqualTo(
								"/repos/owner/repo/automated-security-fixes"
						)
				)
		);
	}

	/** The 404 the endpoint answers for a repository that has them off. */
	@Test
	void automatedSecurityFixesAbsent_readsAsDisabled() throws Exception {
		stubRepoDetails(
				", \"owner\": {\"login\": \"owner\", \"type\": \"User\"}"
		);
		stubSecurityEndpoints();
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/owner/repo/automated-security-fixes"
						)
				).willReturn(aResponse().withStatus(404))
		);
		stubStandardEndpoints();
		stubEmptyListings();

		RepositoryState state = reader.fetchState(
				REF,
				summary(false, "public"),
				ManagedGroups.all(Drifty.GroupName.class)
		);

		assertThat(state.automatedSecurityFixes()).isFalse();
	}

	/**
	 * A token that may not read the endpoint fails the entry rather than
	 * reporting the setting off, which is what every other security endpoint
	 * does under {@link FetchFailures#STRICT} — and the reason the details
	 * response is preferred wherever it carries the section.
	 */
	@Test
	void automatedSecurityFixesForbidden_failsTheRead() throws Exception {
		stubRepoDetails(
				", \"owner\": {\"login\": \"owner\", \"type\": \"User\"}"
		);
		stubSecurityEndpoints();
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/owner/repo/automated-security-fixes"
						)
				).willReturn(aResponse().withStatus(403))
		);
		stubStandardEndpoints();
		stubEmptyListings();

		assertThatThrownBy(
				() -> reader.fetchState(
						REF,
						summary(false, "public"),
						ManagedGroups.all(Drifty.GroupName.class)
				)
		).isInstanceOf(GitHubApiException.class)
				.hasMessageContaining("automated-security-fixes");
	}

	/**
	 * {@code has_pages} on the listing the checker already holds answers what
	 * {@code GET /repos/\{owner\}/\{repo\}/pages} answers with a 404: there is
	 * no site. 37 of one account's 45 active repositories spent a request on
	 * that 404.
	 */
	@Test
	void pagesIsNotRequestedWhenTheListingSaysThereIsNoSite() throws Exception {
		stubRepoDetails(
				", \"owner\": {\"login\": \"owner\", \"type\": \"User\"}"
		);
		stubSecurityEndpoints();
		stubStandardEndpoints();
		stubEmptyListings();

		RepositoryState state = reader.fetchState(
				REF,
				summaryWithoutPages(),
				ManagedGroups.all(Drifty.GroupName.class)
		);

		assertThat(state.pages()).isEmpty();
		verify(0, getRequestedFor(urlPathEqualTo("/repos/owner/repo/pages")));
	}

	// ─── Lists the query cuts off
	// ──────────────────────────────────────

	private static final String CUT_OFF_RULESET = """
			{
			  "databaseId": 42, "name": "main-rules",
			  "target": "BRANCH", "enforcement": "ACTIVE",
			  "source": {"__typename": "Repository"},
			  "bypassActors": {"nodes": [{"bypassMode": "ALWAYS", "organizationAdmin": true}]},
			  "rules": {"nodes": [{"type": "DELETION", "parameters": null}]}
			}
			""";

	private RepositoryState only(Drifty.GroupName group) throws Exception {
		stubRepoDetails(
				", \"owner\": {\"login\": \"owner\", \"type\": \"User\"}"
		);
		return reader.fetchState(
				REF,
				summary(false, "public"),
				ManagedGroups.of(
						new Drifty.Managed(
								Drifty.ManageMode.ONLY,
								List.of(group)
						)
				)
		);
	}

	/** A PUT built on a short list would drop what is not on it. */
	@Test
	void aRulesetWithACutOffListIsReadAgainOverRest() throws Exception {
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/rulesets/42")).willReturn(
						okJson(
								"""
										{"id": 42, "name": "main-rules", "target": "branch",
										 "enforcement": "active", "source_type": "Repository",
										 "bypass_actors": [
										   {"actor_type": "OrganizationAdmin", "bypass_mode": "always"},
										   {"actor_type": "DeployKey", "bypass_mode": "always"}],
										 "rules": [{"type": "deletion"}, {"type": "non_fast_forward"}]}
										"""
						)
				)
		);

		for (String list : List.of("bypassActors", "rules")) {
			stubFor(
					GraphQlStub.answering(
							GraphQlStub.cutOff(
									list,
									GraphQlStub.sections(
											CUT_OFF_RULESET,
											null,
											null,
											true
									)
							)
					)
			);

			assertThat(only(Drifty.GroupName.RULESETS).rulesets()).as(list)
					.singleElement()
					.satisfies(ruleset -> {
						assertThat(ruleset.bypassActors()).hasSize(2);
						assertThat(ruleset.noForcePushes()).isTrue();
					});
		}
	}

	/**
	 * REST may leave out a rule or an actor drifty does not know, and its list
	 * is no shorter than the first hundred that would give it away. Taken for
	 * complete, a PUT would drop both.
	 */
	@Test
	void aCutOffRulesetKeepsTheUnknownPartsRestLeavesOut() throws Exception {
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/rulesets/42")).willReturn(
						okJson(
								"""
										{"id": 42, "name": "main-rules", "target": "branch",
										 "enforcement": "active", "source_type": "Repository",
										 "bypass_actors": [
										   {"actor_type": "OrganizationAdmin", "bypass_mode": "always"},
										   {"actor_type": "DeployKey", "bypass_mode": "always"}],
										 "rules": [{"type": "deletion"}, {"type": "non_fast_forward"}]}
										"""
						)
				)
		);
		String ruleset = """
				{
				  "databaseId": 42, "name": "main-rules",
				  "target": "BRANCH", "enforcement": "ACTIVE",
				  "source": {"__typename": "Repository"},
				  "bypassActors": {"nodes": [
				    {"bypassMode": "ALWAYS", "organizationAdmin": true},
				    {"bypassMode": "ALWAYS", "enterpriseOwner": true}]},
				  "rules": {"nodes": [{"type": "DELETION", "parameters": null},
				    {"type": "SECRET_SCANNING"}]}
				}
				""";
		stubFor(
				GraphQlStub.answering(
						GraphQlStub.cutOff(
								"bypassActors",
								GraphQlStub.cutOff(
										"rules",
										GraphQlStub.sections(
												ruleset,
												null,
												null,
												true
										)
								)
						)
				)
		);

		assertThat(only(Drifty.GroupName.RULESETS).rulesets()).singleElement()
				.satisfies(read -> {
					assertThat(read.unknownRules())
							.containsExactly("secret_scanning");
					assertThat(read.unknownBypassActors())
							.containsExactly("EnterpriseOwner:null:always");
					assertThat(read.bypassActors()).hasSize(2);
					assertThat(read.noForcePushes()).isTrue();
				});
	}

	/** Half a bypass list is no list when REST withholds the whole one. */
	@Test
	void aCutOffBypassListRestWithholdsIsWithheld() throws Exception {
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/rulesets/42")).willReturn(
						okJson(
								"""
										{"id": 42, "name": "main-rules", "target": "branch",
										 "enforcement": "active", "source_type": "Repository",
										 "rules": []}
										"""
						)
				)
		);
		stubFor(
				GraphQlStub.answering(
						GraphQlStub.cutOff(
								"bypassActors",
								GraphQlStub.sections(
										CUT_OFF_RULESET,
										null,
										null,
										true
								)
						)
				)
		);

		assertThat(only(Drifty.GroupName.RULESETS).rulesets()).singleElement()
				.extracting(ActualRuleset::bypassActors)
				.isNull();
	}

	@Test
	void moreRulesetsThanTheQueryListsFailTheRead() {
		stubFor(
				GraphQlStub.answering(
						GraphQlStub.cutOff(
								"rulesets",
								GraphQlStub.sections(
										CUT_OFF_RULESET,
										null,
										null,
										true
								)
						)
				)
		);

		assertThatThrownBy(() -> only(Drifty.GroupName.RULESETS))
				.isInstanceOf(GitHubApiException.class)
				.hasMessage(
						"the repository has more than 100 rulesets, and drifty reads only the first 100. Leave rulesets out through managed"
				);
	}

	@Test
	void moreCollaboratorsThanTheQueryListsAreReadOverRest() throws Exception {
		stubFor(
				GraphQlStub.answering(
						GraphQlStub.cutOff(
								"collaborators",
								GraphQlStub.sections(
										null,
										null,
										"{\"permission\": \"WRITE\", \"node\": {\"login\": \"alice\"}}",
										true
								)
						)
				)
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/collaborators"))
						.withQueryParam("affiliation", equalTo("direct"))
						.withQueryParam("per_page", equalTo("100"))
						.willReturn(
								okJson(
										"""
												[{"login": "alice", "role_name": "write", "permissions": {"pull": true, "triage": true, "push": true, "maintain": false, "admin": false}},
												 {"login": "zoe", "role_name": "read", "permissions": {"pull": true, "triage": false, "push": false, "maintain": false, "admin": false}}]
												"""
								)
						)
		);

		assertThat(only(Drifty.GroupName.COLLABORATORS).collaborators().users())
				.containsOnly(
						Map.entry("alice", "push"),
						Map.entry("zoe", "pull")
				);
	}

	/** The three listings, empty, for a test that is about something else. */
	private static void stubEmptyListings() {
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/branches"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/rulesets"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/pages"))
						.willReturn(aResponse().withStatus(404))
		);
	}

	private static RepositorySummaryResponse summaryWithoutPages()
			throws Exception {
		return MAPPER.readValue("""
				{
					"name": "repo",
					"archived": false,
					"visibility": "public",
					"has_pages": false
				}
				""", RepositorySummaryResponse.class);
	}

	private static void stubRepoDetails(String extraFields) {
		stubRepoDetails(extraFields, false);
	}

	/**
	 * {@code has_pages} is read off this response, not off the account listing,
	 * so a test that expects the Pages read has to say so here.
	 */
	private static void stubRepoDetails(String extraFields, boolean hasPages) {
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo"))
						.willReturn(
								okJson(
										"{" + REPO_DETAILS_FIELDS
												.formatted(hasPages)
												+ extraFields + "}"
								)
						)
		);
	}

	private static void stubSecurityEndpoints() {
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/vulnerability-alerts"))
						.willReturn(aResponse().withStatus(204))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/owner/repo/automated-security-fixes"
						)
				).willReturn(okJson("""
						{"enabled": true}
						"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/immutable-releases"))
						.willReturn(okJson("""
								{"enabled": true, "enforced_by_owner": false}
								"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/owner/repo/private-vulnerability-reporting"
						)
				).willReturn(okJson("""
						{"enabled": true}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/owner/repo/code-scanning/default-setup"
						)
				).willReturn(okJson("""
						{"state": "configured"}
						"""))
		);
	}

	/**
	 * An export carries on past a failed read, and has to note it: without the
	 * list, no workflow it leaves out is known to be gone.
	 */
	@Test
	void anUnreadListOfWorkflowFilesIsNotedByAnExport(WireMockRuntimeInfo wm)
			throws Exception {
		stubRepoDetails("");
		stubFor(
				get(
						urlPathEqualTo("/repos/owner/repo/actions/workflows")
				).willReturn(okJson("""
						{"workflows": [{"id": 3, "state": "disabled_manually",
						  "path": ".github/workflows/main.yaml"}]}
						"""))
		);
		stubFor(GraphQlStub.answering("""
				{"data": {"wf": null},
				 "errors": [{"path": ["wf", "object"], "message": "Forbidden"}]}
				"""));
		var exporting = new RepositoryStateReader(
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				FetchFailures.collecting()
		);

		exporting.fetchState(
				REF,
				summary(false, "public"),
				ManagedGroups.of(
						new Drifty.Managed(
								Drifty.ManageMode.ONLY,
								List.of(Drifty.GroupName.WORKFLOW_STATE)
						)
				)
		);

		assertThat(exporting.fetchFailures()).singleElement()
				.satisfies(failure -> {
					assertThat(failure.group()).isEqualTo("workflow_state");
					assertThat(failure.reason()).contains("Forbidden");
				});
	}

	private static void stubStandardEndpoints() {
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/actions/workflows"))
						.willReturn(okJson("""
								{"workflows": [{"id": 3, "state": "active",
								  "path": ".github/workflows/main.yaml"}]}
								"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/actions/permissions"))
						.willReturn(
								okJson(
										"""
												{"enabled": true, "allowed_actions": "selected", "sha_pinning_required": true}
												"""
								)
						)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/owner/repo/actions/permissions/selected-actions"
						)
				).willReturn(
						okJson(
								"""
										{"github_owned_allowed": true, "verified_allowed": false, "patterns_allowed": ["acme/*"]}
										"""
						)
				)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/owner/repo/actions/permissions/fork-pr-contributor-approval"
						)
				).willReturn(okJson("""
						{"approval_policy": "all_external_contributors"}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/owner/repo/actions/oidc/customization/sub"
						)
				).willReturn(okJson("""
						{"use_default": true, "use_immutable_subject": false}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/owner/repo/actions/cache/retention-limit"
						)
				).willReturn(okJson("{\"max_cache_retention_days\": 7}"))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/owner/repo/actions/cache/storage-limit"
						)
				).willReturn(okJson("{\"max_cache_size_gb\": 10}"))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/owner/repo/interaction-limits/pulls/creation-cap"
						)
				).willReturn(
						okJson(
								"""
										{"enabled": false, "max_open_pull_requests": 1, "include_drafts": false}
										"""
						)
				)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/owner/repo/interaction-limits/pulls/bypass-list"
						)
				).willReturn(okJson("""
						[]
						"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/keys"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/owner/repo/copilot/code-review/settings"
						)
				).willReturn(
						okJson(
								"""
										{"review_effort": {"configured": null, "effective": "balanced"},
										 "available_review_efforts": ["adaptive", "lite", "balanced", "max"],
										 "severity_filter": "no_filter", "custom_instructions_enabled": true,
										 "mcp_enabled": true, "cross_repo_context_enabled": true}
										"""
						)
				)
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/code-quality/setup"))
						.willReturn(
								okJson(
										"""
												{"state": "not-configured", "languages": ["go"],
												 "updated_at": null, "schedule": null, "runner_type": "standard",
												 "runner_label": null, "ai_findings_option": "disabled"}
												"""
								)
						)
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/labels")).willReturn(
						okJson(
								"""
										[{"name": "bug", "color": "D73A4A", "description": null, "archived_at": null}]
										"""
						)
				)
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/actions/policies"))
						.willReturn(
								okJson(
										"""
												{"total_count": 1, "policies": [
												  {"id": 5, "name": "ci", "target": "actions", "source_type": "Repository", "source": "owner/repo", "enforcement": "active"}]}
												"""
								)
						)
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/actions/policies/5"))
						.willReturn(
								okJson(
										"""
												{"id": 5, "name": "ci", "target": "actions", "source_type": "Repository", "source": "owner/repo", "enforcement": "active",
												 "conditions": {"workflow_path": {"include": ["~ALL"], "exclude": []}},
												 "rules": [{"type": "restrict_action_events", "parameters": {"allowed_events": ["push"]}}]}
												"""
								)
						)
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/autolinks")).willReturn(
						okJson(
								"""
										[{"id": 7, "key_prefix": "JIRA-", "url_template": "https://jira.example.com/<num>", "is_alphanumeric": true}]
										"""
						)
				)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/owner/repo/actions/permissions/artifact-and-log-retention"
						)
				).willReturn(okJson("""
						{"days": 30, "maximum_allowed_days": 90}
						"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/actions/secrets"))
						.willReturn(okJson("""
								{"secrets": [{"name": "TOKEN"}]}
								"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/agents/secrets"))
						.willReturn(okJson("""
								{"secrets": []}
								"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/agents/variables"))
						.willReturn(okJson("""
								{"variables": []}
								"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/codespaces/secrets"))
						.willReturn(okJson("""
								{"secrets": [{"name": "DEV_TOKEN"}]}
								"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/dependabot/secrets"))
						.willReturn(okJson("""
								{"secrets": [{"name": "NPM_TOKEN"}]}
								"""))
		);
		stubFor(
				get(
						urlPathEqualTo("/repos/owner/repo/actions/variables")
				).willReturn(okJson("""
						{"variables": [{"name": "REGION", "value": "eu"}]}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/owner/repo/environments/prod/variables"
						)
				).willReturn(okJson("""
						{"variables": [{"name": "TIER", "value": "prod"}]}
						"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/hooks")).willReturn(
						okJson(
								"""
										[
										  {
										    "id": 1,
										    "name": "web",
										    "active": true,
										    "events": ["push"],
										    "config": {"url": "https://example.com/hook", "content_type": "form", "insecure_ssl": "0"},
										    "updated_at": "2024-01-01T00:00:00Z"
										  }
										]
										"""
						)
				)
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/collaborators"))
						.willReturn(
								okJson(
										"""
												[{"login": "alice", "role_name": "write",
												  "permissions": {"pull": true, "triage": true, "push": true, "maintain": false, "admin": false}}]
												"""
								)
						)
		);
		stubFor(
				get(
						urlPathEqualTo("/repos/owner/repo/properties/values")
				).willReturn(okJson("""
						[
						  {"property_name": "tier", "value": "gold"},
						  {"property_name": "tags", "value": ["a", "b"]},
						  {"property_name": "unset", "value": null}
						]
						"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/environments"))
						.willReturn(okJson("""
								{"environments": [{"name": "prod"}]}
								"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/owner/repo/environments/prod/secrets"
						)
				).willReturn(okJson("""
						{"secrets": [{"name": "DEPLOY_KEY"}]}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/owner/repo/actions/permissions/workflow"
						)
				).willReturn(okJson("""
						{
							"default_workflow_permissions": "write",
							"can_approve_pull_request_reviews": true
						}
						"""))
		);
	}

	/** The schema refuses them, so an export must not write them. */
	@Test
	void anExportLeavesOutWhatNoConfigCanDeclare() {
		var link = "https://a.example.com/<num>";
		var jira = new ActualAutolink(1, "JIRA-", link, false);

		assertThat(ActualTypes.undeclarable(List.of(jira))).isNull();
		assertThat(
				ActualTypes.undeclarable(
						List.of(
								jira,
								new ActualAutolink(2, "jira-x", link, true)
						)
				)
		).contains("JIRA-", "jira-x", "overlap");
		assertThat(
				ActualTypes.undeclarable(
						List.of(new ActualAutolink(1, "TICK2", link, true))
				)
		).contains("TICK2", "digit");
	}

}
