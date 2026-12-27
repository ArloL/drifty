package io.github.arlol.githubcheck.drift;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.findAll;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.Collectors;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;

import io.github.arlol.githubcheck.CheckResult;
import io.github.arlol.githubcheck.actual.ActualCodeSecurityConfiguration;
import io.github.arlol.githubcheck.actual.ActualGitHubCodeSecurityConfiguration;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

@ExtendWith(LoopbackWireMock.class)
class OrgCodeSecurityConfigurationsDriftGroupTest {

	private static final String BASE = "/orgs/my-org/code-security/configurations";

	private GitHubClient client;

	@BeforeEach
	void setUp(WireMockRuntimeInfo wm) {
		client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
	}

	/**
	 * GitHub's POST defaults, as {@code Desired.codeSecurityConfiguration()}.
	 */
	private static ActualCodeSecurityConfiguration defaults(
			String name,
			String defaultForNewRepos,
			Set<String> repositories
	) {
		var settings = new HashMap<String, String>();
		for (String disabled : List.of(
				"advanced_security",
				"dependency_graph_autosubmit_action",
				"dependabot_alerts",
				"dependabot_security_updates",
				"dependabot_delegated_alert_dismissal",
				"code_scanning_default_setup",
				"secret_scanning",
				"secret_scanning_push_protection",
				"secret_scanning_delegated_bypass",
				"secret_scanning_validity_checks",
				"secret_scanning_non_provider_patterns",
				"secret_scanning_generic_secrets",
				"secret_scanning_generic_secrets_push_protection",
				"private_vulnerability_reporting"
		)) {
			settings.put(disabled, "disabled");
		}
		settings.put("dependency_graph", "enabled");
		settings.put("code_scanning_delegated_alert_dismissal", "disabled");
		settings.put("secret_scanning_delegated_alert_dismissal", "disabled");
		return new ActualCodeSecurityConfiguration(
				7,
				name,
				"",
				settings,
				"enforced",
				false,
				"not_set",
				null,
				null,
				Set.of(),
				defaultForNewRepos,
				repositories
		);
	}

	private OrgCodeSecurityConfigurationsDriftGroup group(
			Map<String, Drifty.CodeSecurityConfiguration> desired,
			List<ActualCodeSecurityConfiguration> actual
	) {
		return group(desired, actual, Map.of(), List.of());
	}

	private OrgCodeSecurityConfigurationsDriftGroup group(
			Map<String, Drifty.CodeSecurityConfiguration> desired,
			List<ActualCodeSecurityConfiguration> actual,
			Map<String, Drifty.GitHubCodeSecurityConfiguration> desiredGithub,
			List<ActualGitHubCodeSecurityConfiguration> actualGithub
	) {
		return new OrgCodeSecurityConfigurationsDriftGroup(
				desired,
				actual,
				desiredGithub,
				actualGithub,
				Map.of("one", 10L, "two", 11L),
				client,
				"my-org"
		);
	}

	private static List<DriftItem> items(DriftGroup<?> group) {
		return group.detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();
	}

	@Test
	void noDrift_whenAConfigurationWithOnlyANameMatchesGitHubsDefaults() {
		var group = group(
				Map.of("baseline", Desired.codeSecurityConfiguration()),
				List.of(defaults("baseline", "none", Set.of()))
		);

		assertThat(items(group)).isEmpty();
		assertThat(group.name()).isEqualTo(
				Drifty.OrgGroupName.ORG_CODE_SECURITY_CONFIGURATIONS
		);
	}

	@Test
	void settingsDefaultsAndRepositoriesAreSeparateFixes() {
		stubFor(patch(urlPathEqualTo(BASE + "/7")).willReturn(okJson()));
		stubFor(put(urlPathEqualTo(BASE + "/7/defaults")).willReturn(okJson()));
		stubFor(
				post(urlPathEqualTo(BASE + "/7/attach"))
						.willReturn(aResponse().withStatus(202))
		);
		var wanted = Desired.codeSecurityConfiguration()
				.withAdvancedSecurity(Drifty.AdvancedSecuritySetting.ENABLED)
				.withSecretScanning(Drifty.SecuritySetting.ENABLED)
				.withEnforcement(Drifty.SecurityEnforcement.UNENFORCED)
				.withDefaultForNewRepos(Drifty.DefaultForNewRepos.ALL)
				.withRepositories(List.of("one", "two"));

		var fixes = group(
				Map.of("baseline", wanted),
				List.of(
						withSetting(
								defaults(
										"baseline",
										"none",
										Set.of("one", "stray")
								),
								"advanced_security",
								"enabled"
						)
				)
		).detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.extracting(DriftItem::path)
				.containsExactlyInAnyOrder(
						"org_code_security_configurations.baseline.secret_scanning",
						"org_code_security_configurations.baseline.enforcement",
						"org_code_security_configurations.baseline.default_for_new_repos",
						"org_code_security_configurations.baseline.repositories",
						"org_code_security_configurations.baseline.repositories.stray"
				);
		var unfixed = fixes.stream()
				.filter(f -> !f.items().isEmpty())
				.flatMap(f -> f.fix().execute().unfixedItems().stream())
				.toList();
		assertThat(unfixed).singleElement()
				.extracting(u -> u.item().path())
				.isEqualTo(
						"org_code_security_configurations.baseline.repositories.stray"
				);
		verify(
				patchRequestedFor(urlPathEqualTo(BASE + "/7")).withRequestBody(
						equalToJson(
								"""
										{"name": "baseline", "secret_scanning": "enabled", "enforcement": "unenforced"}
										""",
								true,
								true
						)
				)
		);
		verify(
				putRequestedFor(urlPathEqualTo(BASE + "/7/defaults"))
						.withRequestBody(
								equalToJson(
										"{\"default_for_new_repos\": \"all\"}"
								)
						)
		);
		verify(
				postRequestedFor(
						urlPathEqualTo(BASE + "/7/attach")
				).withRequestBody(equalToJson("""
						{"scope": "selected", "selected_repository_ids": [11]}
						"""))
		);
	}

