package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.function.UnaryOperator;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;
import io.github.arlol.githubcheck.testsupport.SettingsServer;

/** The two limits of a repository's Actions cache, through the checker. */
class RepositoryActionsCacheTest {

	private static final String RETENTION = "/actions/cache/retention-limit";
	private static final String STORAGE = "/actions/cache/storage-limit";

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
		wm.stubFor(get(urlPathEqualTo("/orgs/acme/repos")).willReturn(okJson("""
				[{"name": "widget", "archived": false, "visibility": "public"}]
				""")));
		wm.stubFor(
				get(urlPathEqualTo("/repos/acme/widget"))
						.willReturn(okJson(PatchResponse.REPOSITORY))
		);
	}

	@Test
	void anUndeclaredCacheSendsNothing() throws Exception {
		assertThat(run(true, c -> c).status()).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
	}

	@Test
	void aLimitThatMatchesIsNoDriftAndTheOtherIsNotRead() throws Exception {
		assertThat(run(true, c -> c.withRetentionDays(7L)).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).containsExactly("GET " + RETENTION);

		assertThat(run(true, c -> c.withMaxSizeGb(10L)).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests())
				.containsExactly("GET " + RETENTION, "GET " + STORAGE);
	}

	@Test
	void aFixWritesBothLimitsAndConverges() throws Exception {
		assertThat(run(false, RepositoryActionsCacheTest::both).diffs())
				.containsExactly(
						"actions_cache.retention_days: want=30 got=7",
						"actions_cache.max_size_gb: want=20 got=10"
				);

		assertThat(reports(run(true, RepositoryActionsCacheTest::both)))
				.containsExactly(
						"actions_cache.retention_days: FIXED",
						"actions_cache.max_size_gb: FIXED"
				);

		assertThat(GITHUB.writes()).containsExactly(
				"PUT " + RETENTION + " {\"max_cache_retention_days\":30}",
				"PUT " + STORAGE + " {\"max_cache_size_gb\":20}"
		);
		assertThat(run(false, RepositoryActionsCacheTest::both).diffs())
				.isEmpty();
	}

	@Test
	void aRefusedLimitDoesNotCostTheOther() throws Exception {
		GITHUB.refuse(body -> body.has("max_cache_retention_days"));

		assertThat(reports(run(true, RepositoryActionsCacheTest::both)))
				.satisfiesExactlyInAnyOrder(
						report -> assertThat(report).startsWith(
								"actions_cache.retention_days: FAILED (HTTP 422"
						),
						report -> assertThat(report)
								.isEqualTo("actions_cache.max_size_gb: FIXED")
				);
	}

	@Test
	void aWriteGitHubIgnoresIsNotFixed() throws Exception {
		GITHUB.ignoreWrites();

		assertThat(
				reports(run(true, c -> c.withMaxSizeGb(20L)))
		).containsExactly(
				"actions_cache.max_size_gb: FAILED (GitHub accepted the change but did not apply it: it still reports 10)"
		);
	}

	/** What GitHub answered the maintainer's own account on 2026-12-25. */
	@Test
	void withoutAPaymentMethodNothingIsWritten() throws Exception {
		String message = "Please ensure your account has a valid payment method on file to access this service.";
		String body = "{\"message\": \"" + message + "\", \"status\": \"402\"}";
		GITHUB.fail(RETENTION, 402, body);
		GITHUB.fail(STORAGE, 402, body);

		CheckResult.Entry entry = run(false, RepositoryActionsCacheTest::both);

		assertThat(entry.diffs()).containsExactly(
				"actions_cache.retention_days: want=30 unavailable: " + message,
				"actions_cache.max_size_gb: want=20 unavailable: " + message
		);
		assertThat(entry.fixPreview()).isEmpty();
		assertThat(reports(run(true, RepositoryActionsCacheTest::both)))
				.allMatch(report -> report.contains("UNAVAILABLE"))
				.hasSize(2);
		assertThat(GITHUB.writes()).isEmpty();
	}

	@Test
	void aTokenThatMayNotReadALimitCostsTheCacheAlone() throws Exception {
		GITHUB.fail(RETENTION, 403, "{\"message\": \"Not for this token\"}");
		Drifty.Repository widget = Desired.repository("widget");

		RefusedRead.staysOnItsSetting(
				wm,
				Drifty.GroupName.ACTIONS_CACHE,
				widget.withActionsCache(both(widget.actionsCache)),
				"actions_cache.max_size_gb",
				"HTTP 403",
				"Not for this token"
		);
		assertThat(GITHUB.writes()).isEmpty();
	}

	@ParameterizedTest
	@CsvSource(
			delimiter = '|',
			value = { "500|{\"message\": \"Oops\"}|HTTP 500",
					"200|{}|max_cache_retention_days" }
	)
	void aLimitThatCouldNotBeReadIsAnError(
			int status,
			String body,
			String reason
	) throws Exception {
		GITHUB.fail(RETENTION, status, body);

		CheckResult.Entry entry = check(true, RepositoryActionsCacheTest::both);

		assertThat(entry.status()).isEqualTo(CheckResult.Status.ERROR);
		// An answer without a required field ends its group, a failed
		// request the entry.
		assertThat(entry.error() + entry.groupErrors()).contains(reason);
		assertThat(GITHUB.writes()).isEmpty();
	}

	private static Drifty.ActionsCache both(Drifty.ActionsCache cache) {
		return cache.withRetentionDays(30L).withMaxSizeGb(20L);
	}

	private static List<String> reports(CheckResult.Entry entry) {
		return entry.fixReports()
				.stream()
				.map(CheckResult.FixReport::message)
				.toList();
	}

	private static CheckResult.Entry run(
			boolean fix,
			UnaryOperator<Drifty.ActionsCache> declare
	) throws Exception {
		CheckResult.Entry entry = check(fix, declare);
		assertThat(entry.error()).isNull();
		return entry;
	}

	private static CheckResult.Entry check(
			boolean fix,
			UnaryOperator<Drifty.ActionsCache> declare
	) throws Exception {
		var client = new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token"
		);
		Drifty.Repository widget = Desired.repository("widget");
		return new RepositoryChecker(client, fix).check(
				"acme",
				client.listOrgRepos("acme").orElseThrow(),
				List.of(
						widget.withActionsCache(
								declare.apply(widget.actionsCache)
						)
								.withManaged(
										new Drifty.Managed(
												Drifty.ManageMode.ONLY,
												List.of(
														Drifty.GroupName.ACTIONS_CACHE
												)
										)
								)
				)
		).getFirst();
	}

}
