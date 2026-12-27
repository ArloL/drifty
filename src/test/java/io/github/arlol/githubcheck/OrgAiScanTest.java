package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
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

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

class OrgAiScanTest {

	private static final String PATH = "/orgs/acme/code-scanning/ai-scan";
	private static final String GROUP = "org_ai_scan.";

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
		has("enabled", "enabled");
	}

	private static void has(String pullRequests, String repositories) {
		wm.stubFor(
				get(urlPathEqualTo(PATH))
						.willReturn(okJson(body(pullRequests, repositories)))
		);
	}

	private static String body(String pullRequests, String repositories) {
		return """
				{"pr_scan": "%s", "repository_scan": "%s"}
				""".formatted(pullRequests, repositories);
	}

	@Test
	void undeclaredSendsNothing() {
		assertThat(run(true, null, null).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(wm.getAllServeEvents()).hasSize(1);
	}

	@Test
	void eachFieldIsComparedAlone() {
		assertThat(run(false, false, null).diffs())
				.containsExactly(GROUP + "pull_requests: want=false got=true");
		assertThat(run(false, null, false).diffs())
				.containsExactly(GROUP + "repositories: want=false got=true");
		assertThat(run(false, true, true).diffs()).isEmpty();
	}

	/** GitHub's description lets it leave the second one out. */
	@Test
	void aFieldGitHubLeavesOutIsNotTakenForOff() {
		wm.stubFor(
				get(urlPathEqualTo(PATH))
						.willReturn(okJson("{\"pr_scan\": \"disabled\"}"))
		);

		assertThat(run(false, false, false).diffs()).containsExactly(
				GROUP + "repositories: want=false unavailable: GitHub's answer does not say whether it is on"
		);
		assertThat(run(true, null, false).fixReports()).singleElement()
				.matches(report -> !report.fixed());
		wm.verify(0, patchRequestedFor(urlPathEqualTo(PATH)));
	}

	@Test
	void aFixSendsTheDriftedFieldAlone() {
		has("enabled", "disabled");
		wm.stubFor(
				patch(urlPathEqualTo(PATH))
						.willReturn(okJson(body("disabled", "disabled")))
		);

		assertThat(run(true, false, false).fixReports()).singleElement()
				.matches(CheckResult.FixReport::fixed);
		wm.verify(
				1,
				patchRequestedFor(urlPathEqualTo(PATH)).withRequestBody(
						equalToJson("{\"pr_scan\": \"disabled\"}")
				)
		);
	}

	@Test
	void aChangeGitHubDoesNotMakeFails() {
		wm.stubFor(
				patch(urlPathEqualTo(PATH))
						.willReturn(okJson(body("enabled", "disabled")))
		);

		assertThat(failures(run(true, false, false))).singleElement()
				.asString()
				.startsWith(GROUP + "pull_requests: FAILED")
				.contains("GitHub accepted the change but did not apply it");
	}

	/** The enterprise forbids one of them, say. */
	@Test
	void aRefusedFieldDoesNotStopTheOther() {
		has("disabled", "disabled");
		wm.stubFor(
				patch(urlPathEqualTo(PATH)).willReturn(
						aResponse().withStatus(422)
								.withBody("{\"message\": \"Not here\"}")
				)
		);
		wm.stubFor(
				patch(urlPathEqualTo(PATH))
						.withRequestBody(
								equalToJson("{\"pr_scan\": \"enabled\"}")
						)
						.willReturn(okJson(body("enabled", "disabled")))
		);

		assertThat(failures(run(true, true, true))).singleElement()
				.asString()
				.startsWith(GROUP + "repositories: FAILED")
				.contains("HTTP 422", "Not here");
	}

	@ParameterizedTest
	@ValueSource(ints = { 403, 404 })
	void aRefusedReadIsReportedOnTheSettingAlone(int status) {
		wm.stubFor(
				get(urlPathEqualTo(PATH)).willReturn(
						aResponse().withStatus(status)
								.withBody("{\"message\": \"Not for you\"}")
				)
		);

		String reason = "unavailable: HTTP " + status
				+ " GET /code-scanning/ai-scan on acme: Not for you";
		assertThat(run(false, false, true).diffs()).containsExactly(
				GROUP + "pull_requests: want=false " + reason,
				GROUP + "repositories: want=true " + reason
		);
		assertThat(failures(run(true, false, true))).hasSize(2);
		wm.verify(0, patchRequestedFor(urlPathEqualTo(PATH)));
	}

	private static CheckResult.Entry run(
			boolean fix,
			@Nullable Boolean pullRequests,
			@Nullable Boolean repositories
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
						.withAiScan(
								new Drifty.AiScan(pullRequests, repositories)
						)
						.withManaged(
								new Drifty.OrgManaged(
										Drifty.ManageMode.ONLY,
										List.of(Drifty.OrgGroupName.ORG_AI_SCAN)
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
