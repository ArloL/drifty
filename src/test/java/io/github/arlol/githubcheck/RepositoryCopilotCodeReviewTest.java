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

import com.fasterxml.jackson.databind.JsonNode;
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

/** How Copilot reviews a repository's pull requests, through the checker. */
class RepositoryCopilotCodeReviewTest {

	private static final String SETTINGS = "/copilot/code-review/settings";

	/** What GitHub answered for an untouched repository on 2026-12-26. */
	private static final String UNTOUCHED = """
			{"review_effort": {"configured": null, "effective": "balanced"},
			 "available_review_efforts": ["adaptive", "lite", "balanced", "max"],
			 "severity_filter": "no_filter", "custom_instructions_enabled": true,
			 "mcp_enabled": true, "cross_repo_context_enabled": true}
			""";

	private static final SettingsServer GITHUB = new SettingsServer();

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(GITHUB))
			.build();

	@BeforeEach
	void setUp() {
		GITHUB.reset();
		GITHUB.serve(
				SETTINGS,
				UNTOUCHED,
				200,
				RepositoryCopilotCodeReviewTest::written
		);
		wm.stubFor(any(anyUrl()).willReturn(ok()));
		wm.stubFor(get(urlPathEqualTo("/orgs/acme/repos")).willReturn(okJson("""
				[{"name": "widget", "archived": false, "visibility": "public"}]
				""")));
		wm.stubFor(
				get(urlPathEqualTo("/repos/acme/widget"))
						.willReturn(okJson(PatchResponse.REPOSITORY))
		);
	}

	/** The effort goes out as a string and comes back inside an object. */
	private static JsonNode written(JsonNode before, JsonNode body) {
		ObjectNode after = before.deepCopy();
		body.properties().forEach(field -> {
			if (!field.getKey().equals("review_effort")) {
				after.set(field.getKey(), field.getValue());
			} else if (field.getValue().asText().equals("inherit")) {
				after.withObject("/review_effort").putNull("configured");
			} else {
				after.withObject("/review_effort")
						.set("configured", field.getValue());
			}
		});
		return after;
	}

	@Test
	void undeclaredSettingsSendNothing() throws Exception {
		assertThat(run(true, c -> c).status()).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
	}

	@Test
	void anUnmanagedGroupSendsNothing() throws Exception {
		Drifty.Repository widget = Desired.repository("widget");
		var entry = check(
				true,
				widget.withCopilotCodeReview(all(widget.copilotCodeReview))
						.withManaged(only(Drifty.GroupName.TOPICS))
		);

		assertThat(entry.error()).isNull();
		assertThat(GITHUB.requests()).isEmpty();
	}

	@Test
	void settingsThatMatchAreNoDrift() throws Exception {
		assertThat(
				run(
						true,
						c -> c.withReviewEffort("inherit")
								.withSeverityFilter(
										Drifty.CopilotReviewSeverityFilter.NO_FILTER
								)
								.withCustomInstructions(true)
								.withMcp(true)
								.withPublicRepositorySearch(true)
				).status()
		).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).containsExactly("GET " + SETTINGS);
	}

	@Test
	void aFixWritesEverythingInOneRequestAndConverges() throws Exception {
		assertThat(
				run(false, RepositoryCopilotCodeReviewTest::all).diffs()
		).containsExactly(
				"copilot_code_review.review_effort: want=lite got=inherit",
				"copilot_code_review.severity_filter: want=low_and_medium got=no_filter",
				"copilot_code_review.custom_instructions: want=false got=true",
				"copilot_code_review.mcp: want=false got=true",
				"copilot_code_review.public_repository_search: want=false got=true"
		);

		assertThat(reports(run(true, RepositoryCopilotCodeReviewTest::all)))
				.hasSize(5)
				.allMatch(report -> report.endsWith(": FIXED"));

		assertThat(GITHUB.writes()).containsExactly(
				"PATCH " + SETTINGS
						+ " {\"review_effort\":\"lite\",\"severity_filter\":\"low_and_medium\",\"custom_instructions_enabled\":false,\"mcp_enabled\":false,\"cross_repo_context_enabled\":false}"
		);
		assertThat(run(false, RepositoryCopilotCodeReviewTest::all).diffs())
				.isEmpty();
	}

	/** The others differ from the config's idea of nothing, and stay. */
	@Test
	void onlyWhatIsDeclaredAndDiffersIsWritten() throws Exception {
		GITHUB.has(
				SETTINGS,
				UNTOUCHED.replace("null", "\"max\"")
						.replace(
								"\"mcp_enabled\": true",
								"\"mcp_enabled\": false"
						)
		);

		assertThat(
				reports(
						run(
								true,
								c -> c.withReviewEffort("inherit")
										.withCustomInstructions(true)
						)
				)
		).containsExactly("copilot_code_review.review_effort: FIXED");

		assertThat(GITHUB.writes()).containsExactly(
				"PATCH " + SETTINGS + " {\"review_effort\":\"inherit\"}"
		);
		assertThat(run(false, c -> c.withReviewEffort("inherit")).diffs())
				.isEmpty();
	}

	@Test
	void anEffortGitHubDoesNotOfferIsNotWritten() throws Exception {
		GITHUB.has(
				SETTINGS,
				UNTOUCHED.replace("[\"adaptive\", ", "[")
						.replace(", \"max\"]", "]")
		);

		var entry = run(false, c -> c.withReviewEffort("max"));

		assertThat(entry.diffs()).containsExactly(
				"copilot_code_review.review_effort: want=max unavailable: GitHub offers this repository only lite, balanced"
		);
		assertThat(entry.fixPreview()).isEmpty();
		assertThat(reports(run(true, c -> c.withReviewEffort("max"))))
				.singleElement()
				.asString()
				.contains("UNAVAILABLE");
		assertThat(GITHUB.writes()).isEmpty();
	}

	@Test
	void aRefusedSettingDoesNotCostTheOthers() throws Exception {
		GITHUB.refuse(body -> body.has("severity_filter"));

		assertThat(reports(run(true, RepositoryCopilotCodeReviewTest::all)))
				.hasSize(5)
				.filteredOn(report -> !report.endsWith(": FIXED"))
				.singleElement()
				.asString()
				.startsWith(
						"copilot_code_review.severity_filter: FAILED (HTTP 422"
				)
				.contains("Validation Failed");
	}

	@Test
	void aWriteGitHubIgnoresIsNotFixed() throws Exception {
		GITHUB.ignoreWrites();

		assertThat(reports(run(true, c -> c.withMcp(false)))).containsExactly(
				"copilot_code_review.mcp: FAILED (GitHub accepted the change but did not apply it: it still reports true)"
		);
	}

	@Test
	void aSeverityFilterDriftyDoesNotKnowIsAnOrdinaryDifference()
			throws Exception {
		GITHUB.has(SETTINGS, UNTOUCHED.replace("no_filter", "high_too"));

		assertThat(run(true, c -> c.withMcp(true)).status())
				.isEqualTo(CheckResult.Status.OK);
		UnaryOperator<Drifty.CopilotCodeReview> low = c -> c
				.withSeverityFilter(Drifty.CopilotReviewSeverityFilter.LOW);
		assertThat(run(false, low).diffs()).containsExactly(
				"copilot_code_review.severity_filter: want=low got=high_too"
		);
		assertThat(reports(run(true, low)))
				.containsExactly("copilot_code_review.severity_filter: FIXED");
	}

	@ParameterizedTest
	@ValueSource(ints = { 403, 404 })
	void settingsGitHubRefusesCostThemselvesAlone(int status) throws Exception {
		GITHUB.fail(SETTINGS, status, "{\"message\": \"No Copilot here\"}");

		RefusedRead.staysOnItsSetting(
				wm,
				Drifty.GroupName.COPILOT_CODE_REVIEW,
				declaring(Desired.repository("widget"), c -> c.withMcp(true)),
				"copilot_code_review.mcp",
				"HTTP " + status,
				"No Copilot here"
		);
		assertThat(GITHUB.writes()).isEmpty();
	}

	@ParameterizedTest
	@CsvSource(
			delimiter = '|',
			value = { "500|{\"message\": \"Oops\"}|HTTP 500",
					"200|{}|review_effort" }
	)
	void settingsThatCouldNotBeReadAreAnError(
			int status,
			String body,
			String reason
	) throws Exception {
		GITHUB.fail(SETTINGS, status, body);
		Drifty.Repository widget = Desired.repository("widget");

		CheckResult.Entry entry = check(
				true,
				declaring(widget, c -> c.withMcp(true))
		);

		assertThat(entry.status()).isEqualTo(CheckResult.Status.ERROR);
		// An answer without a required field ends its group, a failed
		// request the entry.
		assertThat(entry.error() + entry.groupErrors()).contains(reason);
		assertThat(GITHUB.writes()).isEmpty();
	}

	/** A value the config cannot declare would vanish from an export. */
	@Test
	void anExportSaysThatItLeavesASeverityFilterOut() throws Exception {
		GITHUB.has(SETTINGS, UNTOUCHED.replace("no_filter", "high_too"));
		FetchFailures failures = FetchFailures.collecting();

		new RepositoryStateReader(client(), failures).fetchState(
				new RepoRef("acme", "widget"),
				ManagedGroups.of(only(Drifty.GroupName.COPILOT_CODE_REVIEW)),
				false,
				Set.of(),
				false,
				OptInReads.ALL
		);

		assertThat(failures.failures()).containsExactly(
				new FetchFailures.Failure(
						"copilot_code_review",
						"drifty does not know the severity filter high_too"
				)
		);
	}

	private static Drifty.CopilotCodeReview all(Drifty.CopilotCodeReview from) {
		return from.withReviewEffort("lite")
				.withSeverityFilter(
						Drifty.CopilotReviewSeverityFilter.LOW_AND_MEDIUM
				)
				.withCustomInstructions(false)
				.withMcp(false)
				.withPublicRepositorySearch(false);
	}

	private static List<String> reports(CheckResult.Entry entry) {
		return entry.fixReports()
				.stream()
				.map(CheckResult.FixReport::message)
				.toList();
	}

	private static CheckResult.Entry run(
			boolean fix,
			UnaryOperator<Drifty.CopilotCodeReview> declare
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
			UnaryOperator<Drifty.CopilotCodeReview> declare
	) {
		return widget
				.withCopilotCodeReview(declare.apply(widget.copilotCodeReview))
				.withManaged(only(Drifty.GroupName.COPILOT_CODE_REVIEW));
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
