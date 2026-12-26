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

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.SettingsServer;

/** {@link RepositoryActionsCacheTest} for what an organization allows. */
class OrgActionsCacheLimitsTest {

	private static final String RETENTION = "/organizations/acme/actions/cache/retention-limit";
	private static final String STORAGE = "/organizations/acme/actions/cache/storage-limit";
	private static final String GROUP = "org_actions_cache_limits.";

	private static final SettingsServer GITHUB = new SettingsServer();

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(GITHUB))
			.build();

	@BeforeEach
	void setUp() {
		GITHUB.reset();
		GITHUB.serve(
				RETENTION,
				"{\"max_cache_retention_days\": 7}",
				204,
				(_, body) -> body
		);
		GITHUB.serve(
				STORAGE,
				"{\"max_cache_size_gb\": 10}",
				204,
				(_, body) -> body
		);
		wm.stubFor(any(anyUrl()).willReturn(ok()));
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme"))
						.willReturn(okJson("{\"login\": \"acme\"}"))
		);
	}

	@Test
	void eachLimitIsReadOnlyWhereDeclared() {
		assertThat(run(true, null, null).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();

		assertThat(run(true, 7L, null).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(run(true, null, 10L).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests())
				.containsExactly("GET " + RETENTION, "GET " + STORAGE);
	}

	@Test
	void aFixWritesBothLimitsAndConverges() {
		assertThat(run(false, 30L, 20L).diffs()).containsExactly(
				GROUP + "max_retention_days: want=30 got=7",
				GROUP + "max_size_gb: want=20 got=10"
		);
		assertThat(run(true, 30L, 20L).fixReports()).hasSize(2)
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.writes()).containsExactly(
				"PUT " + RETENTION + " {\"max_cache_retention_days\":30}",
				"PUT " + STORAGE + " {\"max_cache_size_gb\":20}"
		);
		assertThat(run(false, 30L, 20L).diffs()).isEmpty();
	}

	/** An enterprise's lower maximum, say. */
	@Test
	void aRefusedLimitDoesNotCostTheOther() {
		GITHUB.refuse(body -> body.has("max_cache_retention_days"));

		assertThat(messages(run(true, 30L, 20L))).containsExactlyInAnyOrder(
				GROUP + "max_retention_days: FAILED (HTTP 422 updating /actions/cache/retention-limit on acme: {\"message\": \"Validation Failed\"})",
				GROUP + "max_size_gb: FIXED"
		);
	}

	@Test
	void aWriteGitHubIgnoresIsNotFixed() {
		GITHUB.ignoreWrites();

		assertThat(messages(run(true, null, 20L))).singleElement()
				.asString()
				.contains("FAILED (GitHub accepted the change but did not");
	}

	/**
	 * GitHub answered 404 to the Free plan on 2026-12-26, and answers 402 for a
	 * repository whose owner has no payment method.
	 */
	@ParameterizedTest
	@ValueSource(ints = { 402, 403, 404 })
	void aRefusedReadIsReportedOnTheLimitAlone(int status) {
		GITHUB.fail(RETENTION, status, "{\"message\": \"Not Found\"}");

		assertThat(run(false, 30L, 10L).diffs()).containsExactly(
				GROUP + "max_retention_days: want=30 unavailable: HTTP "
						+ status
						+ " GET /actions/cache/retention-limit on acme: Not Found"
		);
		assertThat(messages(run(true, 30L, 10L))).hasSize(1);
		assertThat(GITHUB.writes()).isEmpty();
	}

	private static CheckResult.Entry run(
			boolean fix,
			@Nullable Long days,
			@Nullable Long size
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
						.withActionsCacheLimits(
								new Drifty.ActionsCacheLimits(days, size)
						)
						.withManaged(
								new Drifty.OrgManaged(
										Drifty.ManageMode.ONLY,
										List.of(
												Drifty.OrgGroupName.ORG_ACTIONS_CACHE_LIMITS
										)
								)
						),
				List.of()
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
