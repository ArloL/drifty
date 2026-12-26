package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static io.github.arlol.githubcheck.pkl.Drifty.ActionsEnabledRepositories.ALL;
import static io.github.arlol.githubcheck.pkl.Drifty.ActionsEnabledRepositories.NONE;
import static io.github.arlol.githubcheck.pkl.Drifty.ActionsEnabledRepositories.SELECTED;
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
import io.github.arlol.githubcheck.testsupport.RepositorySelectionServer;

/**
 * Where Copilot's cloud agent may work. {@link OrgSelfHostedRunnersTest} covers
 * the rest of what the two groups share.
 */
class OrgCopilotCloudAgentTest {

	private static final String GROUP = "org_copilot_cloud_agent.";

	private static final RepositorySelectionServer GITHUB = new RepositorySelectionServer(
			"/copilot/coding-agent/permissions"
	);

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(GITHUB))
			.build();

	@BeforeEach
	void setUp() {
		GITHUB.reset("all");
		wm.stubFor(any(anyUrl()).willReturn(ok()));
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme"))
						.willReturn(okJson("{\"login\": \"acme\"}"))
		);
		wm.stubFor(get(urlPathEqualTo("/orgs/acme/repos")).willReturn(okJson("""
				[{"id": 1, "name": "one", "archived": false},
				 {"id": 2, "name": "two", "archived": false},
				 {"id": 3, "name": "three", "archived": false}]
				""")));
	}

	@Test
	void undeclaredSendsNothing() {
		assertThat(run(true, null, null).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
	}

	/** It would open every repository to the agent. */
	@Test
	void allIsWrittenOnlyWhereItIsDeclared() {
		GITHUB.reset("selected", "one");

		assertThat(run(true, null, List.of("one", "two")).fixReports())
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.allowed()).containsExactly("[one, two]");

		assertThat(run(true, ALL, null).fixReports())
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.allowed()).containsExactly("[one, two]", "all");
	}

	@Test
	void theAgentIsTurnedOffInOneRequest() {
		assertThat(run(false, NONE, null).diffs()).containsExactly(
				GROUP + "enabled_repositories: want=none got=all"
		);
		assertThat(run(true, NONE, null).fixReports())
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.allowed()).containsExactly("none");
	}

	@Test
	void theListFollowsTheSwitchAtOnce() {
		GITHUB.reset("none", "three");

		assertThat(run(true, SELECTED, List.of("one")).fixReports()).hasSize(2)
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.allowed()).containsExactly("[three]", "[one]");
		assertThat(run(false, SELECTED, List.of("one")).diffs()).isEmpty();
	}

	/** The list from before could hold a repository nobody declared. */
	@Test
	void theAgentIsTurnedOffAgainWhereTheListFails() {
		GITHUB.reset("none", "three");
		GITHUB.refuseLists();

		assertThat(failures(run(true, SELECTED, List.of("one")))).hasSize(2)
				.allMatch(message -> message.contains("set back to \"none\""));
		assertThat(GITHUB.mode()).isEqualTo("none");
	}

	@ParameterizedTest
	@ValueSource(ints = { 403, 404 })
	void aRefusedReadIsReportedOnTheSettingAlone(int status) {
		GITHUB.refuseReads(status);

		assertThat(run(false, SELECTED, List.of("one")).diffs()).hasSize(2)
				.allMatch(
						diff -> diff.endsWith(
								"unavailable: HTTP " + status
										+ " GET /copilot/coding-agent/permissions on acme: Not for you"
						)
				);
		assertThat(failures(run(true, NONE, null))).hasSize(1);
		assertThat(GITHUB.allowed()).isEmpty();
	}

	@Test
	void aModeDriftyDoesNotKnowIsAnErrorOfTheGroupAlone() {
		GITHUB.reset("private");

		CheckResult.Entry entry = run(true, NONE, null);

		assertThat(entry.status()).isEqualTo(CheckResult.Status.ERROR);
		assertThat(entry.groupErrors()).singleElement()
				.asString()
				.startsWith(
						"org_copilot_cloud_agent: ERROR (drifty cannot read GitHub's answer to GET /orgs/acme/copilot/coding-agent/permissions: "
				)
				.contains("\"private\"");
		assertThat(GITHUB.mode()).isEqualTo("private");
	}

	// ─── Fixtures ────────────────────────────────────────────────────────

	private static CheckResult.Entry run(
			boolean fix,
			Drifty.@Nullable ActionsEnabledRepositories enabled,
			@Nullable List<String> selected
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
						.withCopilotCloudAgent(
								new Drifty.CopilotCloudAgent(enabled, selected)
						)
						.withManaged(
								new Drifty.OrgManaged(
										Drifty.ManageMode.ONLY,
										List.of(
												Drifty.OrgGroupName.ORG_COPILOT_CLOUD_AGENT
										)
								)
						),
				client.listOrgRepos("acme").orElseThrow()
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