	@Test
	void missingConfiguration_isCreatedThenDefaultedAndAttached() {
		stubFor(
				post(urlPathEqualTo(BASE)).willReturn(
						aResponse().withStatus(201)
								.withBody("{\"id\": 9, \"name\": \"new\"}")
				)
		);
		stubFor(put(urlPathEqualTo(BASE + "/9/defaults")).willReturn(okJson()));
		stubFor(
				post(urlPathEqualTo(BASE + "/9/attach"))
						.willReturn(aResponse().withStatus(202))
		);
		var wanted = Desired.codeSecurityConfiguration()
				.withDescription("baseline")
				.withAdvancedSecurity(Drifty.AdvancedSecuritySetting.ENABLED)
				.withDefaultForNewRepos(Drifty.DefaultForNewRepos.PUBLIC)
				.withRepositories(List.of("one"));

		var fixes = group(Map.of("new", wanted), List.of()).detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.singleElement()
				.extracting(DriftItem::message)
				.asString()
				.startsWith("org_code_security_configurations.new: missing");
		assertThat(fixes.getFirst().fix().execute().unfixedItems()).isEmpty();
		verify(
				postRequestedFor(urlPathEqualTo(BASE)).withRequestBody(
						equalToJson(
								"""
										{"name": "new", "description": "baseline",
										 "advanced_security": "enabled", "dependency_graph": "enabled",
										 "dependency_graph_autosubmit_action": "disabled",
										 "dependency_graph_autosubmit_action_options": {"labeled_runners": false},
										 "dependabot_alerts": "disabled", "dependabot_security_updates": "disabled",
										 "dependabot_delegated_alert_dismissal": "disabled",
										 "code_scanning_default_setup": "disabled",
										 "secret_scanning": "not_set", "secret_scanning_push_protection": "not_set",
										 "secret_scanning_delegated_bypass": "disabled",
										 "secret_scanning_validity_checks": "disabled",
										 "secret_scanning_non_provider_patterns": "disabled",
										 "secret_scanning_generic_secrets": "disabled",
										 "secret_scanning_generic_secrets_push_protection": "disabled",
										 "private_vulnerability_reporting": "disabled",
										 "enforcement": "enforced"}
										"""
						)
				)
		);
		verify(putRequestedFor(urlPathEqualTo(BASE + "/9/defaults")));
		verify(
				postRequestedFor(
						urlPathEqualTo(BASE + "/9/attach")
				).withRequestBody(equalToJson("""
						{"scope": "selected", "selected_repository_ids": [10]}
						"""))
		);
	}

	/** One line, however many repositories there are. */
	@Test
	void manyRepositoriesThatLoseTheSameAreCounted() {
		var names = IntStream.range(0, 200).mapToObj(it -> "r" + it).toList();

		assertThat(
				items(
						group(
								Map.of(
										"new",
										Desired.codeSecurityConfiguration()
												.withAdvancedSecurity(
														Drifty.AdvancedSecuritySetting.ENABLED
												)
												.withRepositories(names)
								),
								List.of()
						)
				)
		).singleElement()
				.extracting(DriftItem::message)
				.asString()
				.contains("in all 200 repositories attached by this: ")
				.hasSizeLessThan(500);
	}

	@Test
	void unknownRepository_isReportedUnfixed() {
		var wanted = Desired.codeSecurityConfiguration()
				.withRepositories(List.of("nope"));

		var fixes = group(
				Map.of("baseline", wanted),
				List.of(defaults("baseline", "none", Set.of()))
		).detect();

		var attach = fixes.stream()
				.filter(f -> !f.items().isEmpty())
				.findFirst()
				.orElseThrow();
		assertThat(attach.fix().execute().unfixedItems()).singleElement()
				.extracting(FixResult.Unfixed::reason)
				.asString()
				.contains("no repository nope");
	}

	@Test
	void extraConfiguration_isReportedAndNeverDeleted() {
		var fixes = group(
				Map.of(),
				List.of(defaults("stray", "none", Set.of()))
		).detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.singleElement()
				.isInstanceOf(DriftItem.SectionExtra.class);
		assertThat(fixes.getFirst().fix().execute().unfixedItems())
				.singleElement()
				.extracting(FixResult.Unfixed::reason)
				.asString()
				.contains("does not delete code security configurations");
	}

