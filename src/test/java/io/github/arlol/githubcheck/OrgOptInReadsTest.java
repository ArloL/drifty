package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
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
import org.junit.jupiter.params.provider.ValueSource;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

/** {@link OptInReadsTest} for an organization. */
@ExtendWith(LoopbackWireMock.class)
class OrgOptInReadsTest {

	private static final String POLICY = "/orgs/acme/actions/permissions";
	private static final String CONFIGURATIONS = "/orgs/acme/code-security/configurations";

	@ParameterizedTest
	@MethodSource
	void oneDeclaredFieldIsEnoughToCompareIt(
			String drift,
			UnaryOperator<Drifty.ActionsPermissions> declare,
			WireMockRuntimeInfo wm
	) {
		answers("/orgs/acme", "{\"login\": \"acme\"}");
		answers(POLICY, """
				{"enabled_repositories": "selected",
				 "allowed_actions": "selected",
				 "sha_pinning_required": true}
				""");
		answers(POLICY + "/selected-actions", """
				{"github_owned_allowed": true, "verified_allowed": true,
				 "patterns_allowed": ["octo/*"]}
				""");
		answers(POLICY + "/repositories", """
				{"total_count": 1, "repositories": [
				  {"id": 1, "name": "one", "archived": false}
				]}
				""");

		var entry = new OrganizationChecker(
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				false,
				Map.of(),
				new DriftyState()
		).check(
				"acme",
				organization(declare).withManaged(
						new Drifty.OrgManaged(
								Drifty.ManageMode.ONLY,
								List.of(
										Drifty.OrgGroupName.ORG_ACTIONS_PERMISSIONS
								)
						)
				),
				List.of()
		);

		assertThat(entry.error()).isNull();
		assertThat(entry.diffs())
				.containsExactly("org_actions_permissions." + drift);
	}

