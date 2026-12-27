package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.fasterxml.jackson.databind.JsonNode;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;
import io.github.arlol.githubcheck.testsupport.SettingsServer;

/** The variables of Copilot's cloud agent, through the checker. */
class RepositoryAgentsVariablesTest {

	private static final String VARIABLES = "/agents/variables";
	private static final String LIST = VARIABLES + "?per_page=100";

	private static final SettingsServer GITHUB = new SettingsServer();

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(GITHUB))
			.build();

	@BeforeEach
	void setUp() {
		GITHUB.reset();
		GITHUB.serve(LIST, list(""), 405, (old, _) -> old);
		GITHUB.serve(VARIABLES, "{}", 201, (_, body) -> stored(body));
		GITHUB.serve(
				VARIABLES + "/Region",
				"{}",
				204,
				(_, body) -> stored(body)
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

	@Test
	void undeclaredVariablesSendNothing() throws Exception {
		var entry = check(
				true,
				Desired.repository("widget").withManaged(only())
		);

		assertThat(entry.status()).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
	}

	@Test
	void aMissingVariableIsCreatedAndConverges() throws Exception {
		assertThat(run(false, Map.of("Region", "eu")).diffs())
				.containsExactly("agents_variables.Region: missing");

		assertThat(reports(run(true, Map.of("Region", "eu"))))
				.containsExactly("agents_variables.Region: FIXED");

		assertThat(GITHUB.writes()).containsExactly(
				"POST " + VARIABLES + " {\"name\":\"Region\",\"value\":\"eu\"}"
		);
		assertThat(run(false, Map.of("Region", "eu")).diffs()).isEmpty();
	}

	@Test
	void anotherValueIsOverwrittenAndConverges() throws Exception {
		GITHUB.has(LIST, list(variable("REGION", "us")));

		assertThat(run(false, Map.of("Region", "eu")).diffs())
				.containsExactly("agents_variables.Region: want=eu got=us");
		assertThat(reports(run(true, Map.of("Region", "eu"))))
				.containsExactly("agents_variables.Region: FIXED");

		assertThat(GITHUB.writes()).containsExactly(
				"PATCH " + VARIABLES
						+ "/Region {\"name\":\"Region\",\"value\":\"eu\"}"
		);
		assertThat(run(false, Map.of("Region", "eu")).diffs()).isEmpty();
	}

	/** Its value is nowhere else. */
	@Test
	void anExtraVariableIsReportedAndStays() throws Exception {
		GITHUB.has(LIST, list(variable("OLD", "1")));

		var entry = run(true, Map.of());

		assertThat(reports(entry)).containsExactly(
				"agents_variables.OLD: LEFT ALONE (drifty does not delete variables: the value may be written down nowhere else)"
		);
		assertThat(GITHUB.writes()).isEmpty();
		assertThat(run(false, Map.of()).fixPreview()).isEmpty();
	}

	@Test
	void aTokenThatMayNotReadThemCostsThemAlone() throws Exception {
		GITHUB.fail(LIST, 403, "{\"message\": \"Not for this token\"}");

		RefusedRead.staysOnItsSetting(
				wm,
				Drifty.GroupName.AGENTS_VARIABLES,
				declare(Map.of("Region", "eu")),
				"agents_variables: want=[Region]",
				"HTTP 403 for Agents variables on acme/widget",
				"Not for this token"
		);
		assertThat(GITHUB.writes()).isEmpty();
	}

	/** What GitHub answers without a Copilot plan is not documented. */
	@Test
	void aRefusedVariableIsFailedWithGitHubsReason() throws Exception {
		GITHUB.refuse(_ -> true);

		assertThat(reports(run(true, Map.of("Region", "eu")))).singleElement()
				.asString()
				.startsWith("agents_variables.Region: FAILED (HTTP 422")
				.contains("Validation Failed");
	}

	/** GitHub keeps the name in upper case. */
	private static JsonNode stored(JsonNode body) {
		GITHUB.has(LIST, list(variable("REGION", body.path("value").asText())));
		return body;
	}

	private static String list(String variables) {
		return "{\"variables\": [" + variables + "]}";
	}

	private static String variable(String name, String value) {
		return """
				{"name": "%s", "value": "%s",
				 "created_at": "2024-01-01T00:00:00Z",
				 "updated_at": "2024-01-01T00:00:00Z"}
				""".formatted(name, value);
	}

	private static Drifty.Managed only() {
		return new Drifty.Managed(
				Drifty.ManageMode.ONLY,
				List.of(Drifty.GroupName.AGENTS_VARIABLES)
		);
	}

	private static Drifty.Repository declare(Map<String, String> variables) {
		return Desired.repository("widget")
				.withAgentsVariables(variables)
				.withManaged(only());
	}

	private static List<String> reports(CheckResult.Entry entry) {
		return entry.fixReports()
				.stream()
				.map(CheckResult.FixReport::message)
				.toList();
	}

	/** One run over this group alone. */
	private static CheckResult.Entry run(
			boolean fix,
			Map<String, String> variables
	) throws Exception {
		CheckResult.Entry entry = check(fix, declare(variables));
		assertThat(entry.error()).isNull();
		return entry;
	}

	private static CheckResult.Entry check(
			boolean fix,
			Drifty.Repository desired
	) throws Exception {
		var client = new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token"
		);
		List<CheckResult.Entry> entries = new RepositoryChecker(client, fix)
				.check(
						"acme",
						client.listOrgRepos("acme").orElseThrow(),
						List.of(desired)
				);
		assertThat(entries).hasSize(1);
		return entries.getFirst();
	}

}