	/**
	 * The option sub-objects are compared and sent only when the config sets
	 * them: a labeled runner and a reviewer list here, against a configuration
	 * GitHub answers with no runner and a stray reviewer.
	 */
	@Test
	void options_areComparedAndSentWhenTheConfigSetsThem() {
		stubFor(patch(urlPathEqualTo(BASE + "/7")).willReturn(okJson()));
		var wanted = Desired.codeSecurityConfiguration()
				.withAdvancedSecurity(Drifty.AdvancedSecuritySetting.ENABLED)
				.withCodeScanningDefaultSetup(Drifty.SecuritySetting.ENABLED)
				.withCodeScanningDefaultSetupOptions(
						new Drifty.CodeScanningDefaultSetupOptions(
								Drifty.CodeScanningRunnerType.LABELED,
								"gpu"
						)
				)
				.withSecretScanningDelegatedBypass(
						Drifty.SecuritySetting.ENABLED
				)
				.withSecretScanningDelegatedBypassOptions(
						new Drifty.SecretScanningDelegatedBypassOptions(
								List.of(
										new Drifty.CodeSecurityBypassReviewer(
												5L,
												Drifty.SecretScanningBypassReviewerType.TEAM,
												Drifty.SecretScanningBypassReviewerMode.ALWAYS
										)
								)
						)
				);
		var current = withSetting(
				defaults("baseline", "none", Set.of()),
				"advanced_security",
				"enabled"
		);
		current = new ActualCodeSecurityConfiguration(
				current.id(),
				current.name(),
				current.description(),
				current.settings(),
				current.enforcement(),
				current.dependencyGraphAutosubmitLabeledRunners(),
				"not_set",
				null,
				null,
				Set.of(
						new ActualCodeSecurityConfiguration.BypassReviewer(
								"ROLE",
								9L,
								"EXEMPT"
						)
				),
				current.defaultForNewRepos(),
				current.repositories()
		);

		var fixes = group(Map.of("baseline", wanted), List.of(current))
				.detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.extracting(DriftItem::path)
				.containsExactlyInAnyOrder(
						"org_code_security_configurations.baseline.code_scanning_default_setup",
						"org_code_security_configurations.baseline.code_scanning_default_setup_options.runner_type",
						"org_code_security_configurations.baseline.code_scanning_default_setup_options.runner_label",
						"org_code_security_configurations.baseline.secret_scanning_delegated_bypass",
						"org_code_security_configurations.baseline.secret_scanning_delegated_bypass_options.reviewers"
				);
		var settings = fixes.stream()
				.filter(f -> !f.items().isEmpty())
				.findFirst()
				.orElseThrow();
		assertThat(settings.fix().execute().unfixedItems()).isEmpty();
		verify(
				patchRequestedFor(urlPathEqualTo(BASE + "/7")).withRequestBody(
						equalToJson(
								"""
										{"name": "baseline",
										 "code_scanning_default_setup": "enabled",
										 "code_scanning_default_setup_options": {"runner_type": "labeled", "runner_label": "gpu"},
										 "secret_scanning_delegated_bypass": "enabled",
										 "secret_scanning_delegated_bypass_options": {"reviewers": [
										   {"reviewer_id": 5, "reviewer_type": "TEAM", "mode": "ALWAYS"}]}}
										""",
								true,
								true
						)
				)
		);
	}

	/**
	 * A config that leaves the options out says nothing about them: whatever
	 * runner and reviewers GitHub has are no drift, and the PATCH omits both
	 * objects so GitHub keeps them.
	 */
	@Test
	void options_areNeitherComparedNorSentWhenTheConfigLeavesThemOut() {
		stubFor(patch(urlPathEqualTo(BASE + "/7")).willReturn(okJson()));
		var wanted = Desired.codeSecurityConfiguration()
				.withDescription("changed");
		var current = defaults("baseline", "none", Set.of());
		current = new ActualCodeSecurityConfiguration(
				current.id(),
				current.name(),
				current.description(),
				current.settings(),
				current.enforcement(),
				current.dependencyGraphAutosubmitLabeledRunners(),
				"labeled",
				"gpu",
				true,
				Set.of(
						new ActualCodeSecurityConfiguration.BypassReviewer(
								"TEAM",
								5L,
								"ALWAYS"
						)
				),
				current.defaultForNewRepos(),
				current.repositories()
		);

		var fixes = group(Map.of("baseline", wanted), List.of(current))
				.detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.extracting(DriftItem::path)
				.containsExactly(
						"org_code_security_configurations.baseline.description"
				);
		fixes.getFirst().fix().execute();
		verify(
				patchRequestedFor(urlPathEqualTo(BASE + "/7")).withRequestBody(
						equalToJson(
								"""
										{"name": "baseline", "description": "changed",
										 "advanced_security": "disabled", "dependency_graph": "enabled",
										 "dependency_graph_autosubmit_action": "disabled",
										 "dependency_graph_autosubmit_action_options": {"labeled_runners": false},
										 "dependabot_alerts": "disabled", "dependabot_security_updates": "disabled",
										 "dependabot_delegated_alert_dismissal": "disabled",
										 "code_scanning_default_setup": "disabled",
										 "code_scanning_delegated_alert_dismissal": "disabled",
										 "secret_scanning": "disabled", "secret_scanning_push_protection": "disabled",
										 "secret_scanning_delegated_bypass": "disabled",
										 "secret_scanning_validity_checks": "disabled",
										 "secret_scanning_non_provider_patterns": "disabled",
										 "secret_scanning_generic_secrets": "disabled",
										 "secret_scanning_generic_secrets_push_protection": "disabled",
										 "secret_scanning_delegated_alert_dismissal": "disabled",
										 "private_vulnerability_reporting": "disabled",
										 "enforcement": "enforced"}
										"""
						)
				)
		);
	}

