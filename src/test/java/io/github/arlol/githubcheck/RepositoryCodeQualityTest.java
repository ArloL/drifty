package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import java.util.function.UnaryOperator;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.drift.ManagedGroups;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;
import io.github.arlol.githubcheck.testsupport.SettingsServer;

/** GitHub Code Quality, through the checker. */
class RepositoryCodeQualityTest {

	private static final String SETUP = "/code-quality/setup";

	/**
	 * What GitHub answered for a public repository of an organization that
	 * never had it on, on 2026-12-26.
	 */
	private static final String OFF = """
			{"state": "not-configured", "languages": ["java-kotlin", "ruby"],
			 "updated_at": null, "schedule": null, "runner_type": "standard",
			 "runner_label": null, "ai_findings_option": "disabled"}
			""";
	private static final String ON = OFF
			.replace("not-configured", "configured");

	private static final SettingsServer GITHUB = new SettingsServer();

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(GITHUB))
			.build();

	@BeforeEach
	void setUp() {
		GITHUB.reset();
		serve(OFF, 202);
		wm.stubFor(any(anyUrl()).willReturn(ok()));
		wm.stubFor(get(urlPathEqualTo("/orgs/acme/repos")).willReturn(okJson("""
				[{"name": "widget", "archived": false, "visibility": "public"}]
				""")));
		wm.stubFor(
				get(urlPathEqualTo("/repos/acme/widget"))
						.willReturn(okJson(PatchResponse.REPOSITORY))
		);
	}

	private static void serve(String setup, int written) {
		GITHUB.serve(SETUP, setup, written, (before, body) -> {
			ObjectNode after = before.deepCopy();
			after.setAll((ObjectNode) body);
			return after;
		});
	}

	@Test
	void anUndeclaredSetupSendsNothing() throws Exception {
		assertThat(run(true, c -> c).status()).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
	}

	@Test
	void anUnmanagedGroupSendsNothing() throws Exception {
		Drifty.Repository widget = Desired.repository("widget");
		var entry = check(
				true,
				widget.withCodeQuality(everything(widget.codeQuality))
						.withManaged(only(Drifty.GroupName.TOPICS))
		);

		assertThat(entry.error()).isNull();
		assertThat(GITHUB.requests()).isEmpty();
	}

	@Test
	void aSetupThatMatchesIsNoDrift() throws Exception {
		assertThat(run(true, c -> c.withEnabled(false)).status())
				.isEqualTo(CheckResult.Status.OK);

		GITHUB.has(SETUP, ON);
		assertThat(
				run(
						true,
						c -> c.withEnabled(true)
								.withRunnerType(
										Drifty.RepositoryCodeScanningRunnerType.STANDARD
								)
								.withAiFindings(
										Drifty.CodeQualityAiFindings.DISABLED
								)
				).status()
		).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.writes()).isEmpty();
	}

	@Test
	void switchingItOnSendsEverythingDeclaredAndConverges() throws Exception {
		assertThat(run(false, RepositoryCodeQualityTest::everything).diffs())
				.containsExactly("code_quality.enabled: want=true got=false");

		assertThat(reports(run(true, RepositoryCodeQualityTest::everything)))
				.containsExactly("code_quality.enabled: FIXED");

		assertThat(GITHUB.writes()).containsExactly(
				"PATCH " + SETUP
						+ " {\"state\":\"configured\",\"runner_type\":\"labeled\",\"runner_label\":\"quality\",\"ai_findings_option\":\"on_push\"}"
		);
		assertThat(run(false, RepositoryCodeQualityTest::everything).diffs())
				.isEmpty();
	}

	/** It costs money, so only a declared true may do that. */
	@Test
	void nothingElseSwitchesItOn() throws Exception {
		UnaryOperator<Drifty.CodeQuality> withoutEnabled = c -> everything(c)
				.withEnabled(null);

		assertThat(run(true, withoutEnabled).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).containsExactly("GET " + SETUP);

		GITHUB.has(SETUP, ON);
		assertThat(run(false, withoutEnabled).diffs()).containsExactly(
				"code_quality.runner_type: want=labeled got=standard",
				"code_quality.runner_label: want=quality got=null",
				"code_quality.ai_findings: want=on_push got=disabled"
		);
	}

	@Test
	void switchingItOffSendsNothingElse() throws Exception {
		serve(ON, 200);

		assertThat(reports(run(true, c -> everything(c).withEnabled(false))))
				.containsExactly("code_quality.enabled: FIXED");
		assertThat(GITHUB.writes()).containsExactly(
				"PATCH " + SETUP + " {\"state\":\"not-configured\"}"
		);
	}

	@Test
	void onlyWhatDiffersIsWrittenAndTheLabelWithItsType() throws Exception {
		GITHUB.has(
				SETUP,
				ON.replace("standard", "labeled")
						.replace(
								"\"runner_label\": null",
								"\"runner_label\": \"old\""
						)
		);

		assertThat(reports(run(true, c -> everything(c).withAiFindings(null))))
				.containsExactly("code_quality.runner_label: FIXED");
		assertThat(reports(run(true, RepositoryCodeQualityTest::everything)))
				.containsExactly("code_quality.ai_findings: FIXED");

		assertThat(GITHUB.writes()).containsExactly(
				"PATCH " + SETUP
						+ " {\"runner_type\":\"labeled\",\"runner_label\":\"quality\"}",
				"PATCH " + SETUP + " {\"ai_findings_option\":\"on_push\"}"
		);
	}

	/** Switched on without its runner, the scan would run on GitHub's. */
	@Test
	void aRefusedRequestIsNotTakenApart() throws Exception {
		GITHUB.refuse(body -> body.has("ai_findings_option"));

		assertThat(reports(run(true, RepositoryCodeQualityTest::everything)))
				.singleElement()
				.asString()
				.startsWith("code_quality.enabled: FAILED")
				.contains("HTTP 422", "Validation Failed");
		assertThat(GITHUB.writes()).hasSize(1);
	}

	/** A 200 says it is done, so drifty looks. */
	@Test
	void aWriteGitHubIgnoresIsNotFixed() throws Exception {
		serve(OFF, 200);
		GITHUB.ignoreWrites();

		assertThat(
				reports(run(true, c -> c.withEnabled(true)))
		).containsExactly(
				"code_quality.enabled: FAILED (GitHub accepted the change but did not apply it: enabled: want=true got=false)"
		);

		GITHUB.has(SETUP, ON);
		assertThat(
				reports(
						run(
								true,
								c -> c.withAiFindings(
										Drifty.CodeQualityAiFindings.ON_PUSH
								)
						)
				)
		).containsExactly(
				"code_quality.ai_findings: FAILED (GitHub accepted the change but did not apply it: ai_findings: want=on_push got=disabled)"
		);
	}

	/** The scan would run on GitHub's runner, which nobody declared. */
	@Test
	void switchingItOnWithoutTheDeclaredRunnerIsNotFixed() throws Exception {
		GITHUB.serve(SETUP, OFF, 200, (before, body) -> {
			ObjectNode after = before.deepCopy();
			after.set("state", body.get("state"));
			return after;
		});

		assertThat(
				reports(
						run(
								true,
								c -> everything(c).withAiFindings(
										Drifty.CodeQualityAiFindings.DISABLED
								)
						)
				)
		).containsExactly(
				"code_quality.enabled: FAILED (GitHub accepted the change but did not apply it: runner_type: want=labeled got=standard, runner_label: want=quality got=null)"
		);
	}

	/** A 202 says a run is yet to apply it, so there is nothing to look at. */
	@Test
	void aChangeAppliedByARunIsNotReadAgain() throws Exception {
		GITHUB.ignoreWrites();

		assertThat(reports(run(true, c -> c.withEnabled(true))))
				.containsExactly("code_quality.enabled: FIXED");
		assertThat(GITHUB.requests())
				.containsExactly("GET " + SETUP, GITHUB.writes().getFirst());
	}

	/** What GitHub answered for a personal account's on 2026-12-26. */
	@Test
	void aRepositoryThatCannotHaveItIsNotWritten() throws Exception {
		String message = "Code quality is not available for this repository.";
		GITHUB.fail(SETUP, 404, "{\"message\": \"" + message + "\"}");

		assertThat(run(true, c -> c.withEnabled(false)).status())
				.isEqualTo(CheckResult.Status.OK);
		CheckResult.Entry entry = run(
				false,
				RepositoryCodeQualityTest::everything
		);
		assertThat(entry.diffs()).containsExactly(
				"code_quality.enabled: want=true unavailable: " + message
		);
		assertThat(entry.fixPreview()).isEmpty();
		assertThat(reports(run(true, RepositoryCodeQualityTest::everything)))
				.singleElement()
				.asString()
				.contains("UNAVAILABLE", message);
		assertThat(GITHUB.writes()).isEmpty();
	}

	@Test
	void aStateDriftyDoesNotKnowIsReportedAndNeverWritten() throws Exception {
		GITHUB.has(SETUP, ON.replace("configured", "paused"));

		assertThat(
				reports(run(true, c -> c.withEnabled(false)))
		).containsExactly(
				"code_quality.enabled: FAILED (GitHub reports the state paused, which drifty does not know)"
		);
		assertThat(GITHUB.writes()).isEmpty();
	}

	@Test
	void anotherValueDriftyDoesNotKnowIsAnOrdinaryDifference()
			throws Exception {
		GITHUB.has(SETUP, ON.replace("standard", "arm"));

		assertThat(run(true, c -> c.withEnabled(true)).status())
				.isEqualTo(CheckResult.Status.OK);
		UnaryOperator<Drifty.CodeQuality> standard = c -> c.withRunnerType(
				Drifty.RepositoryCodeScanningRunnerType.STANDARD
		);
		assertThat(run(false, standard).diffs()).containsExactly(
				"code_quality.runner_type: want=standard got=arm"
		);
		assertThat(reports(run(true, standard)))
				.containsExactly("code_quality.runner_type: FIXED");
	}

	@ParameterizedTest
	@ValueSource(ints = { 403, 404 })
	void aTokenThatMayNotReadItCostsItAlone(int status) throws Exception {
		GITHUB.fail(
				SETUP,
				status,
				"{\"message\": \"You are not authorized to read Code quality setup.\"}"
		);

		RefusedRead.staysOnItsSetting(
				wm,
				Drifty.GroupName.CODE_QUALITY,
				declaring(
						Desired.repository("widget"),
						c -> c.withEnabled(true)
				),
				"code_quality.enabled",
				"HTTP " + status,
				"not authorized to read"
		);
		assertThat(GITHUB.writes()).isEmpty();
	}

	@ParameterizedTest
	@CsvSource(
			delimiter = '|',
			value = { "503|{\"message\": \"Service unavailable\"}|HTTP 503",
					"200|{}|answer to GET /repos/acme/widget/code-quality/setup" }
	)
	void aSetupThatCouldNotBeReadIsAnError(
			int status,
			String body,
			String reason
	) throws Exception {
		GITHUB.fail(SETUP, status, body);

		CheckResult.Entry entry = check(
				true,
				declaring(
						Desired.repository("widget"),
						c -> c.withEnabled(true)
				)
		);

		assertThat(entry.status()).isEqualTo(CheckResult.Status.ERROR);
		// An answer without a required field ends its group, a failed
		// request the entry.
		assertThat(entry.error() + entry.groupErrors()).contains(reason);
		assertThat(GITHUB.writes()).isEmpty();
	}

	/** A value the config cannot declare would vanish from an export. */
	@Test
	void anExportSaysWhatItLeavesOut() throws Exception {
		GITHUB.has(
				SETUP,
				ON.replace("standard", "arm").replace("disabled", "nightly")
		);
		assertThat(unread()).containsExactly(
				"drifty does not know the AI findings nightly",
				"drifty does not know the runner type arm"
		);

		GITHUB.has(SETUP, ON.replace("configured", "paused"));
		assertThat(unread())
				.containsExactly("drifty does not know the state paused");

		GITHUB.has(SETUP, OFF);
		assertThat(unread()).isEmpty();
	}

	private static List<String> unread() throws Exception {
		FetchFailures failures = FetchFailures.collecting();
		new RepositoryStateReader(client(), failures).fetchState(
				new RepoRef("acme", "widget"),
				ManagedGroups.of(only(Drifty.GroupName.CODE_QUALITY)),
				false,
				Set.of(),
				false,
				OptInReads.ALL
		);
		assertThat(failures.failures())
				.noneMatch(FetchFailures.Failure::partly);
		return failures.failures()
				.stream()
				.map(FetchFailures.Failure::reason)
				.toList();
	}

	private static Drifty.CodeQuality everything(Drifty.CodeQuality from) {
		return from.withEnabled(true)
				.withRunnerType(Drifty.RepositoryCodeScanningRunnerType.LABELED)
				.withRunnerLabel("quality")
				.withAiFindings(Drifty.CodeQualityAiFindings.ON_PUSH);
	}

	private static List<String> reports(CheckResult.Entry entry) {
		return entry.fixReports()
				.stream()
				.map(CheckResult.FixReport::message)
				.toList();
	}

	private static CheckResult.Entry run(
			boolean fix,
			UnaryOperator<Drifty.CodeQuality> declare
	) throws Exception {
		CheckResult.Entry entry = check(
				fix,
				declaring(Desired.repository("widget"), declare)
		);
		assertThat(entry.error()).isNull();
		return entry;
	}

	private static Drifty.Repository declaring(
			Drifty.Repository widget,
			UnaryOperator<Drifty.CodeQuality> declare
	) {
		return widget.withCodeQuality(declare.apply(widget.codeQuality))
				.withManaged(only(Drifty.GroupName.CODE_QUALITY));
	}

	private static Drifty.Managed only(Drifty.GroupName group) {
		return new Drifty.Managed(Drifty.ManageMode.ONLY, List.of(group));
	}

	private static GitHubClient client() {
		return new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token"
		);
	}

	private static CheckResult.Entry check(
			boolean fix,
			Drifty.Repository desired
	) throws Exception {
		var client = client();
		return new RepositoryChecker(client, fix)
				.check(
						"acme",
						client.listOrgRepos("acme").orElseThrow(),
						List.of(desired)
				)
				.getFirst();
	}

}
