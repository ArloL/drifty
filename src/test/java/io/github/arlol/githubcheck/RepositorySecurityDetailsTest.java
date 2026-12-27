package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.drift.ManagedGroups;
import io.github.arlol.githubcheck.export.PklWriter;
import io.github.arlol.githubcheck.export.RepositoryExporter;
import io.github.arlol.githubcheck.export.SchemaDefaults;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.GraphQlStub;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;

/**
 * The security settings that are more than an on or off, checked and fixed.
 */
class RepositorySecurityDetailsTest {

	private static final String DEFAULT_SETUP = "/repos/acme/widget/code-scanning/default-setup";

	private static final String REPOSITORY = "/repos/acme/widget";

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options())
			.build();

	@BeforeEach
	void setUp() {
		wm.stubFor(any(anyUrl()).willReturn(ok()));
		wm.stubFor(get(urlPathEqualTo("/orgs/acme/repos")).willReturn(okJson("""
				[{"name": "widget", "archived": false, "visibility": "public"}]
				""")));
		wm.stubFor(
				get(urlPathEqualTo("/repos/acme/widget"))
						.willReturn(okJson(PatchResponse.REPOSITORY))
		);
		wm.stubFor(
				patch(urlPathEqualTo(DEFAULT_SETUP)).willReturn(
						aResponse().withStatus(202)
								.withBody("{\"run_id\": 1, \"run_url\": \"\"}")
				)
		);
	}

	// ─── Protections somebody switched on by hand

	private static final Drifty.GroupName[] OFF_UNLESS_SWITCHED_ON = {
			Drifty.GroupName.AUTOMATED_SECURITY_FIXES,
			Drifty.GroupName.PRIVATE_VULNERABILITY_REPORTING,
			Drifty.GroupName.CODE_SCANNING_DEFAULT_SETUP,
			Drifty.GroupName.IMMUTABLE_RELEASES,
			Drifty.GroupName.SECRET_SCANNING_VALIDITY_CHECKS,
			Drifty.GroupName.SECRET_SCANNING_NON_PROVIDER_PATTERNS,
			Drifty.GroupName.SECRET_SCANNING_AI_DETECTION,
			Drifty.GroupName.SECRET_SCANNING_DELEGATED_ALERT_DISMISSAL,
			Drifty.GroupName.SECRET_SCANNING_DELEGATED_BYPASS,
			Drifty.GroupName.ADVANCED_SECURITY };

	private static void everythingSwitchedOn() {
		switches("public", """
				"dependabot_security_updates": {"status": "enabled"},
				"secret_scanning_validity_checks": {"status": "enabled"},
				"secret_scanning_non_provider_patterns": {"status": "enabled"},
				"secret_scanning_ai_detection": {"status": "enabled"},
				"secret_scanning_delegated_alert_dismissal":
				  {"status": "enabled"},
				"secret_scanning_delegated_bypass": {"status": "enabled"},
				"secret_scanning_delegated_bypass_options": {"reviewers": [
				  {"reviewer_id": 7, "reviewer_type": "TEAM"}
				]},
				"advanced_security": {"status": "enabled"}
				""");
		defaultSetup("");
		wm.stubFor(
				get(
						urlPathEqualTo(REPOSITORY + "/immutable-releases")
				).willReturn(
						okJson(
								"{\"enabled\": true, \"enforced_by_owner\": false}"
						)
				)
		);
		wm.stubFor(
				get(
						urlPathEqualTo(
								REPOSITORY + "/private-vulnerability-reporting"
						)
				).willReturn(okJson("{\"enabled\": true}"))
		);
	}

	@Test
	void aConfigThatNamesNoneOfThemLeavesThemOn() throws Exception {
		everythingSwitchedOn();

		var entry = check(
				true,
				Desired.repository("widget"),
				OFF_UNLESS_SWITCHED_ON
		);

		assertThat(entry.error()).isNull();
		assertThat(entry.diffs()).isEmpty();
		assertThat(entry.fixReports()).isEmpty();
		// Nothing written, and nothing read beside the repository itself.
		wm.verify(1, anyRequestedFor(urlPathMatching(REPOSITORY + ".*")));

		// Without the section only a request would say that updates are on.
		switches("private", null);
		check(
				true,
				Desired.repository("widget")
						.withVisibility(Drifty.Visibility.PRIVATE),
				OFF_UNLESS_SWITCHED_ON
		);
		wm.verify(2, anyRequestedFor(urlPathMatching(REPOSITORY + ".*")));
	}

	@Test
	void aDeclaredFalseStillSwitchesThemOff() throws Exception {
		everythingSwitchedOn();

		var entry = check(
				false,
				Desired.repository("widget")
						.withAutomatedSecurityFixes(false)
						.withPrivateVulnerabilityReporting(false)
						.withCodeScanningDefaultSetup(false)
						.withImmutableReleases(false)
						.withSecretScanningValidityChecks(false)
						.withSecretScanningNonProviderPatterns(false)
						.withSecretScanningAiDetection(false)
						.withSecretScanningDelegatedAlertDismissal(false)
						.withSecretScanningDelegatedBypass(false)
						.withAdvancedSecurity(false),
				OFF_UNLESS_SWITCHED_ON
		);

		assertThat(entry.error()).isNull();
		assertThat(entry.diffs()).containsExactlyInAnyOrder(
				Arrays.stream(OFF_UNLESS_SWITCHED_ON)
						.map(group -> group + ".enabled: want=false got=true")
						.toArray(String[]::new)
		);
		// The repository, and the three it does not answer for.
		wm.verify(4, anyRequestedFor(urlPathMatching(REPOSITORY + ".*")));
	}

	// ─── Immutable releases an organization enforces

	@ParameterizedTest
	@CsvSource({ "true, false, 1", "true, true, 0", "false, false, 1" })
	void onlyADeclaredFalseMeetsTheOrganizationsEnforcement(
			boolean enforced,
			boolean declared,
			int drift
	) throws Exception {
		immutableReleases(enforced);
		var desired = Desired.repository("widget")
				.withImmutableReleases(declared);

		var checked = check(
				false,
				desired,
				Drifty.GroupName.IMMUTABLE_RELEASES
		);
		assertThat(checked.diffs()).hasSize(drift);
		if (enforced && !declared) {
			assertThat(checked.diffs()).containsExactly(
					"immutable_releases.enabled: want=false unavailable: the organization enforces immutable releases for this repository"
			);
		}
		assertThat(checked.fixPreview().isEmpty()).isEqualTo(enforced);

		var fixed = check(true, desired, Drifty.GroupName.IMMUTABLE_RELEASES);
		if (enforced && !declared) {
			assertThat(failures(fixed)).singleElement()
					.asString()
					.contains("the organization enforces");
		}
		wm.verify(0, putRequestedFor(anyUrl()));
		wm.verify(
				enforced ? 0 : 1,
				deleteRequestedFor(
						urlPathEqualTo(REPOSITORY + "/immutable-releases")
				)
		);
	}

	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	void anExportLeavesOutWhatTheOrganizationEnforces(boolean enforced)
			throws Exception {
		immutableReleases(enforced);
		var client = new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token"
		);
		var state = new RepositoryStateReader(
				client,
				FetchFailures.STRICT
		).fetchState(
				new RepoRef("acme", "widget"),
				client.listOrgRepos("acme").orElseThrow().getFirst(),
				ManagedGroups.of(
						new Drifty.Managed(
								Drifty.ManageMode.ONLY,
								List.of(Drifty.GroupName.IMMUTABLE_RELEASES)
						)
				)
		);

		String exported = PklWriter.write(
				RepositoryExporter.entry(
						state,
						List.of(),
						SchemaDefaults.of(
								Path.of("config/drifty.pkl")
										.toAbsolutePath()
										.toString()
						)
				)
		);

		assertThat(exported.contains("immutableReleases = true"))
				.isEqualTo(!enforced);
		assertThat(exported.contains("immutableReleases")).isEqualTo(!enforced);
	}

	private static void immutableReleases(boolean enforced) {
		switches("public", null);
		wm.stubFor(
				get(
						urlPathEqualTo(REPOSITORY + "/immutable-releases")
				).willReturn(
						okJson(
								"{\"enabled\": true, \"enforced_by_owner\": "
										+ enforced + "}"
						)
				)
		);
	}

	// ─── Code scanning default setup

	private static final Drifty.RepositoryCodeScanningDefaultSetupOptions NOTHING = Desired
			.repository("widget").codeScanningDefaultSetupOptions;

	private static final Drifty.RepositoryCodeScanningDefaultSetupOptions EVERYTHING = NOTHING
			.withQuerySuite(Drifty.CodeScanningQuerySuite.EXTENDED)
			.withThreatModel(Drifty.CodeScanningThreatModel.REMOTE_AND_LOCAL)
			.withRunnerType(Drifty.RepositoryCodeScanningRunnerType.LABELED)
			.withRunnerLabel("codeql");

	private static void defaultSetup(String options) {
		wm.stubFor(
				get(urlPathEqualTo(DEFAULT_SETUP)).willReturn(
						okJson("{\"state\": \"configured\"" + options + "}")
				)
		);
	}

	private static CheckResult.Entry codeScanning(
			boolean fix,
			Drifty.RepositoryCodeScanningDefaultSetupOptions options
	) throws Exception {
		return check(
				fix,
				Desired.repository("widget")
						.withCodeScanningDefaultSetup(true)
						.withCodeScanningDefaultSetupOptions(options),
				Drifty.GroupName.CODE_SCANNING_DEFAULT_SETUP
		);
	}

	@Test
	void undeclaredScanOptionsAreNeitherReportedNorSent() throws Exception {
		defaultSetup("""
				, "query_suite": "extended", "threat_model": "remote_and_local",
				"runner_type": "labeled", "runner_label": "codeql"
				""");

		assertThat(codeScanning(false, NOTHING).diffs()).isEmpty();
		codeScanning(true, NOTHING);
		wm.verify(0, patchRequestedFor(urlPathEqualTo(DEFAULT_SETUP)));
	}

	@Test
	void declaredScanOptionsThatMatchAreNoDrift() throws Exception {
		defaultSetup("""
				, "query_suite": "extended", "threat_model": "remote_and_local",
				"runner_type": "labeled", "runner_label": "codeql"
				""");

		assertThat(codeScanning(false, EVERYTHING).diffs()).isEmpty();
	}

	@Test
	void everyDeclaredScanOptionIsReportedAndSent() throws Exception {
		defaultSetup("""
				, "query_suite": "default", "threat_model": "remote",
				"runner_type": "standard", "runner_label": ""
				""");

		assertThat(
				codeScanning(false, EVERYTHING).diffs()
		).containsExactlyInAnyOrder(
				"code_scanning_default_setup.query_suite: want=extended got=default",
				"code_scanning_default_setup.threat_model: want=remote_and_local got=remote",
				"code_scanning_default_setup.runner_type: want=labeled got=standard",
				"code_scanning_default_setup.runner_label: want=codeql got="
		);
		assertThat(codeScanning(true, EVERYTHING).status())
				.isEqualTo(CheckResult.Status.OK);
		sent(DEFAULT_SETUP, """
				{"state": "configured", "query_suite": "extended",
				 "threat_model": "remote_and_local",
				 "runner_type": "labeled", "runner_label": "codeql"}
				""");
	}

	@Test
	void onlyTheDriftedScanOptionIsSent() throws Exception {
		defaultSetup("""
				, "query_suite": "extended", "threat_model": "remote",
				"runner_type": "standard", "runner_label": null
				""");

		var entry = codeScanning(
				true,
				NOTHING.withQuerySuite(Drifty.CodeScanningQuerySuite.DEFAULT)
						.withThreatModel(Drifty.CodeScanningThreatModel.REMOTE)
		);

		assertThat(entry.status()).isEqualTo(CheckResult.Status.OK);
		sent(DEFAULT_SETUP, """
				{"state": "configured", "query_suite": "default"}
				""");
	}

	/** A label says nothing without the type it belongs to. */
	@Test
	void aDriftedRunnerLabelIsSentWithItsType() throws Exception {
		defaultSetup("""
				, "query_suite": "default", "threat_model": "remote",
				"runner_type": "labeled", "runner_label": "old"
				""");

		codeScanning(
				true,
				EVERYTHING.withQuerySuite(null).withThreatModel(null)
		);

		sent(DEFAULT_SETUP, """
				{"state": "configured",
				 "runner_type": "labeled", "runner_label": "codeql"}
				""");
	}

	@Test
	void switchingScanningOnSendsWhatIsDeclared() throws Exception {
		wm.stubFor(get(urlPathEqualTo(DEFAULT_SETUP)).willReturn(okJson("""
				{"state": "not-configured", "query_suite": "default",
				 "threat_model": "remote"}
				""")));
		var declared = NOTHING
				.withQuerySuite(Drifty.CodeScanningQuerySuite.DEFAULT)
				.withRunnerType(Drifty.RepositoryCodeScanningRunnerType.LABELED)
				.withRunnerLabel("codeql");

		assertThat(codeScanning(false, declared).diffs()).containsExactly(
				"code_scanning_default_setup.enabled: want=true got=false"
		);
		codeScanning(true, declared);

		sent(DEFAULT_SETUP, """
				{"state": "configured", "query_suite": "default",
				 "runner_type": "labeled", "runner_label": "codeql"}
				""");
	}

	@Test
	void scanOptionsAreNotComparedWhileScanningIsOff() throws Exception {
		defaultSetup(", \"query_suite\": \"default\"");
		var off = Desired.repository("widget")
				.withCodeScanningDefaultSetup(false)
				.withCodeScanningDefaultSetupOptions(EVERYTHING);

		assertThat(
				check(false, off, Drifty.GroupName.CODE_SCANNING_DEFAULT_SETUP)
						.diffs()
		).containsExactly(
				"code_scanning_default_setup.enabled: want=false got=true"
		);
		check(true, off, Drifty.GroupName.CODE_SCANNING_DEFAULT_SETUP);
		sent(DEFAULT_SETUP, "{\"state\": \"not-configured\"}");

		wm.stubFor(
				get(urlPathEqualTo(DEFAULT_SETUP))
						.willReturn(okJson("{\"state\": \"not-configured\"}"))
		);
		assertThat(
				check(false, off, Drifty.GroupName.CODE_SCANNING_DEFAULT_SETUP)
						.diffs()
		).isEmpty();
	}

	/** They say how it runs, not that it should. */
	@Test
	void scanOptionsAloneAreComparedWhileGitHubScans() throws Exception {
		var options = Desired.repository("widget")
				.withCodeScanningDefaultSetupOptions(
						NOTHING.withQuerySuite(
								Drifty.CodeScanningQuerySuite.EXTENDED
						)
				);
		defaultSetup(", \"query_suite\": \"default\"");

		assertThat(
				check(
						false,
						options,
						Drifty.GroupName.CODE_SCANNING_DEFAULT_SETUP
				).diffs()
		).containsExactly(
				"code_scanning_default_setup.query_suite: want=extended got=default"
		);

		wm.stubFor(
				get(urlPathEqualTo(DEFAULT_SETUP))
						.willReturn(okJson("{\"state\": \"not-configured\"}"))
		);
		assertThat(
				check(
						false,
						options,
						Drifty.GroupName.CODE_SCANNING_DEFAULT_SETUP
				).diffs()
		).isEmpty();
	}

	/** Sent on their own, the scan could start on GitHub's runners. */
	@Test
	void refusedScanOptionsAreNotRetriedOneByOne() throws Exception {
		wm.stubFor(
				get(urlPathEqualTo(DEFAULT_SETUP))
						.willReturn(okJson("{\"state\": \"not-configured\"}"))
		);
		wm.stubFor(
				patch(urlPathEqualTo(DEFAULT_SETUP)).willReturn(
						aResponse().withStatus(422)
								.withBody("{\"message\": \"No such runner\"}")
				)
		);

		assertThat(failures(codeScanning(true, EVERYTHING))).singleElement()
				.asString()
				.contains("422", "No such runner");
		wm.verify(1, patchRequestedFor(urlPathEqualTo(DEFAULT_SETUP)));
	}

	// ─── Code Security

	/** The repository with these switches, private unless said otherwise. */
	private static void switches(String visibility, @Nullable String toggles) {
		String repository = PatchResponse.REPOSITORY
				.replace("\"public\"", "\"" + visibility + "\"")
				.replaceFirst(
						"\\{",
						"{\"owner\": {\"login\": \"acme\", \"type\": \"Organization\"},"
								+ (toggles == null ? ""
										: "\"security_and_analysis\": {"
												+ toggles + "},")
				);
		wm.stubFor(
				get(urlPathEqualTo(REPOSITORY)).willReturn(okJson(repository))
		);
		wm.stubFor(
				patch(urlPathEqualTo(REPOSITORY))
						.willReturn(PatchResponse.applying(repository))
		);
	}

	private static Drifty.Repository codeSecurity(@Nullable Boolean wanted) {
		return Desired.repository("widget")
				.withVisibility(Drifty.Visibility.PRIVATE)
				.withCodeSecurity(wanted);
	}

	private static List<String> codeSecurityDiffs(@Nullable Boolean wanted)
			throws Exception {
		return check(
				false,
				codeSecurity(wanted),
				Drifty.GroupName.CODE_SECURITY
		).diffs();
	}

	@ParameterizedTest
	@ValueSource(strings = { "enabled", "disabled" })
	void undeclaredCodeSecurityIsNeitherReportedNorSent(String status)
			throws Exception {
		switches(
				"private",
				"\"code_security\": {\"status\": \"" + status + "\"}"
		);

		assertThat(codeSecurityDiffs(null)).isEmpty();
		check(true, codeSecurity(null), Drifty.GroupName.CODE_SECURITY);
		wm.verify(0, patchRequestedFor(urlPathEqualTo(REPOSITORY)));
	}

	@ParameterizedTest
	@CsvSource({ "true,enabled,disabled", "false,disabled,enabled" })
	void declaredCodeSecurityIsComparedAndSentAlone(
			boolean wanted,
			String same,
			String other
	) throws Exception {
		switches(
				"private",
				"\"code_security\": {\"status\": \"" + same + "\"}"
		);
		assertThat(codeSecurityDiffs(wanted)).isEmpty();

		switches(
				"private",
				"\"code_security\": {\"status\": \"" + other + "\"}"
		);
		assertThat(codeSecurityDiffs(wanted)).containsExactly(
				"code_security.enabled: want=%s got=%s"
						.formatted(wanted, !wanted)
		);
		assertThat(
				check(
						true,
						codeSecurity(wanted),
						Drifty.GroupName.CODE_SECURITY
				).status()
		).isEqualTo(CheckResult.Status.OK);
		sent(REPOSITORY, """
				{"security_and_analysis": {"code_security": {"status": "%s"}}}
				""".formatted(same));
	}

	/** An answer without the switch is not one that switched it on. */
	@Test
	void codeSecurityGitHubDoesNotReportBackIsNotFixed() throws Exception {
		switches("private", "\"secret_scanning\": {\"status\": \"enabled\"}");
		wm.stubFor(
				patch(urlPathEqualTo(REPOSITORY))
						.willReturn(okJson(PatchResponse.REPOSITORY))
		);

		assertThat(codeSecurityDiffs(false)).isEmpty();
		assertThat(
				failures(
						check(
								true,
								codeSecurity(true),
								Drifty.GroupName.CODE_SECURITY
						)
				)
		).singleElement().asString().contains("did not apply it");
	}

	/** GitHub's answer for a public repository has no such switch. */
	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	void aPublicRepositoryWithoutTheSwitchIsNoDrift(boolean wanted)
			throws Exception {
		switches("public", "\"secret_scanning\": {\"status\": \"enabled\"}");

		assertThat(codeSecurityDiffs(wanted)).isEmpty();
	}

	@Test
	void codeSecurityIsUnavailableWithoutTheSection() throws Exception {
		switches("private", null);

		assertThat(codeSecurityDiffs(true)).singleElement()
				.asString()
				.contains("code_security.enabled: want=true unavailable");
		assertThat(codeSecurityDiffs(false)).isEmpty();
	}

	/** GitHub answers no switch there, and 422 to one that turns it on. */
	@Test
	void aPublicRepositoryHasAdvancedSecurityAlready() throws Exception {
		switches("public", "\"secret_scanning\": {\"status\": \"enabled\"}");

		for (boolean wanted : new boolean[] { true, false }) {
			assertThat(
					check(
							false,
							Desired.repository("widget")
									.withAdvancedSecurity(wanted),
							Drifty.GroupName.ADVANCED_SECURITY
					).diffs()
			).isEmpty();
		}
	}

	/** Sending it could switch off the Code Security the config asks for. */
	@Test
	void advancedSecurityIsNotSwitchedOffUnderDeclaredCodeSecurity()
			throws Exception {
		switches("private", """
				"advanced_security": {"status": "enabled"},
				"code_security": {"status": "enabled"}
				""");

		var checked = check(
				false,
				codeSecurity(true).withAdvancedSecurity(false),
				Drifty.GroupName.ADVANCED_SECURITY
		);
		assertThat(checked.diffs()).containsExactly(
				"advanced_security.enabled: want=false got=true"
		);
		assertThat(checked.fixPreview()).isEmpty();
		assertThat(
				failures(
						check(
								true,
								codeSecurity(true).withAdvancedSecurity(false),
								Drifty.GroupName.ADVANCED_SECURITY
						)
				)
		).singleElement()
				.asString()
				.contains(": FAILED (", "codeSecurity = true");
		wm.verify(0, patchRequestedFor(urlPathEqualTo(REPOSITORY)));

		check(
				true,
				codeSecurity(null).withAdvancedSecurity(false),
				Drifty.GroupName.ADVANCED_SECURITY
		);
		sent(REPOSITORY, """
				{"security_and_analysis":
				 {"advanced_security": {"status": "disabled"}}}
				""");
	}

	/** It could take Advanced Security along, which the config leaves open. */
	@Test
	void codeSecurityIsNotSwitchedOffUnderUndeclaredAdvancedSecurity()
			throws Exception {
		switches("private", """
				"advanced_security": {"status": "enabled"},
				"code_security": {"status": "enabled"}
				""");

		assertThat(
				failures(
						check(
								true,
								codeSecurity(false),
								Drifty.GroupName.CODE_SECURITY
						)
				)
		).singleElement()
				.asString()
				.contains(": LEFT ALONE (", "advancedSecurity is on");
		wm.verify(0, patchRequestedFor(urlPathEqualTo(REPOSITORY)));
	}

	@Test
	void aConfigThatWantsAdvancedButNotCodeSecurityWritesNeither()
			throws Exception {
		switches("private", """
				"advanced_security": {"status": "disabled"},
				"code_security": {"status": "enabled"}
				""");
		var desired = codeSecurity(false).withAdvancedSecurity(true);

		check(true, desired, Drifty.GroupName.ADVANCED_SECURITY);
		var entry = check(true, desired, Drifty.GroupName.CODE_SECURITY);

		assertThat(failures(entry)).singleElement()
				.asString()
				.contains(": FAILED (", "advancedSecurity");
		wm.verify(0, patchRequestedFor(urlPathEqualTo(REPOSITORY)));
	}

	// ─── Switches GitHub accepts and ignores

	/** Seen on 2026-12-26 on the public repository of a personal account. */
	@Test
	void aSwitchGitHubAcceptsAndIgnoresIsNotFixed() throws Exception {
		switches("public", "\"secret_scanning\": {\"status\": \"disabled\"}");
		wm.stubFor(
				patch(urlPathEqualTo(REPOSITORY)).willReturn(
						PatchResponse.ignoring(PatchResponse.REPOSITORY)
				)
		);

		var entry = check(
				true,
				Desired.repository("widget")
						.withSecretScanningValidityChecks(true)
						.withSecretScanningNonProviderPatterns(true)
						.withSecretScanningAiDetection(true)
						.withSecretScanningDelegatedAlertDismissal(true)
						.withSecretScanningDelegatedBypass(true),
				Drifty.GroupName.SECRET_SCANNING,
				Drifty.GroupName.SECRET_SCANNING_PUSH_PROTECTION,
				Drifty.GroupName.SECRET_SCANNING_VALIDITY_CHECKS,
				Drifty.GroupName.SECRET_SCANNING_NON_PROVIDER_PATTERNS,
				Drifty.GroupName.SECRET_SCANNING_AI_DETECTION,
				Drifty.GroupName.SECRET_SCANNING_DELEGATED_ALERT_DISMISSAL,
				Drifty.GroupName.SECRET_SCANNING_DELEGATED_BYPASS
		);

		assertThat(entry.status()).isEqualTo(CheckResult.Status.DRIFT);
		assertThat(failures(entry)).hasSize(7)
				.allMatch(
						failure -> failure.contains(
								"GitHub accepted the change but did not apply it: it still reports false"
						)
				);
	}

	/** The switch took and the list did not: only the list is left. */
	@Test
	void bypassReviewersGitHubIgnoresAreNotFixed() throws Exception {
		switches(
				"public",
				"\"secret_scanning_delegated_bypass\": {\"status\": \"disabled\"}"
		);
		wm.stubFor(
				patch(urlPathEqualTo(REPOSITORY)).willReturn(
						okJson(
								PatchResponse.REPOSITORY.replaceFirst(
										"\\{",
										"""
												{"security_and_analysis": {
												  "secret_scanning_delegated_bypass": {"status": "enabled"}
												},"""
								)
						)
				)
		);

		var entry = bypass(
				true,
				Desired.bypassReviewer(
						7,
						Drifty.SecretScanningBypassReviewerType.TEAM
				)
		);

		assertThat(failures(entry)).singleElement()
				.asString()
				.contains("reviewers", "did not apply it: it still reports []");
	}

	// ─── Secret scanning bypass reviewers

	private static CheckResult.Entry bypass(
			boolean fix,
			Drifty.SecretScanningBypassReviewer reviewer
	) throws Exception {
		return check(
				fix,
				Desired.repository("widget")
						.withSecretScanningDelegatedBypass(true)
						.withSecretScanningDelegatedBypassReviewers(
								List.of(reviewer)
						),
				Drifty.GroupName.SECRET_SCANNING_DELEGATED_BYPASS
		);
	}

	private static void reviewer(String mode) {
		switches("public", """
				"secret_scanning_delegated_bypass": {"status": "enabled"},
				"secret_scanning_delegated_bypass_options": {"reviewers": [
				  {"reviewer_id": 7, "reviewer_type": "TEAM"%s}
				]}
				""".formatted(mode));
	}

	@Test
	void aBypassReviewersModeIsComparedAndSent() throws Exception {
		var always = Desired.bypassReviewer(
				7,
				Drifty.SecretScanningBypassReviewerType.TEAM
		);
		var exempt = always
				.withMode(Drifty.SecretScanningBypassReviewerMode.EXEMPT);
		String body = """
				{"security_and_analysis": {
				  "secret_scanning_delegated_bypass": {"status": "enabled"},
				  "secret_scanning_delegated_bypass_options": {"reviewers": [
				    {"reviewer_id": 7, "reviewer_type": "TEAM", "mode": "EXEMPT"}
				  ]}
				}}
				""";

		reviewer(", \"mode\": \"EXEMPT\"");
		assertThat(bypass(false, exempt).diffs()).isEmpty();
		assertThat(bypass(false, always).diffs()).singleElement()
				.asString()
				.contains("TEAM:7:ALWAYS", "TEAM:7:EXEMPT");

		reviewer(", \"mode\": \"ALWAYS\"");
		assertThat(bypass(false, always).diffs()).isEmpty();
		assertThat(bypass(false, exempt).diffs()).hasSize(1);
		assertThat(bypass(true, exempt).status())
				.isEqualTo(CheckResult.Status.OK);
		sent(REPOSITORY, body);
	}

	/** Whether the switch is on is then GitHub's to say. */
	@Test
	void reviewersAloneAreComparedWhileTheBypassIsOn() throws Exception {
		var desired = Desired.repository("widget")
				.withSecretScanningDelegatedBypassReviewers(
						List.of(
								Desired.bypassReviewer(
										8,
										Drifty.SecretScanningBypassReviewerType.TEAM
								)
						)
				);
		var group = Drifty.GroupName.SECRET_SCANNING_DELEGATED_BYPASS;

		reviewer("");
		assertThat(check(false, desired, group).diffs()).singleElement()
				.asString()
				.contains("reviewers", "TEAM:8:ALWAYS", "TEAM:7:ALWAYS");
		check(true, desired, group);
		sent(
				REPOSITORY,
				"""
						{"security_and_analysis": {
						  "secret_scanning_delegated_bypass": {"status": "enabled"},
						  "secret_scanning_delegated_bypass_options": {"reviewers": [
						    {"reviewer_id": 8, "reviewer_type": "TEAM", "mode": "ALWAYS"}
						  ]}
						}}
						"""
		);

		switches(
				"public",
				"\"secret_scanning_delegated_bypass\": {\"status\": \"disabled\"}"
		);
		assertThat(check(false, desired, group).diffs()).isEmpty();
	}

	@Test
	void anUndeclaredModeMatchesAnAnswerWithoutOne() throws Exception {
		reviewer("");

		assertThat(
				bypass(
						false,
						Desired.bypassReviewer(
								7,
								Drifty.SecretScanningBypassReviewerType.TEAM
						)
				).diffs()
		).isEmpty();
	}

	// ─── Collaborator roles

	/** alice on the repository with {@code permission}, as GraphQL says it. */
	private static void collaborator(String permission) {
		wm.stubFor(
				post(urlPathEqualTo("/graphql")).willReturn(
						okJson(
								GraphQlStub.sections(
										null,
										null,
										"{\"permission\": \"" + permission
												+ "\", \"node\": {\"login\": \"alice\"}}",
										true
								)
						)
				)
		);
	}

	private static CheckResult.Entry collaborators(
			boolean fix,
			Map<String, Drifty.CollaboratorPermission> users
	) throws Exception {
		wm.stubFor(
				get(urlPathEqualTo("/repos/acme/widget/teams"))
						.willReturn(okJson("[]"))
		);
		return check(
				fix,
				Desired.repository("widget").withCollaborators(users),
				Drifty.GroupName.COLLABORATORS
		);
	}

	@Test
	void moderateIsARoleOfItsOwn() throws Exception {
		var moderate = Map.of("alice", Drifty.CollaboratorPermission.MODERATE);
		var pull = Map.of("alice", Drifty.CollaboratorPermission.PULL);

		collaborator("MODERATE");
		assertThat(collaborators(false, moderate).diffs()).isEmpty();
		assertThat(collaborators(false, pull).diffs())
				.containsExactly("collaborators.alice: want=pull got=moderate");
		assertThat(collaborators(false, Map.of()).diffs()).containsExactly(
				"collaborators.alice: extra (should not exist)"
		);

		collaborator("READ");
		assertThat(collaborators(false, moderate).diffs())
				.containsExactly("collaborators.alice: want=moderate got=pull");
		collaborators(true, moderate);
		wm.verify(
				putRequestedFor(
						urlPathEqualTo("/repos/acme/widget/collaborators/alice")
				).withRequestBody(equalToJson("{\"permission\": \"moderate\"}"))
		);
	}

	@Test
	void aRoleDriftyDoesNotKnowIsReportedAndNotReplaced() throws Exception {
		collaborator("SOMETHING_NEW");
		var pull = Map.of("alice", Drifty.CollaboratorPermission.PULL);

		var checked = collaborators(false, pull);
		assertThat(checked.diffs()).containsExactly(
				"collaborators.alice: want=pull got=role \"something_new\""
		);
		assertThat(checked.fixPreview()).isEmpty();
		assertThat(failures(collaborators(true, pull))).singleElement()
				.asString()
				.contains("does not replace a role");
		wm.verify(0, putRequestedFor(anyUrl()));
	}

	private static final String ALICE = "/repos/acme/widget/collaborators/alice";

	private static final Map<String, Drifty.CollaboratorPermission> PUSH = Map
			.of("alice", Drifty.CollaboratorPermission.PUSH);

	private static void highestRole(String body) {
		wm.stubFor(
				get(urlPathEqualTo(ALICE + "/permission"))
						.willReturn(okJson(body))
		);
	}

	/** GraphQL calls a custom role based on read READ. */
	@Test
	void aCustomRoleBehindALevelIsNotReplaced() throws Exception {
		switches("public", null);
		collaborator("READ");
		highestRole("{\"permission\": \"read\", \"role_name\": \"security\"}");

		assertThat(collaborators(false, PUSH).diffs())
				.containsExactly("collaborators.alice: want=push got=pull");
		wm.verify(0, getRequestedFor(urlPathEqualTo(ALICE + "/permission")));

		assertThat(failures(collaborators(true, PUSH))).singleElement()
				.asString()
				.contains("role \"security\"", "does not replace a role");
		wm.verify(0, putRequestedFor(anyUrl()));
	}

	@ParameterizedTest
	@ValueSource(
			strings = { "read", "triage", "moderate", "write", "maintain",
					"admin" }
	)
	void aStandardRoleIsReplaced(String role) throws Exception {
		switches("public", null);
		collaborator("READ");
		highestRole("{\"role_name\": \"" + role + "\"}");
		wm.stubFor(
				put(urlPathEqualTo(ALICE))
						.willReturn(aResponse().withStatus(204))
		);

		assertThat(collaborators(true, PUSH).status())
				.isEqualTo(CheckResult.Status.OK);
		wm.verify(1, putRequestedFor(urlPathEqualTo(ALICE)));
	}

	@Test
	void aRoleGitHubDoesNotNameIsNotReplaced() throws Exception {
		switches("public", null);
		collaborator("READ");

		highestRole("{\"permission\": \"read\"}");
		assertThat(failures(collaborators(true, PUSH))).hasSize(1);
		wm.stubFor(
				get(urlPathEqualTo(ALICE + "/permission"))
						.willReturn(aResponse().withStatus(403))
		);
		assertThat(failures(collaborators(true, PUSH))).singleElement()
				.asString()
				.contains("HTTP 403");
		wm.verify(0, putRequestedFor(anyUrl()));
	}

	/** Only organizations have custom roles; a newcomer has none to lose. */
	@Test
	void theRoleIsNotReadWhereNoneCanBeLost() throws Exception {
		collaborator("READ");
		collaborators(true, PUSH);
		switches("public", null);
		collaborators(true, Map.of("bob", Drifty.CollaboratorPermission.PUSH));

		wm.verify(1, putRequestedFor(urlPathEqualTo(ALICE)));
		wm.verify(
				1,
				putRequestedFor(
						urlPathEqualTo("/repos/acme/widget/collaborators/bob")
				)
		);
		for (String login : List.of("alice", "bob")) {
			wm.verify(
					0,
					getRequestedFor(
							urlPathEqualTo(
									"/repos/acme/widget/collaborators/" + login
											+ "/permission"
							)
					)
			);
		}
	}

	@Test
	void aTeamsUnknownRoleIsNotReplaced() throws Exception {
		switches("public", null);
		wm.stubFor(GraphQlStub.atDefaults());
		wm.stubFor(
				get(urlPathEqualTo("/repos/acme/widget/teams"))
						.willReturn(okJson("""
								[{"slug": "core", "permission": "security",
								  "permissions": {"pull": true}}]
								"""))
		);
		var desired = Desired.repository("widget")
				.withTeamPermissions(
						Map.of("core", Drifty.CollaboratorPermission.PUSH)
				);

		var checked = check(false, desired, Drifty.GroupName.COLLABORATORS);
		assertThat(checked.diffs()).containsExactly(
				"collaborators.teams.core: want=push got=role \"security\""
		);
		assertThat(checked.fixPreview()).isEmpty();
		assertThat(
				failures(check(true, desired, Drifty.GroupName.COLLABORATORS))
		).singleElement().asString().contains("does not replace a role");
		wm.verify(0, putRequestedFor(anyUrl()));
	}

	// ─── Helpers

	private static void sent(String path, String body) {
		wm.verify(1, patchRequestedFor(urlPathEqualTo(path)));
		wm.verify(
				patchRequestedFor(urlPathEqualTo(path))
						.withRequestBody(equalToJson(body))
		);
	}

	private static CheckResult.Entry check(
			boolean fix,
			Drifty.Repository desired,
			Drifty.GroupName... groups
	) throws Exception {
		var client = new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token"
		);
		List<CheckResult.Entry> entries = new RepositoryChecker(client, fix)
				.check(
						"acme",
						client.listOrgRepos("acme").orElseThrow(),
						List.of(
								desired.withManaged(
										new Drifty.Managed(
												Drifty.ManageMode.ONLY,
												List.of(groups)
										)
								)
						)
				);
		assertThat(entries).hasSize(1);
		assertThat(entries.getFirst().error()).isNull();
		return entries.getFirst();
	}

	private static List<@Nullable String> failures(CheckResult.Entry entry) {
		return entry.fixReports()
				.stream()
				.filter(report -> !report.fixed())
				.<@Nullable String>map(CheckResult.FixReport::message)
				.toList();
	}

}