	/**
	 * The PATCH's default is "disabled", so leaving the two out could lift what
	 * somebody has switched on.
	 */
	@Test
	void undeclaredAlertDismissal_isNotComparedAndSentBackAsGitHubHasIt() {
		stubFor(patch(urlPathEqualTo(BASE + "/7")).willReturn(okJson()));
		var current = defaults("baseline", "none", Set.of());
		var settings = new HashMap<>(current.settings());
		settings.put("code_scanning_delegated_alert_dismissal", "enabled");
		settings.put("secret_scanning_delegated_alert_dismissal", "not_set");
		current = new ActualCodeSecurityConfiguration(
				current.id(),
				current.name(),
				current.description(),
				settings,
				current.enforcement(),
				current.dependencyGraphAutosubmitLabeledRunners(),
				current.codeScanningRunnerType(),
				current.codeScanningRunnerLabel(),
				current.codeScanningAllowAdvanced(),
				current.secretScanningDelegatedBypassReviewers(),
				current.defaultForNewRepos(),
				current.repositories()
		);

		var fixes = group(
				Map.of(
						"baseline",
						Desired.codeSecurityConfiguration()
								.withDescription("changed")
				),
				List.of(current)
		).detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.extracting(DriftItem::path)
				.containsExactly(
						"org_code_security_configurations.baseline.description"
				);
		assertThat(fixes.getFirst().fix().execute().unfixedItems()).isEmpty();
		verify(
				patchRequestedFor(
						urlPathEqualTo(BASE + "/7")
				).withRequestBody(equalToJson("""
						{"code_scanning_delegated_alert_dismissal": "enabled",
						 "secret_scanning_delegated_alert_dismissal": "not_set"}
						""", true, true))
		);
	}

	/**
	 * GitHub answers reachability only for an organization with the feature, so
	 * it is compared and sent only when the config sets it. Leaving it out is
	 * covered by the strict body above.
	 */
	@Test
	void dependabotReachability_isComparedAndSentWhenTheConfigSetsIt() {
		stubFor(patch(urlPathEqualTo(BASE + "/7")).willReturn(okJson()));
		var wanted = Desired.codeSecurityConfiguration()
				.withDependabotReachability(Drifty.SecuritySetting.ENABLED);
		var current = defaults("baseline", "none", Set.of());
		var settings = new HashMap<>(current.settings());
		settings.put("dependabot_reachability", "not_set");
		current = new ActualCodeSecurityConfiguration(
				current.id(),
				current.name(),
				current.description(),
				settings,
				current.enforcement(),
				current.dependencyGraphAutosubmitLabeledRunners(),
				current.codeScanningRunnerType(),
				current.codeScanningRunnerLabel(),
				current.codeScanningAllowAdvanced(),
				current.secretScanningDelegatedBypassReviewers(),
				current.defaultForNewRepos(),
				current.repositories()
		);

		var fixes = group(Map.of("baseline", wanted), List.of(current))
				.detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.extracting(DriftItem::path)
				.containsExactly(
						"org_code_security_configurations.baseline.dependabot_reachability"
				);
		assertThat(
				group(
						Map.of("baseline", Desired.codeSecurityConfiguration()),
						List.of(current)
				).detect()
		).flatExtracting(DriftFix::items).isEmpty();
		assertThat(fixes.getFirst().fix().execute().unfixedItems()).isEmpty();
		verify(
				patchRequestedFor(urlPathEqualTo(BASE + "/7"))
						.withRequestBody(equalToJson("""
								{"dependabot_reachability": "enabled"}
								""", true, true))
		);
	}

	/**
	 * The labeled dependency-submission runner is not one of the nullable
	 * option objects: GitHub returns it on every configuration, so it is always
	 * compared and always sent.
	 */
	@Test
	void labeledRunners_areComparedAndSentWithoutAnOptionsObject() {
		stubFor(patch(urlPathEqualTo(BASE + "/7")).willReturn(okJson()));
		var wanted = Desired.codeSecurityConfiguration()
				.withDependencyGraphAutosubmitAction(
						Drifty.SecuritySetting.ENABLED
				)
				.withDependencyGraphAutosubmitLabeledRunners(true);

		var fixes = group(
				Map.of("baseline", wanted),
				List.of(defaults("baseline", "none", Set.of()))
		).detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.extracting(DriftItem::path)
				.containsExactlyInAnyOrder(
						"org_code_security_configurations.baseline.dependency_graph_autosubmit_action",
						"org_code_security_configurations.baseline.dependency_graph_autosubmit_action_options.labeled_runners"
				);
		assertThat(fixes.getFirst().fix().execute().unfixedItems()).isEmpty();
		verify(
				patchRequestedFor(urlPathEqualTo(BASE + "/7")).withRequestBody(
						equalToJson(
								"""
										{"dependency_graph_autosubmit_action": "enabled",
										 "dependency_graph_autosubmit_action_options": {"labeled_runners": true}}
										""",
								true,
								true
						)
				)
		);
	}

