package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.noContent;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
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
	private static final String SETTINGS = "/orgs/acme/copilot/code-review/settings";
	private static final String EFFORT = "org_copilot_code_review.default_review_effort";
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

	@Test
	void aStateDriftyDoesNotKnowIsAnErrorOfTheGroupAlone() {
		has(policy("\"on_request\"", "enabled", true));

		CheckResult.Entry entry = run(true, false);

		assertThat(entry.status()).isEqualTo(CheckResult.Status.ERROR);
		assertThat(entry.groupErrors()).singleElement()
				.asString()
				.startsWith(
						"org_copilot_code_review: ERROR (drifty cannot read GitHub's answer to GET /orgs/acme/copilot/policies/code-review: "
				)
				.contains("\"on_request\"");
		wm.verify(0, putRequestedFor(urlPathEqualTo(POLICY)));
	}

	// ─── The effort ──────────────────────────────────────────────────────

	/** @param configured as JSON, so quoted or {@code null} */
	private static String effort(
			String configured,
			String effective,
			boolean editable
	) {
		return """
				{"default_review_effort": {
				   "configured": %s, "effective": "%s",
				   "github_default": "balanced",
				   "editable": %s, "managed_by": "%s"},
				 "available_review_efforts": ["lite", "balanced"]}
				""".formatted(
				configured,
				effective,
				editable,
				editable ? "organization" : "enterprise"
		);
	}

	private static void hasEffort(String body) {
		wm.stubFor(get(urlPathEqualTo(SETTINGS)).willReturn(okJson(body)));
	}

	private static void answersPatch(String body) {
		wm.stubFor(patch(urlPathEqualTo(SETTINGS)).willReturn(okJson(body)));
	}

	@Test
	void eachFieldIsReadAlone() {
		hasEffort(effort("\"lite\"", "lite", true));

		assertThat(run(false, null, "lite").diffs()).isEmpty();
		assertThat(wm.getAllServeEvents()).hasSize(2);
		assertThat(run(false, null, "balanced").diffs())
				.containsExactly(EFFORT + ": want=balanced got=lite");
	}

	@Test
	void aFixSendsTheEffort() {
		hasEffort(effort("null", "balanced", true));
		answersPatch(effort("\"lite\"", "lite", true));

		assertThat(run(false, null, "lite").diffs())
				.containsExactly(EFFORT + ": want=lite got=inherit");
		assertThat(run(true, null, "lite").fixReports()).singleElement()
				.matches(CheckResult.FixReport::fixed);
		wm.verify(
				1,
				patchRequestedFor(urlPathEqualTo(SETTINGS)).withRequestBody(
						equalToJson("{\"default_review_effort\": \"lite\"}")
				)
		);
	}

	@Test
	void inheritTakesTheOrganizationsOwnAway() {
		hasEffort(effort("\"lite\"", "lite", true));
		answersPatch(effort("null", "balanced", true));

		assertThat(run(true, null, "inherit").fixReports()).singleElement()
				.matches(CheckResult.FixReport::fixed);

		answersPatch(effort("\"lite\"", "lite", true));
		assertThat(failures(run(true, null, "inherit"))).singleElement()
				.asString()
				.contains("GitHub accepted the change but did not apply it");
	}

	@Test
	void anEffortGitHubDoesNotOfferIsNotSent() {
		hasEffort(effort("\"lite\"", "lite", true));

		assertThat(run(true, null, "max").diffs()).containsExactly(
				EFFORT + ": want=max unavailable: GitHub offers this organization only lite, balanced"
		);
		wm.verify(0, patchRequestedFor(urlPathEqualTo(SETTINGS)));
	}

	@Test
	void anEffortTheEnterpriseDecidesIsReportedAndNeverSent() {
		hasEffort(effort("null", "balanced", false));

		assertThat(run(true, null, "balanced").diffs()).isEmpty();
		assertThat(run(true, null, "inherit").diffs()).isEmpty();
		assertThat(run(true, null, "lite").diffs()).containsExactly(
				EFFORT + ": want=lite unavailable: GitHub has balanced, and the organization cannot change it (managed by the enterprise)"
		);
		wm.verify(0, patchRequestedFor(urlPathEqualTo(SETTINGS)));
	}

	@Test
	void anEffortGitHubDoesNotStateIsNotWrittenOver() {
		hasEffort("{}");

		assertThat(run(true, null, "lite").diffs()).containsExactly(
				EFFORT + ": want=lite unavailable: GitHub has null, and the organization cannot change it"
		);
	}

	/** Either may be closed to a caller who gets the other. */
	@Test
	void aRefusedReadOfOneLeavesTheOther() {
		has(policy("\"enabled\"", "enabled", true));
		wm.stubFor(
				get(urlPathEqualTo(SETTINGS)).willReturn(
						aResponse().withStatus(404)
								.withBody("{\"message\": \"Not Found\"}")
				)
		);

		assertThat(run(false, false, "lite").diffs()).containsExactly(
				ENABLED + ": want=false got=true",
				EFFORT + ": want=lite unavailable: HTTP 404 GET /copilot/code-review/settings on acme: Not Found"
		);
	}

	private static CheckResult.Entry run(
			boolean fix,
			@Nullable Boolean enabled
	) {
		return run(fix, enabled, null);
	}

	private static CheckResult.Entry run(
			boolean fix,
			@Nullable Boolean enabled,
			@Nullable String effort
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
								new Drifty.OrgCopilotCodeReview(enabled, effort)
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
