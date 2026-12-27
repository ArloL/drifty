package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;
import io.github.arlol.githubcheck.testsupport.SettingsServer;

class RepositoryAiScanTest {

	private static final String ORG = "orgs/acme/code-scanning/ai-scan";
	private static final String WIDGET = "repos/acme/widget/code-scanning/ai-scan";
	private static final String GROUP = "ai_scan.";

	private static final SettingsServer SERVER = new SettingsServer();

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(SERVER))
			.build();

	@BeforeEach
	void setUp() {
		SERVER.reset();
		SERVER.serve(ORG, scans(true, true), 200, RepositoryAiScanTest::merged);
		SERVER.serve(
				WIDGET,
				scans(false, false),
				200,
				RepositoryAiScanTest::merged
		);
		wm.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(404)));
		wm.stubFor(
				any(urlPathMatching(".*/code-scanning/ai-scan")).willReturn(
						aResponse().withTransformers(SERVER.getName())
				)
		);
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme"))
						.willReturn(okJson("{\"login\": \"acme\"}"))
		);
		wm.stubFor(
				get(urlPathEqualTo("/repos/acme/widget"))
						.willReturn(okJson(PatchResponse.REPOSITORY))
		);
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme/hooks")).willReturn(okJson("[]"))
		);
		for (String path : List.of("/orgs/acme/repos", "/user/repos")) {
			wm.stubFor(get(urlPathEqualTo(path)).willReturn(okJson("""
					[{"id": 1, "name": "widget", "archived": false}]
					""")));
		}
	}

	private static String scans(boolean pullRequests, boolean repository) {
		return "{\"pr_scan\": \"%s\", \"repository_scan\": \"%s\"}"
				.formatted(word(pullRequests), word(repository));
	}

	private static String word(boolean on) {
		return on ? "enabled" : "disabled";
	}

	private static JsonNode merged(JsonNode old, JsonNode body) {
		return ((ObjectNode) old.deepCopy()).setAll((ObjectNode) body);
	}

	@Test
	void undeclaredAsksNothing() throws Exception {
		assertThat(repository(run(true, null, scan(null, null, null))).diffs())
				.isEmpty();
		assertThat(SERVER.requests()).isEmpty();
	}

	/** Only a true depends on the organization. */
	@Test
	void eachFieldIsComparedAlone() throws Exception {
		SERVER.has(WIDGET, """
				{"pr_scan": "enabled", "repository_scan": "enabled",
				 "scheduled_repository_scan": "enabled"}
				""");

		assertThat(diffs(scan(false, null, null)))
				.containsExactly(GROUP + "pull_requests: want=false got=true");
		assertThat(diffs(scan(null, false, null)))
				.containsExactly(GROUP + "repository: want=false got=true");
		assertThat(diffs(scan(null, null, false)))
				.containsExactly(GROUP + "scheduled: want=false got=true");
		assertThat(SERVER.requests()).containsOnly("GET " + WIDGET);
		assertThat(diffs(scan(true, true, true))).isEmpty();
	}

	/** Without a scan of the repository there is no weekly one. */
	@Test
	void aFieldGitHubLeavesOutIsOffOnlyWhereItMustBe() throws Exception {
		assertThat(diffs(scan(null, null, false))).isEmpty();
		SERVER.has(WIDGET, "{\"pr_scan\": \"disabled\"}");

		assertThat(diffs(scan(null, false, false))).containsExactly(
				GROUP + "repository: want=false unavailable: GitHub's answer does not say whether it is on",
				GROUP + "scheduled: want=false unavailable: GitHub's answer does not say whether it is on"
		);
		assertThat(run(true, null, scan(null, false, false))).isNotNull();
		assertThat(SERVER.writes()).isEmpty();
	}

	/**
	 * GitHub refuses it, and what the other switch costs is not drifty's call.
	 */
	@Test
	void theWeeklyScanAloneWaitsForTheScanItRepeats() throws Exception {
		var checked = repository(run(false, null, scan(null, null, true)));

		assertThat(checked.diffs()).containsExactly(
				GROUP + "scheduled: want=true unavailable: GitHub has the scan of the whole repository off, which the weekly one repeats: declare aiScan.repository = true too"
		);
		assertThat(checked.fixPreview()).isEmpty();
		run(true, null, scan(null, null, true));
		assertThat(SERVER.writes()).isEmpty();
	}

	@Test
	void aFixSendsTheDriftedFieldsTogether() throws Exception {
		var result = run(true, null, scan(false, true, true));

		assertThat(result.fixFailures()).isEmpty();
		assertThat(SERVER.writes()).containsExactly(
				"PATCH " + WIDGET
						+ " {\"repository_scan\":\"enabled\",\"scheduled_repository_scan\":\"enabled\"}"
		);
	}

	@Test
	void aRefusedFieldDoesNotStopTheOthers() throws Exception {
		SERVER.refuse(body -> body.has("scheduled_repository_scan"));

		var result = run(true, null, scan(true, true, true));

		assertThat(result.fixFailures()).singleElement()
				.asString()
				.contains(GROUP + "scheduled", "HTTP 422");
		assertThat(diffs(scan(true, true, null))).isEmpty();
	}

	@Test
	void aChangeGitHubDoesNotMakeFails() throws Exception {
		SERVER.ignoreWrites();

		assertThat(run(true, null, scan(true, null, null)).fixFailures())
				.singleElement()
				.asString()
				.contains("did not apply it");
	}

	/** It would otherwise fail again in every run. */
	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void whatTheOrganizationHasOffIsUnavailableAndNotTried(boolean fix)
			throws Exception {
		SERVER.has(ORG, scans(true, false));

		var result = run(fix, null, scan(null, true, true));

		assertThat(repository(result).diffs()).hasSize(2)
				.allSatisfy(
						diff -> assertThat(diff).contains(
								"unavailable",
								"organization acme",
								"aiScan.repositories"
						)
				);
		assertThat(result.fixFailures()).isEmpty();
		assertThat(SERVER.writes()).isEmpty();
	}

	/** The organization is fixed first, so the check may say so too. */
	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void theConfigSwitchesItOnForBoth(boolean fix) throws Exception {
		SERVER.has(ORG, scans(false, false));

		var result = run(
				fix,
				new Drifty.AiScan(true, null),
				scan(true, null, null)
		);

		assertThat(result.fixFailures()).isEmpty();
		if (fix) {
			assertThat(SERVER.writes()).hasSize(2)
					.last()
					.asString()
					.contains(WIDGET);
		} else {
			assertThat(repository(result).diffs()).containsExactly(
					GROUP + "pull_requests: want=true got=false"
			);
		}
	}

	/** What GitHub has counts then, since drifty writes nothing there. */
	@Test
	void anUnmanagedOrganizationCountsAsGitHubHasIt() throws Exception {
		SERVER.has(ORG, scans(false, false));

		var result = check(
				false,
				organization(
						new Drifty.AiScan(true, null),
						Drifty.OrgGroupName.ORG_WEBHOOKS
				),
				scan(true, null, null)
		);

		assertThat(repository(result).diffs()).singleElement()
				.asString()
				.contains("unavailable", "aiScan.pullRequests");
	}

	/** GitHub's own answer decides where the organization's is not seen. */
	@Test
	void anOrganizationThatCannotBeReadLimitsNothing() throws Exception {
		SERVER.fail(ORG, 403, "{\"message\": \"Not for you\"}");

		var result = run(true, null, scan(true, null, null));

		assertThat(result.orgErrorCount()).isZero();
		assertThat(result.fixFailures()).isEmpty();
		assertThat(SERVER.writes()).hasSize(1);
	}

	@ParameterizedTest
	@ValueSource(ints = { 403, 404 })
	void aRefusedReadIsReportedOnTheSettingAlone(int status) throws Exception {
		SERVER.fail(WIDGET, status, "{\"message\": \"Not for you\"}");

		assertThat(diffs(scan(false, null, null))).containsExactly(
				GROUP + "pull_requests: want=false unavailable: HTTP " + status
						+ " GET /code-scanning/ai-scan on acme/widget: Not for you"
		);
		run(true, null, scan(false, null, null));
		assertThat(SERVER.writes()).isEmpty();
	}

	/** An inherited value written down would outlast the organization's. */
	@ParameterizedTest
	@CsvSource(
			nullValues = "-",
			value = { "true, true, -", "false, true, pullRequests = false",
					"true, false, repository = false" }
	)
	void anExportWritesOnlyWhatDiffersFromTheOrganization(
			boolean pullRequests,
			boolean repository,
			@Nullable String written,
			@TempDir Path dir
	) throws Exception {
		SERVER.has(WIDGET, scans(pullRequests, repository));

		String widget = exportedWidget(dir);

		if (written == null) {
			assertThat(widget).doesNotContain("aiScan {");
		} else {
			assertThat(widget).contains("aiScan {", written);
		}
	}

	@Test
	void anExportWritesWhatIsOnWhereTheOrganizationIsNotSeen(@TempDir Path dir)
			throws Exception {
		SERVER.fail(ORG, 403, "{\"message\": \"Not for you\"}");
		SERVER.has(WIDGET, scans(false, true));

		assertThat(exportedWidget(dir)).contains("repository = true")
				.doesNotContain("pullRequests = ");
	}

	@Test
	void anExportNotesARefusedRead(@TempDir Path dir) throws Exception {
		SERVER.fail(WIDGET, 403, "{\"message\": \"Not for you\"}");

		assertThat(exportedWidget(dir)).contains("// ai_scan: ")
				.doesNotContain("aiScan {");
	}

	// ─── Helpers

	private static String exportedWidget(Path dir) throws Exception {
		Path out = dir.resolve("export.pkl");
		ExportRunner.run(
				client(),
				List.of("acme"),
				out,
				Path.of("config/drifty.pkl").toAbsolutePath().toString()
		);
		String exported = Files.readString(out);
		return exported.substring(exported.indexOf("repositories {"));
	}

	private static List<String> diffs(Drifty.RepositoryAiScan scan)
			throws Exception {
		return repository(run(false, null, scan)).diffs();
	}

	private static Drifty.RepositoryAiScan scan(
			@Nullable Boolean pullRequests,
			@Nullable Boolean repository,
			@Nullable Boolean scheduled
	) {
		return new Drifty.RepositoryAiScan(pullRequests, repository, scheduled);
	}

	private static Drifty.Organization organization(
			Drifty.@Nullable AiScan scan,
			Drifty.OrgGroupName group
	) {
		var organization = Desired.organization()
				.withManaged(
						new Drifty.OrgManaged(
								Drifty.ManageMode.ONLY,
								List.of(group)
						)
				);
		return scan == null ? organization : organization.withAiScan(scan);
	}

	private static CheckResult.Entry repository(CheckResult result) {
		assertThat(result.repos()).hasSize(1);
		assertThat(result.repos().getFirst().error()).isNull();
		return result.repos().getFirst();
	}

	private static CheckResult run(
			boolean fix,
			Drifty.@Nullable AiScan organization,
			Drifty.RepositoryAiScan scan
	) throws Exception {
		return check(
				fix,
				organization(organization, Drifty.OrgGroupName.ORG_AI_SCAN),
				scan
		);
	}

	private static CheckResult check(
			boolean fix,
			Drifty.Organization organization,
			Drifty.RepositoryAiScan scan
	) throws Exception {
		var widget = Desired.repository("widget")
				.withAiScan(scan)
				.withManaged(
						new Drifty.Managed(
								Drifty.ManageMode.ONLY,
								List.of(Drifty.GroupName.AI_SCAN)
						)
				);
		var client = client();
		return GitHubCheck
				.check(
						new DriftyConfig(
								Map.of(
										"acme",
										organization.withRepositories(
												List.of(widget)
										)
								),
								Map.of()
						),
						client,
						new OrganizationChecker(
								client,
								fix,
								Map.of(),
								new DriftyState()
						),
						new RepositoryChecker(client, fix)
				);
	}

	private static GitHubClient client() {
		return new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token"
		);
	}

}