	/**
	 * {@code code_scanning_options} is one of the nullable objects: set here
	 * against a configuration GitHub answers without one.
	 */
	@Test
	void allowAdvanced_isComparedAndSentWhenTheConfigSetsIt() {
		stubFor(patch(urlPathEqualTo(BASE + "/7")).willReturn(okJson()));
		var wanted = Desired.codeSecurityConfiguration()
				.withCodeScanningOptions(new Drifty.CodeScanningOptions(true));

		var fixes = group(
				Map.of("baseline", wanted),
				List.of(defaults("baseline", "none", Set.of()))
		).detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.extracting(DriftItem::path)
				.containsExactly(
						"org_code_security_configurations.baseline.code_scanning_options.allow_advanced"
				);
		assertThat(fixes.getFirst().fix().execute().unfixedItems()).isEmpty();
		verify(
				patchRequestedFor(
						urlPathEqualTo(BASE + "/7")
				).withRequestBody(equalToJson("""
						{"code_scanning_options": {"allow_advanced": true}}
						""", true, true))
		);
	}

	@ParameterizedTest
	@CsvSource({ "disabled, disabled", "enabled, enabled", "not_set, " })
	void undeclaredExtendedMetadata_isNotComparedAndSentOnlyAsGitHubStatesIt(
			String got,
			@Nullable String sent
	) {
		stubFor(patch(urlPathEqualTo(BASE + "/7")).willReturn(okJson()));
		var fixes = group(
				Map.of(
						"baseline",
						Desired.codeSecurityConfiguration()
								.withAdvancedSecurity(
										Drifty.AdvancedSecuritySetting.ENABLED
								)
								.withDescription("x")
				),
				List.of(
						withSetting(
								withExtendedMetadata(got),
								"advanced_security",
								"enabled"
						)
				)
		).detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.extracting(DriftItem::path)
				.containsExactly(
						"org_code_security_configurations.baseline.description"
				);
		assertThat(fixes.getFirst().fix().execute().unfixedItems()).isEmpty();
		String field = "\"secret_scanning_extended_metadata\"";
		assertThat(findAll(patchRequestedFor(urlPathEqualTo(BASE + "/7"))))
				.singleElement()
				.extracting(LoggedRequest::getBodyAsString)
				.asString()
				.satisfies(body -> {
					if (sent == null) {
						assertThat(body).doesNotContain(field);
					} else {
						assertThat(body).contains(field + ":\"" + sent + "\"");
					}
				});
	}

	@Test
	void declaredExtendedMetadata_isComparedAndSent() {
		stubFor(patch(urlPathEqualTo(BASE + "/7")).willReturn(okJson()));
		var fixes = group(
				Map.of(
						"baseline",
						Desired.codeSecurityConfiguration()
								.withSecretScanningExtendedMetadata(
										Drifty.SecuritySetting.DISABLED
								)
				),
				List.of(withExtendedMetadata("enabled"))
		).detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.extracting(DriftItem::message)
				.containsExactly(
						"org_code_security_configurations.baseline.secret_scanning_extended_metadata: want=disabled got=enabled"
				);
		assertThat(fixes.getFirst().fix().execute().unfixedItems()).isEmpty();
		verify(
				patchRequestedFor(urlPathEqualTo(BASE + "/7")).withRequestBody(
						matchingJsonPath(
								"$.secret_scanning_extended_metadata",
								equalTo("disabled")
						)
				)
		);
	}

	private static ActualCodeSecurityConfiguration withSetting(
			ActualCodeSecurityConfiguration it,
			String wire,
			String value
	) {
		var settings = new HashMap<>(it.settings());
		settings.put(wire, value);
		return new ActualCodeSecurityConfiguration(
				it.id(),
				it.name(),
				it.description(),
				settings,
				it.enforcement(),
				it.dependencyGraphAutosubmitLabeledRunners(),
				it.codeScanningRunnerType(),
				it.codeScanningRunnerLabel(),
				it.codeScanningAllowAdvanced(),
				it.secretScanningDelegatedBypassReviewers(),
				it.defaultForNewRepos(),
				it.repositories()
		);
	}

	private static ActualGitHubCodeSecurityConfiguration recommended() {
		return new ActualGitHubCodeSecurityConfiguration(
				17,
				"GitHub recommended",
				"none",
				Set.of("one")
		);
	}

	private static Map<String, Drifty.GitHubCodeSecurityConfiguration> wantRecommended(
			Drifty.@Nullable DefaultForNewRepos defaultForNewRepos,
			@Nullable List<String> repositories
	) {
		return Map.of(
				"GitHub recommended",
				new Drifty.GitHubCodeSecurityConfiguration(
						defaultForNewRepos,
						repositories
				)
		);
	}

	private static Map<String, String> reasons(DriftGroup<?> group) {
		return applyAll(group).stream()
				.collect(
						Collectors.toMap(
								it -> it.item()
										.path()
										.replace(
												"org_code_security_configurations.",
												""
										)
										.replace(".default_for_new_repos", ""),
								it -> String.valueOf(it.reason())
						)
				);
	}

