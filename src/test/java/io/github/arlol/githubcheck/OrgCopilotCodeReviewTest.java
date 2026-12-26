package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.noContent;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.stubbing.Scenario;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

class OrgCopilotCodeReviewTest {

	private static final String POLICY = "/orgs/acme/copilot/policies/code-review";
	private static final String ENABLED = "org_copilot_code_review.enabled";

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options())
			.build();

	@BeforeEach
	void setUp() {
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme"))
						.willReturn(okJson("{\"login\": \"acme\"}"))
		);
		wm.stubFor(put(urlPathEqualTo(POLICY)).willReturn(noContent()));
	}

	/** @param configured as JSON, so quoted or {@code null} */
	private static String policy(
			String configured,
			String effective,
			boolean editable
	) {
		return """
				{"configured_state": %s, "effective_state": "%s",
				 "editable": %s, "managed_by": "%s"}
				""".formatted(
				configured,
				effective,
				editable,
				editable ? "organization" : "enterprise"
		);
	}

	private static void has(String body) {
		wm.stubFor(get(urlPathEqualTo(POLICY)).willReturn(okJson(body)));
	}

	/** What the check reads, and what GitHub has after the write. */
	private static void has(String before, String after) {
		wm.stubFor(
				get(urlPathEqualTo(POLICY)).inScenario("write")
						.whenScenarioStateIs(Scenario.STARTED)
						.willReturn(okJson(before))
		);
		wm.stubFor(
				get(urlPathEqualTo(POLICY)).inScenario("write")
						.whenScenarioStateIs("written")
						.willReturn(okJson(after))
		);
		wm.stubFor(
				put(urlPathEqualTo(POLICY)).inScenario("write")
						.willReturn(noContent())
						.willSetStateTo("written")
		);
	}

	@Test
	void undeclaredSendsNothing() {
		assertThat(run(true, null).status()).isEqualTo(CheckResult.Status.OK);
		assertThat(wm.getAllServeEvents()).hasSize(1);
	}

	@Test
	void whatTheOrganizationSetIsCompared() {
		has(policy("\"disabled\"", "disabled", true));

		assertThat(run(false, false).diffs()).isEmpty();
		assertThat(run(false, true).diffs())
				.containsExactly(ENABLED + ": want=true got=false");
	}

	/**
	 * GitHub may change its default; a declared value is to be written down.
	 */
	@Test
	void aDefaultNobodySetIsNotTheDeclaredValue() {
		has(
				policy("null", "enabled", true),
				policy("\"enabled\"", "enabled", true)
		);

		assertThat(run(false, true).diffs())
				.containsExactly(ENABLED + ": want=true got=not set, so true");
		assertThat(run(true, true).fixReports()).singleElement()
				.matches(CheckResult.FixReport::fixed);
		wm.verify(
				1,
				putRequestedFor(urlPathEqualTo(POLICY)).withRequestBody(
						equalToJson("{\"state\": \"enabled\"}")
				)
		);
	}

	@Test
	void aValueSomethingElseOverridesIsNotInPlace() {
		has(policy("\"disabled\"", "enabled", true));

		assertThat(failures(run(true, false))).singleElement()
				.asString()
				.contains(
						"GitHub accepted the change but did not apply it: it still reports false, but true applies"
				);
	}

	@Test
	void whatTheEnterpriseDecidesIsReportedAndNeverWritten() {
		has(policy("\"disabled\"", "enabled", false));

		assertThat(run(true, true).diffs()).isEmpty();
		CheckResult.Entry entry = run(true, false);
		assertThat(entry.diffs()).containsExactly(
				ENABLED + ": want=false unavailable: GitHub has true, and the organization cannot change it (managed by the enterprise)"
		);
		assertThat(failures(entry)).hasSize(1);
		wm.verify(0, putRequestedFor(urlPathEqualTo(POLICY)));
	}

	/** Without a word on who may edit it, nothing is written. */
	@Test
	void anAnswerThatLeavesFieldsOutIsNotWrittenOver() {
		has("{}");

		assertThat(run(true, false).diffs()).containsExactly(
				ENABLED + ": want=false unavailable: GitHub has null, and the organization cannot change it"
		);
		wm.verify(0, putRequestedFor(urlPathEqualTo(POLICY)));
	}

	@Test
	void aRefusedWriteFailsWithGitHubsReason() {
		has(policy("\"disabled\"", "disabled", true));
		wm.stubFor(
				put(urlPathEqualTo(POLICY)).willReturn(
						aResponse().withStatus(409)
								.withBody(
										"{\"code\": \"POLICY_MANAGED_BY_ENTERPRISE\"}"
								)
				)
		);

		assertThat(failures(run(true, true))).singleElement()
				.asString()
				.contains("HTTP 409", "POLICY_MANAGED_BY_ENTERPRISE");
	}

	@ParameterizedTest
	@ValueSource(ints = { 403, 404 })
	void aRefusedReadIsReportedOnTheSettingAlone(int status) {
		wm.stubFor(
				get(urlPathEqualTo(POLICY)).willReturn(
						aResponse().withStatus(status)
								.withBody("{\"message\": \"Not for you\"}")
				)
		);

		CheckResult.Entry entry = run(true, false);

		assertThat(entry.diffs()).containsExactly(
				ENABLED + ": want=false unavailable: HTTP " + status
						+ " GET /copilot/policies/code-review on acme: Not for you"
		);
		assertThat(failures(entry)).hasSize(1);
		wm.verify(0, putRequestedFor(urlPathEqualTo(POLICY)));
	}

	private static CheckResult.Entry run(
			boolean fix,
			@Nullable Boolean enabled
	) {
		CheckResult.Entry entry = new OrganizationChecker(
				new GitHubClient(
						wm.getRuntimeInfo().getHttpBaseUrl(),
						"test-token"
				),
				fix,
				Map.of(),
				new DriftyState()
		).check(
				"acme",
				Desired.organization()
						.withCopilotCodeReview(
								new Drifty.OrgCopilotCodeReview(enabled)
						)
						.withManaged(
								new Drifty.OrgManaged(
										Drifty.ManageMode.ONLY,
										List.of(
												Drifty.OrgGroupName.ORG_COPILOT_CODE_REVIEW
										)
								)
						),
				List.of()
		);
		assertThat(entry.error()).isNull();
		return entry;
	}

	private static List<String> failures(CheckResult.Entry entry) {
		return entry.fixReports()
				.stream()
				.filter(report -> !report.fixed())
				.map(CheckResult.FixReport::message)
				.toList();
	}

}
