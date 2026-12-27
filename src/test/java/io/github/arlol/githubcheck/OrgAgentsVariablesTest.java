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

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.OrgSecretsServer;

/**
 * The variables an organization gives Copilot's cloud agent, through the
 * checker. How they are compared is {@code OrgVariablesDriftGroupTest}'s
 * subject.
 */
class OrgAgentsVariablesTest {

	private static final OrgSecretsServer GITHUB = new OrgSecretsServer();
	private static final String PATH = "agents/variables";
	private static final String GROUP = "org_agents_variables";

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(GITHUB))
			.build();

	@BeforeEach
	void setUp() {
		GITHUB.reset();
		wm.stubFor(any(anyUrl()).willReturn(ok()));
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme"))
						.willReturn(okJson("{\"login\": \"acme\"}"))
		);
		wm.stubFor(get(urlPathEqualTo("/orgs/acme/repos")).willReturn(okJson("""
				[{"id": 1, "name": "widget", "archived": false},
				 {"id": 2, "name": "gadget", "archived": false}]
				""")));
		GITHUB.has(
				PATH + "/REGION",
				"{\"value\": \"us\", \"visibility\": \"private\"}"
		);
	}

	@Test
	void undeclaredSendsNothing() {
		GITHUB.fail("GET " + PATH, 403);

		assertThat(run(true, null).status()).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
	}

	@Test
	void aFixCreatesAndChangesAndConverges() {
		var wanted = Map.of(
				"REGION",
				Desired.orgVariable("eu"),
				"TIER",
				Desired.orgVariable("gold")
						.withVisibility(Drifty.SecretVisibility.SELECTED)
						.withSelectedRepositories(List.of("gadget"))
		);

		assertThat(messages(run(true, wanted))).containsExactlyInAnyOrder(
				GROUP + ".REGION.value: FIXED",
				GROUP + ".TIER: FIXED"
		);

		assertThat(GITHUB.writes()).containsExactlyInAnyOrder(
				"PATCH " + PATH + "/REGION",
				"POST " + PATH
		);
		assertThat(run(false, wanted).diffs()).isEmpty();
	}

	@Test
	void anExtraOneIsReportedAndStays() {
		assertThat(run(false, Map.of()).fixPreview()).isEmpty();
		assertThat(messages(run(true, Map.of()))).containsExactly(
				GROUP + ".REGION: LEFT ALONE (drifty does not delete variables: the value may be written down nowhere else)"
		);
		assertThat(GITHUB.writes()).isEmpty();
	}

	@Test
	void aRefusedReadIsReportedOnTheGroupAlone() {
		GITHUB.fail("GET " + PATH, 403);
		var wanted = Map.of("REGION", Desired.orgVariable("eu"));

		assertThat(run(false, wanted).diffs()).containsExactly(
				GROUP + ": want=[REGION] unavailable: HTTP 403 GET /" + PATH
						+ " on acme: Not for you"
		);
		assertThat(messages(run(true, wanted))).singleElement()
				.asString()
				.startsWith(GROUP + ": UNAVAILABLE (HTTP 403");
		assertThat(GITHUB.writes()).isEmpty();
	}

	private static CheckResult.Entry run(
			boolean fix,
			@Nullable Map<String, Drifty.OrgVariable> variables
	) {
		var client = new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token"
		);
		CheckResult.Entry entry = new OrganizationChecker(
				client,
				fix,
				Map.of(),
				new DriftyState()
		).check(
				"acme",
				Desired.organization()
						.withAgentsVariables(variables)
						.withManaged(
								new Drifty.OrgManaged(
										Drifty.ManageMode.ONLY,
										List.of(
												Drifty.OrgGroupName.ORG_AGENTS_VARIABLES
										)
								)
						),
				client.listOrgRepos("acme").orElseThrow()
		);
		assertThat(entry.error()).isNull();
		return entry;
	}

	private static List<String> messages(CheckResult.Entry entry) {
		return entry.fixReports()
				.stream()
				.map(CheckResult.FixReport::message)
				.toList();
	}

}