	private static List<FixResult.Unfixed> applyAll(DriftGroup<?> group) {
		return DriftFixer.applyFixes(Map.of(group, group.detect())).unfixed();
	}

	@Test
	void gitHubsConfigurationIsMadeTheDefaultAndAttachedButNeverChanged() {
		stubFor(
				put(urlPathEqualTo(BASE + "/17/defaults")).willReturn(okJson())
		);
		stubFor(
				post(urlPathEqualTo(BASE + "/17/attach"))
						.willReturn(aResponse().withStatus(202))
		);

		var unfixed = applyAll(
				group(
						Map.of(),
						List.of(),
						wantRecommended(
								Drifty.DefaultForNewRepos.PUBLIC,
								List.of("two")
						),
						List.of(recommended())
				)
		);

		assertThat(unfixed).singleElement().satisfies(it -> {
			assertThat(it.item().path()).isEqualTo(
					"org_code_security_configurations.github.GitHub recommended.repositories.one"
			);
			assertThat(it.reason()).contains("does not detach");
		});
		verify(
				putRequestedFor(
						urlPathEqualTo(BASE + "/17/defaults")
				).withRequestBody(
						equalToJson("{\"default_for_new_repos\": \"public\"}")
				)
		);
		verify(
				postRequestedFor(
						urlPathEqualTo(BASE + "/17/attach")
				).withRequestBody(equalToJson("""
						{"scope": "selected", "selected_repository_ids": [11]}
						"""))
		);
		verify(0, patchRequestedFor(urlPathMatching(".*")));
	}

	@Test
	void anUndeclaredConfigurationOfGitHubsIsNotReported() {
		assertThat(
				items(
						group(
								Map.of(),
								List.of(),
								Map.of(),
								List.of(recommended())
						)
				)
		).isEmpty();
	}

	@Test
	void aConfigurationGitHubNoLongerProvidesIsReportedAndNotCreated() {
		var fixes = group(
				Map.of(),
				List.of(),
				Map.of(
						"GitHub old",
						new Drifty.GitHubCodeSecurityConfiguration(
								Drifty.DefaultForNewRepos.ALL,
								null
						)
				),
				List.of(recommended())
		).detect();

		assertThat(fixes).filteredOn(fix -> !fix.items().isEmpty())
				.singleElement()
				.satisfies(fix -> {
					assertThat(fix.actionable()).isFalse();
					assertThat(fix.fix().execute().unfixedItems())
							.singleElement()
							.extracting(FixResult.Unfixed::outcome)
							.isEqualTo(CheckResult.Outcome.FAILED);
					assertThat(fix.items().getFirst().message()).isEqualTo(
							"org_code_security_configurations.github.GitHub old: GitHub provides no such configuration (any more), only [\"GitHub recommended\"]"
					);
				});
	}

	/** New repositories would start without any configuration. */
	@Test
	void aDefaultIsKeptWhileItsReplacementIsRefused() {
		stubFor(
				put(urlPathEqualTo(BASE + "/17/defaults"))
						.willReturn(aResponse().withStatus(422).withBody("no"))
		);
		stubFor(put(urlPathEqualTo(BASE + "/7/defaults")).willReturn(okJson()));

		var reasons = reasons(
				group(
						Map.of("baseline", Desired.codeSecurityConfiguration()),
						List.of(defaults("baseline", "all", Set.of())),
						wantRecommended(Drifty.DefaultForNewRepos.ALL, null),
						List.of(recommended())
				)
		);

		assertThat(reasons)
				.containsOnlyKeys("github.GitHub recommended", "baseline");
		assertThat(reasons.get("github.GitHub recommended")).contains("422");
		assertThat(reasons.get("baseline"))
				.contains("left as it is", "[github.GitHub recommended]");
		verify(0, putRequestedFor(urlPathEqualTo(BASE + "/7/defaults")));
	}

	@Test
	void aDefaultIsKeptWhileItsReplacementIsMissing() {
		var unfixed = applyAll(
				group(
						Map.of("baseline", Desired.codeSecurityConfiguration()),
						List.of(defaults("baseline", "all", Set.of())),
						wantRecommended(Drifty.DefaultForNewRepos.ALL, null),
						List.of()
				)
		);

		assertThat(unfixed.getLast().reason()).contains("left as it is");
	}

	@Test
	void aDefaultIsKeptWhileItsReplacementCannotBeCreated() {
		stubFor(
				post(urlPathEqualTo(BASE))
						.willReturn(aResponse().withStatus(422).withBody("no"))
		);

		var unfixed = applyAll(
				group(
						Map.of(
								"new",
								Desired.codeSecurityConfiguration()
										.withDefaultForNewRepos(
												Drifty.DefaultForNewRepos.ALL
										)
						),
						List.of(),
						wantRecommended(Drifty.DefaultForNewRepos.NONE, null),
						List.of(
								new ActualGitHubCodeSecurityConfiguration(
										17,
										"GitHub recommended",
										"all",
										null
								)
						)
				)
		);

		assertThat(unfixed.getLast().reason()).contains("left as it is");
	}

