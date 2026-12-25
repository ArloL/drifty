package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;

/**
 * The security settings that are more than an on or off, checked and fixed.
 */
class RepositorySecurityDetailsTest {

	private static final String DEFAULT_SETUP = "/repos/acme/widget/code-scanning/default-setup";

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
			Drifty.GroupName group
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
												List.of(group)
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
