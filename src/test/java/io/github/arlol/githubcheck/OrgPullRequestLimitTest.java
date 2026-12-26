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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.SettingsServer;

/** {@link RepositoryPullRequestLimitTest} for an organization. */
class OrgPullRequestLimitTest {

	private static final String CAP = "/orgs/acme/interaction-limits/pulls/creation-cap";
	private static final String GROUP = "org_pull_request_limit.";

	private static final SettingsServer GITHUB = new SettingsServer();

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(GITHUB))
			.build();

	/** What a new organization on the Free plan answered on 2026-12-26. */
	@BeforeEach
	void setUp() {
		GITHUB.reset();
		GITHUB.serve(CAP, """
				{"enabled": false, "max_open_pull_requests": 1,
				 "include_drafts": false}
				""", 200, (cap, body) -> {
			ObjectNode patched = cap.deepCopy();
			return patched.setAll((ObjectNode) body);
		});
		wm.stubFor(any(anyUrl()).willReturn(ok()));
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme"))
						.willReturn(okJson("{\"login\": \"acme\"}"))
		);
	}

	@Test
	void undeclaredSendsNothing() {
		assertThat(run(true, null, null, null).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
	}

	@Test
	void aFixSetsTheLimitAndConverges() {
		assertThat(run(false, true, 5L, null).diffs()).containsExactly(
				GROUP + "enabled: want=true got=false",
				GROUP + "max_open_pull_requests: want=5 got=1"
		);

		assertThat(run(true, true, 5L, null).fixReports()).hasSize(2)
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.writes()).containsExactly(
				"PATCH " + CAP
						+ " {\"enabled\":true,\"max_open_pull_requests\":5,\"include_drafts\":false}"
		);
		assertThat(run(false, true, 5L, false).diffs()).isEmpty();
	}

	@Test
	void whatIsNotDeclaredGoesBackAsGitHubHasIt() {
		GITHUB.has(CAP, """
				{"enabled": true, "max_open_pull_requests": 7,
				 "include_drafts": false}
				""");

		run(true, null, null, true);

		assertThat(GITHUB.writes()).containsExactly(
				"PATCH " + CAP
						+ " {\"enabled\":true,\"max_open_pull_requests\":7,\"include_drafts\":true}"
		);
	}

	/** {@code enabled} on its own would allow one pull request. */
	@Test
	void aRefusedLimitIsNotTakenApart() {
		GITHUB.refuse(body -> body.path("max_open_pull_requests").asInt() == 5);

		assertThat(run(true, true, 5L, null).fixReports()).hasSize(2)
				.noneMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.writes()).hasSize(1);
	}

	@ParameterizedTest
	@ValueSource(ints = { 403, 404, 405 })
	void aRefusedReadIsReportedAndNothingSent(int status) {
		GITHUB.fail(CAP, status, "{\"message\": \"No\"}");

		assertThat(run(false, false, null, null).diffs()).containsExactly(
				GROUP + "enabled: want=false unavailable: HTTP " + status
						+ " GET /interaction-limits/pulls/creation-cap on acme: No"
		);
		assertThat(run(true, true, 5L, true).fixReports()).hasSize(3);
		assertThat(GITHUB.writes()).isEmpty();
	}

	private static CheckResult.Entry run(
			boolean fix,
			@Nullable Boolean enabled,
			@Nullable Long max,
			@Nullable Boolean drafts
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
						.withPullRequestLimit(
								new Drifty.PullRequestCap(enabled, max, drafts)
						)
						.withManaged(
								new Drifty.OrgManaged(
										Drifty.ManageMode.ONLY,
										List.of(
												Drifty.OrgGroupName.ORG_PULL_REQUEST_LIMIT
										)
								)
						),
				List.of()
		);
		assertThat(entry.error()).isNull();
		return entry;
	}

}