	@Test
	void aDefaultIsTakenAwayAfterItsReplacementIsSet() {
		stubFor(put(urlPathMatching(BASE + "/.*")).willReturn(okJson()));

		assertThat(
				applyAll(
						group(
								Map.of(
										"baseline",
										Desired.codeSecurityConfiguration()
								),
								List.of(defaults("baseline", "all", Set.of())),
								wantRecommended(
										Drifty.DefaultForNewRepos.ALL,
										null
								),
								List.of(recommended())
						)
				)
		).isEmpty();
		assertThat(
				WireMock.getAllServeEvents()
						.reversed()
						.stream()
						.map(event -> event.getRequest().getUrl())
		).containsExactly(BASE + "/17/defaults");
	}

	private static ActualCodeSecurityConfiguration configuration(
			long id,
			String name,
			String defaultForNewRepos
	) {
		var base = defaults(name, defaultForNewRepos, Set.of());
		return new ActualCodeSecurityConfiguration(
				id,
				name,
				base.description(),
				base.settings(),
				base.enforcement(),
				base.dependencyGraphAutosubmitLabeledRunners(),
				base.codeScanningRunnerType(),
				base.codeScanningRunnerLabel(),
				base.codeScanningAllowAdvanced(),
				base.secretScanningDelegatedBypassReviewers(),
				base.defaultForNewRepos(),
				base.repositories()
		);
	}

	private static Drifty.CodeSecurityConfiguration wantDefault(
			Drifty.DefaultForNewRepos defaultForNewRepos
	) {
		return Desired.codeSecurityConfiguration()
				.withDefaultForNewRepos(defaultForNewRepos);
	}

	/** The two configurations in this order, 7 and 8. */
	private OrgCodeSecurityConfigurationsDriftGroup two(
			Drifty.CodeSecurityConfiguration wantedA,
			String actualA,
			Drifty.CodeSecurityConfiguration wantedB,
			String actualB
	) {
		var desired = new LinkedHashMap<String, Drifty.CodeSecurityConfiguration>();
		desired.put("a", wantedA);
		desired.put("b", wantedB);
		return group(
				desired,
				List.of(
						configuration(7, "a", actualA),
						configuration(8, "b", actualB)
				)
		);
	}

	private static List<String> defaultsSent() {
		return WireMock.getAllServeEvents()
				.reversed()
				.stream()
				.map(ServeEvent::getRequest)
				.filter(it -> it.getUrl().endsWith("/defaults"))
				.map(
						it -> it.getUrl().split("/")[5] + " "
								+ it.getBodyAsString().split("\"")[3]
				)
				.toList();
	}

	@Test
	void aDefaultIsNarrowedAfterItsReplacementIsSet() {
		stubFor(put(urlPathMatching(BASE + "/.*")).willReturn(okJson()));

		assertThat(
				applyAll(
						two(
								wantDefault(
										Drifty.DefaultForNewRepos.PRIVATE_AND_INTERNAL
								),
								"all",
								wantDefault(Drifty.DefaultForNewRepos.PUBLIC),
								"none"
						)
				)
		).isEmpty();
		assertThat(defaultsSent()).containsExactly("8 public");
	}

	@Test
	void aDefaultNobodyTakesOverIsNarrowed() {
		stubFor(put(urlPathMatching(BASE + "/.*")).willReturn(okJson()));

		assertThat(
				applyAll(
						two(
								wantDefault(
										Drifty.DefaultForNewRepos.PRIVATE_AND_INTERNAL
								),
								"all",
								Desired.codeSecurityConfiguration(),
								"none"
						)
				)
		).isEmpty();
		assertThat(defaultsSent()).containsExactly("7 private_and_internal");
	}

	/** The first one covers both kinds until the second has its own. */
	@Test
	void swappedDefaultsLeaveNoKindWithoutOne() {
		stubFor(put(urlPathMatching(BASE + "/.*")).willReturn(okJson()));

		assertThat(applyAll(swapped())).isEmpty();
		assertThat(defaultsSent()).containsExactly("7 all", "8 public");
	}

	@Test
	void aSwapThatIsRefusedHalfwayLeavesNoKindWithoutADefault() {
		stubFor(put(urlPathEqualTo(BASE + "/7/defaults")).willReturn(okJson()));
		stubFor(
				put(urlPathEqualTo(BASE + "/8/defaults"))
						.willReturn(aResponse().withStatus(422).withBody("no"))
		);

		var reasons = reasons(swapped());

		assertThat(reasons).containsOnlyKeys("a", "b");
		assertThat(reasons.get("a"))
				.contains("left as it is for new public repositories", "[b]");
		assertThat(reasons.get("b")).contains("422");
		assertThat(defaultsSent()).containsExactly("7 all", "8 public");
	}

	@Test
	void aSwapThatIsRefusedAtOnceLeavesNoKindWithoutADefault() {
		stubFor(
				put(urlPathEqualTo(BASE + "/7/defaults"))
						.willReturn(aResponse().withStatus(422).withBody("no"))
		);
		stubFor(put(urlPathEqualTo(BASE + "/8/defaults")).willReturn(okJson()));

		var reasons = reasons(swapped());

		assertThat(reasons).containsOnlyKeys("a", "b");
		assertThat(reasons.get("a")).contains("422");
		assertThat(reasons.get("b")).contains(
				"left as it is for new private_and_internal repositories"
		);
		assertThat(defaultsSent()).containsExactly("7 all", "8 all");
	}