	static Stream<Arguments> oneDeclaredFieldIsEnoughToCompareIt() {
		return Stream.of(
				policy(
						"enabled_repositories: want=all got=selected",
						c -> c.withEnabledRepositories(
								Drifty.ActionsEnabledRepositories.ALL
						)
				),
				policy(
						"allowed_actions: want=all got=selected",
						c -> c.withAllowedActions(Drifty.AllowedActions.ALL)
				),
				policy(
						"sha_pinning_required: want=false got=true",
						c -> c.withShaPinningRequired(false)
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
				policy(
						"selected_repositories missing: [two], extra: [one]",
						c -> c.withSelectedRepositories(List.of("two"))
				)
		);
	}

	@ParameterizedTest
	@MethodSource
	void ofGitHubsConfigurationsOnlyWhatIsDeclaredIsReadAndCompared(
			Drifty.GitHubCodeSecurityConfiguration declared,
			List<String> drift,
			List<String> read,
			WireMockRuntimeInfo wm
	) {
		answers("/orgs/acme", "{\"login\": \"acme\"}");
		answers(CONFIGURATIONS, """
				[{"id": 17, "target_type": "global",
				  "name": "GitHub recommended"},
				 {"id": 18, "target_type": "enterprise", "name": "corp"}]
				""");
		answers(CONFIGURATIONS + "/defaults", """
				[{"default_for_new_repos": "public",
				  "configuration": {"id": 17,
				  "target_type": "global", "name": "GitHub recommended"}}]
				""");
		answers(CONFIGURATIONS + "/17/repositories", """
				[{"status": "attached", "repository": {"id": 1, "name": "one"}}]
				""");

		var entry = new OrganizationChecker(
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				false,
				Map.of(),
				new DriftyState()
		).check("acme", github(declared), List.of());

		assertThat(entry.error()).isNull();
		assertThat(entry.diffs()).containsExactlyElementsOf(drift);
		for (String path : List.of("/defaults", "/17/repositories")) {
			verify(
					read.contains(path) ? 1 : 0,
					getRequestedFor(urlPathEqualTo(CONFIGURATIONS + path))
			);
		}
	}

	static Stream<Arguments> ofGitHubsConfigurationsOnlyWhatIsDeclaredIsReadAndCompared() {
		String path = "org_code_security_configurations.github.GitHub recommended.";
		return Stream.of(
				Arguments.of(
						new Drifty.GitHubCodeSecurityConfiguration(null, null),
						List.of(),
						List.of()
				),
				Arguments.of(
						new Drifty.GitHubCodeSecurityConfiguration(
								Drifty.DefaultForNewRepos.ALL,
								null
						),
						List.of(
								path + "default_for_new_repos: want=all got=public"
						),
						List.of("/defaults")
				),
				Arguments.of(
						new Drifty.GitHubCodeSecurityConfiguration(
								null,
								List.of("two")
						),
						List.of(
								path + "repositories missing: [two]",
								path + "repositories.one: extra (should not exist)"
						),
						List.of("/17/repositories")
				)
		);
	}

	@ParameterizedTest
	@MethodSource
	void pushProtectionPatternsAreReadOnlyIfOneIsDeclared(
			Drifty.PushProtectionPatterns declared,
			List<String> drift,
			WireMockRuntimeInfo wm
	) {
		answers("/orgs/acme", "{\"login\": \"acme\"}");
		String path = "/orgs/acme/secret-scanning/pattern-configurations";
		answers(path, """
				{"pattern_config_version": null,
				 "provider_pattern_overrides": [
				   {"token_type": "A", "setting": "not-set"}],
				 "custom_pattern_overrides": [
				   {"token_type": "cp_1", "custom_pattern_version": "1",
				    "setting": "enabled"}]}
				""");

		var entry = new OrganizationChecker(
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				false,
				Map.of(),
				new DriftyState()
		).check("acme", patterns(declared), List.of());

		assertThat(entry.error()).isNull();
		assertThat(entry.diffs()).containsExactlyElementsOf(drift);
		verify(drift.isEmpty() ? 0 : 1, getRequestedFor(urlPathEqualTo(path)));
	}

	/** The rest of the organization is checked and fixed all the same. */
	@ParameterizedTest
	@ValueSource(ints = { 402, 403, 409, 422 })
	void aRefusedReadOfThePushProtectionPatternsIsReportedOnThemAlone(
			int status,
			WireMockRuntimeInfo wm
	) {
		answers("/orgs/acme", "{\"login\": \"acme\"}");
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/acme/secret-scanning/pattern-configurations"
						)
				).willReturn(
						aResponse().withStatus(status)
								.withBody("{\"message\": \"Not for you\"}")
				)
		);
		var declared = patterns(
				new Drifty.PushProtectionPatterns(
						Map.of("A", Drifty.PushProtectionSetting.ENABLED),
						Map.of()
				)
		);
		String reason = "HTTP " + status
				+ " GET /secret-scanning/pattern-configurations on acme: Not for you";

		for (boolean fix : List.of(false, true)) {
			var entry = new OrganizationChecker(
					new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
					fix,
					Map.of(),
					new DriftyState()
			).check("acme", declared, List.of());

			assertThat(entry.error()).isNull();
			if (fix) {
				assertThat(entry.fixReports())
						.extracting(CheckResult.FixReport::message)
						.containsExactly(
								"org_push_protection_patterns.provider.A: UNAVAILABLE ("
										+ reason + ")"
						);
			} else {
				assertThat(entry.diffs()).containsExactly(
						"org_push_protection_patterns.provider.A: want=enabled unavailable: "
								+ reason
				);
			}
		}
	}

	/** Each of the three requests a declared Actions policy may take. */
	@ParameterizedTest
	@ValueSource(strings = { "", "/selected-actions", "/repositories" })
	void aRefusedActionsPolicyIsReportedOnItAlone(
			String path,
			WireMockRuntimeInfo wm
	) {
		answers("/orgs/acme", "{\"login\": \"acme\"}");
		answers(POLICY, """
				{"enabled_repositories": "selected",
				 "allowed_actions": "selected", "sha_pinning_required": false}
				""");
		answers(POLICY + "/selected-actions", """
				{"github_owned_allowed": true, "verified_allowed": true,
				 "patterns_allowed": []}
				""");
		answers(
				POLICY + "/repositories",
				"{\"total_count\": 0, \"repositories\": []}"
		);
		stubFor(
				get(urlPathEqualTo(POLICY + path)).willReturn(
						aResponse().withStatus(403)
								.withBody("{\"message\": \"Not for you\"}")
				)
		);
		stubFor(
				get(urlPathEqualTo("/orgs/acme/actions/variables"))
						.willReturn(okJson("{\"variables\": []}"))
		);
		stubFor(
				post(urlPathEqualTo("/orgs/acme/actions/variables"))
						.willReturn(aResponse().withStatus(201))
		);
		var organization = Desired.organization();
		var declared = organization.withActionsPermissions(
				organization.actionsPermissions
						.withEnabledRepositories(
								Drifty.ActionsEnabledRepositories.SELECTED
						)
						.withAllowedActions(Drifty.AllowedActions.SELECTED)
						.withSelectedActions(
								new Drifty.SelectedActions(false, null, null)
						)
						.withSelectedRepositories(List.of())
		)
				.withActionsVariables(Map.of("A", Desired.orgVariable("b")))
				.withManaged(
						new Drifty.OrgManaged(
								Drifty.ManageMode.ONLY,
								List.of(
										Drifty.OrgGroupName.ORG_ACTIONS_PERMISSIONS,
										Drifty.OrgGroupName.ORG_ACTION_VARIABLES
								)
						)
				);

		for (boolean fix : List.of(false, true)) {
			var entry = new OrganizationChecker(
					new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
					fix,
					Map.of(),
					new DriftyState()
			).check("acme", declared, List.of());

			assertThat(entry.error()).isNull();
			assertThat(entry.status()).isEqualTo(CheckResult.Status.DRIFT);
			assertThat(
					fix ? entry.fixReports()
							.stream()
							.map(CheckResult.FixReport::message)
							.toList() : entry.diffs()
			).hasSize(5)
					.anyMatch(it -> it.startsWith("org_action_variables.A"))
					.filteredOn(it -> it.startsWith("org_actions_permissions."))
					.hasSize(4)
					.allMatch(it -> it.contains("Not for you"))
					.anyMatch(
							it -> it.startsWith(
									"org_actions_permissions.selected_actions.github_owned_allowed: "
							)
					);
		}
		verify(0, putRequestedFor(anyUrl()));
		verify(1, postRequestedFor(anyUrl()));
	}

	static Stream<Arguments> pushProtectionPatternsAreReadOnlyIfOneIsDeclared() {
		return Stream.of(
				Arguments.of(
						new Drifty.PushProtectionPatterns(Map.of(), Map.of()),
						List.of()
				),
				Arguments.of(
						new Drifty.PushProtectionPatterns(
								Map.of(
										"A",
										Drifty.PushProtectionSetting.ENABLED
								),
								Map.of()
						),
						List.of(
								"org_push_protection_patterns.provider.A: want=enabled got=not-set"
						)
				),
				Arguments.of(
						new Drifty.PushProtectionPatterns(
								Map.of(),
								Map.of(
										"cp_1",
										Drifty.CustomPatternPushProtectionSetting.DISABLED
								)
						),
						List.of(
								"org_push_protection_patterns.custom.cp_1: want=disabled got=enabled"
						)
				)
		);
	}

	private static Drifty.Organization patterns(
			Drifty.PushProtectionPatterns declared
	) {
		return Desired.organization()
				.withPushProtectionPatterns(declared)
				.withManaged(
						new Drifty.OrgManaged(
								Drifty.ManageMode.ONLY,
								List.of(
										Drifty.OrgGroupName.ORG_PUSH_PROTECTION_PATTERNS
								)
						)
				);
	}

	private static Drifty.Organization github(
			Drifty.GitHubCodeSecurityConfiguration declared
	) {
		return Desired.organization()
				.withGithubCodeSecurityConfigurations(
						Map.of("GitHub recommended", declared)
				)
				.withManaged(
						new Drifty.OrgManaged(
								Drifty.ManageMode.ONLY,
								List.of(
										Drifty.OrgGroupName.ORG_CODE_SECURITY_CONFIGURATIONS
								)
						)
				);
	}

	/** Nothing compares it then, and a refusal would end the whole check. */
	@Test
	void theAllowListIsNotReadWhileActionsIsOff(WireMockRuntimeInfo wm) {
		answers("/orgs/acme", "{\"login\": \"acme\"}");
		answers(POLICY, """
				{"enabled_repositories": "none",
				 "allowed_actions": "selected"}
				""");

		var entry = new OrganizationChecker(
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				false,
				Map.of(),
				new DriftyState()
		).check(
				"acme",
				organization(
						c -> c.withSelectedActions(
								Desired.selectedActions()
										.withPatternsAllowed(List.of())
						)
				).withManaged(
						new Drifty.OrgManaged(
								Drifty.ManageMode.ONLY,
								List.of(
										Drifty.OrgGroupName.ORG_ACTIONS_PERMISSIONS
								)
						)
				),
				List.of()
		);

		assertThat(entry.error()).isNull();
		verify(
				0,
				getRequestedFor(urlPathEqualTo(POLICY + "/selected-actions"))
		);
	}

	/** What the parameters above leave out would go unnoticed otherwise. */
	@Test
	void everyReadIsDeclaredByACase() {
		var declared = Stream.of(
				oneDeclaredFieldIsEnoughToCompareIt()
						.map(OrgOptInReadsTest::declaredBy),
				Stream.of(
						OrgOptInReads.declaredBy(
								OrgWorkflowRulesTest.all(Desired.organization())
										.withActionsPolicies(Map.of())
										.withOidcCustomProperties(List.of())
										.withPrivateRegistries(Map.of())
										.withBudgets(List.of())
										.withLargerRunners(Map.of())
										.withDependabotRepositoryAccess(
												List.of()
										)
										.withAgentsVariables(Map.of())
										.withAgentsSecrets(Map.of())
										.withCodespacesSecrets(Map.of())
										.withDependabotSecrets(Map.of())
										.withOrganizationRoles(Map.of())
										.withIssueTypes(Map.of())
										.withIssueFields(Map.of())
										.withPullRequestLimit(
												new Drifty.PullRequestCap(
														null,
														null,
														false
												)
										)
										.withActionsCacheLimits(
												new Drifty.ActionsCacheLimits(
														7L,
														10L
												)
										)
										.withOidcSubjectClaim(
												new Drifty.OrgOidcSubjectClaim(
														null,
														false
												)
										)
										.withSelfHostedRunners(
												new Drifty.SelfHostedRunners(
														null,
														List.of()
												)
										)
										.withAiScan(
												new Drifty.AiScan(null, false)
										)
										.withCopilotCloudAgent(
												new Drifty.CopilotCloudAgent(
														null,
														List.of()
												)
										)
										.withCopilotContentExclusion(
												new Drifty.CopilotContentExclusion(
														Map.of(),
														false
												)
										)
										.withCopilotCodeReview(
												new Drifty.OrgCopilotCodeReview(
														false,
														"lite"
												)
										)
										.withImmutableReleases(
												new Drifty.OrgImmutableReleases(
														null,
														List.of()
												)
										)
						)
				),
				ofGitHubsConfigurationsOnlyWhatIsDeclaredIsReadAndCompared()
						.map(
								arguments -> OrgOptInReads.declaredBy(
										github(
												(Drifty.GitHubCodeSecurityConfiguration) arguments
														.get()[0]
										)
								)
						),
				pushProtectionPatternsAreReadOnlyIfOneIsDeclared().map(
						arguments -> OrgOptInReads.declaredBy(
								patterns(
										(Drifty.PushProtectionPatterns) arguments
												.get()[0]
								)
						)
				),
				Stream.of(
						OrgOptInReads.declaredBy(
								Desired.organization()
										.withRepositories(
												List.of(
														Desired.repository(
																"widget"
														)
																.withAiScan(
																		new Drifty.RepositoryAiScan(
																				true,
																				null,
																				null
																		)
																)
												)
										)
						)
				)
		)
				.flatMap(reads -> reads)
				.flatMap(reads -> fields("(\\w+)=true", reads))
				.toList();

		assertThat(fields("(\\w+)=", OrgOptInReads.ALL)).isNotEmpty()
				.isSubsetOf(declared);
	}

	/** By the record's own text, since a native image has no reflection. */
	private static Stream<String> fields(String pattern, OrgOptInReads reads) {
		return Pattern.compile(pattern)
				.matcher(reads.toString())
				.results()
				.map(match -> match.group(1));
	}

	@SuppressWarnings("unchecked")
	private static OrgOptInReads declaredBy(Arguments arguments) {
		return OrgOptInReads.declaredBy(
				organization(
						(UnaryOperator<Drifty.ActionsPermissions>) arguments
								.get()[1]
				)
		);
	}

	private static Drifty.Organization organization(
			UnaryOperator<Drifty.ActionsPermissions> declare
	) {
		return Desired.organization()
				.withActionsPermissions(
						declare.apply(Desired.actionsPermissions())
				);
	}

	private static Arguments policy(
			String drift,
			UnaryOperator<Drifty.ActionsPermissions> declare
	) {
		return Arguments.of(drift, declare);
	}

	private static Arguments allowList(
			String drift,
			UnaryOperator<Drifty.SelectedActions> declare
	) {
		return policy(
				"selected_actions." + drift,
				c -> c.withSelectedActions(
						declare.apply(Desired.selectedActions())
				)
		);
	}

	private static void answers(String path, String body) {
		stubFor(get(urlPathEqualTo(path)).willReturn(okJson(body)));
	}

}