	private OrgCodeSecurityConfigurationsDriftGroup swapped() {
		return two(
				wantDefault(Drifty.DefaultForNewRepos.PRIVATE_AND_INTERNAL),
				"public",
				wantDefault(Drifty.DefaultForNewRepos.PUBLIC),
				"private_and_internal"
		);
	}

	@Test
	void aNarrowedDefaultIsKeptWhileItsReplacementIsRefused() {
		stubFor(
				put(urlPathEqualTo(BASE + "/8/defaults"))
						.willReturn(aResponse().withStatus(422).withBody("no"))
		);

		var unfixed = applyAll(
				two(
						wantDefault(
								Drifty.DefaultForNewRepos.PRIVATE_AND_INTERNAL
						),
						"all",
						wantDefault(Drifty.DefaultForNewRepos.PUBLIC),
						"none"
				)
		);

		assertThat(unfixed).hasSize(2);
		assertThat(defaultsSent()).containsExactly("8 public");
	}

	/** New repositories would get the old settings, perhaps weaker ones. */
	@Test
	void aConfigurationWhoseSettingsAreRefusedDoesNotBecomeTheDefault() {
		stubFor(
				patch(urlPathEqualTo(BASE + "/7"))
						.willReturn(aResponse().withStatus(422).withBody("no"))
		);
		stubFor(put(urlPathMatching(BASE + "/.*")).willReturn(okJson()));

		var reasons = reasons(
				two(
						wantDefault(Drifty.DefaultForNewRepos.ALL)
								.withDependabotAlerts(
										Drifty.SecuritySetting.ENABLED
								),
						"none",
						Desired.codeSecurityConfiguration(),
						"all"
				)
		);

		assertThat(reasons).containsOnlyKeys("a.dependabot_alerts", "a", "b");
		assertThat(reasons.get("a")).contains("its settings were refused");
		assertThat(reasons.get("b")).contains("left as it is", "[a]");
		verify(0, putRequestedFor(urlPathMatching(BASE + "/.*")));
	}

	/** A repository could leave a stricter configuration for old settings. */
	@Test
	void nothingIsAttachedToAConfigurationWhoseSettingsAreRefused() {
		stubFor(
				patch(urlPathEqualTo(BASE + "/7"))
						.willReturn(aResponse().withStatus(422).withBody("no"))
		);
		stubFor(
				post(urlPathMatching(BASE + "/.*/attach"))
						.willReturn(aResponse().withStatus(202))
		);

		var reasons = reasons(
				two(
						Desired.codeSecurityConfiguration()
								.withDependabotAlerts(
										Drifty.SecuritySetting.ENABLED
								)
								.withRepositories(List.of("one")),
						"none",
						Desired.codeSecurityConfiguration()
								.withRepositories(List.of("two")),
						"none"
				)
		);

		assertThat(reasons)
				.containsOnlyKeys("a.dependabot_alerts", "a.repositories");
		assertThat(reasons.get("a.repositories"))
				.isEqualTo("not attached, since its settings were refused");
		verify(0, postRequestedFor(urlPathEqualTo(BASE + "/7/attach")));
		verify(1, postRequestedFor(urlPathEqualTo(BASE + "/8/attach")));
	}

	private static ActualCodeSecurityConfiguration withExtendedMetadata(
			String value
	) {
		var base = defaults("baseline", "none", Set.of());
		var settings = new HashMap<>(base.settings());
		settings.put("secret_scanning_extended_metadata", value);
		return new ActualCodeSecurityConfiguration(
				base.id(),
				base.name(),
				base.description(),
				settings,
				base.enforcement(),
				base.dependencyGraphAutosubmitLabeledRunners(),
				base.codeScanningRunnerType(),
				base.codeScanningRunnerLabel(),
				base.codeScanningAllowAdvanced(),
				base.secretScanningDelegatedBypassReviewers(),
				base.defaultForNewRepos(),
				base.repositories()
		);
	}

	private static ResponseDefinitionBuilder okJson() {
		return aResponse().withStatus(200).withBody("{}");
	}

	@Test
	void anAttachedRepositoryInAnotherCaseIsTheSame() {
		stubFor(
				post(urlPathEqualTo(BASE + "/7/attach"))
						.willReturn(aResponse().withStatus(202))
		);
		var fixes = group(
				Map.of(
						"baseline",
						Desired.codeSecurityConfiguration()
								.withRepositories(List.of("One", "Two"))
				),
				List.of(defaults("baseline", "none", Set.of("one", "three")))
		).detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.extracting(
						it -> it instanceof DriftItem.SwitchingOff off
								? off.item()
								: it
				)
				.containsExactly(
						new DriftItem.SetDrift(
								"org_code_security_configurations.baseline.repositories",
								Set.of("Two"),
								Set.of()
						),
						new DriftItem.SectionExtra(
								"org_code_security_configurations.baseline.repositories.three"
						)
				);
		for (var fix : fixes) {
			if (fix.actionable() && !fix.items().isEmpty()) {
				assertThat(fix.fix().execute().unfixedItems()).isEmpty();
			}
		}
	}

}
