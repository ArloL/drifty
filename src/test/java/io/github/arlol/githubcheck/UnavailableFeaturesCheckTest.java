package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.ImpatientClient;
import io.github.arlol.githubcheck.client.RepositorySummaryResponse;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.GraphQlStub;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

/**
 * Issue #202: a private repository on a Free account cannot have a wiki, secret
 * scanning or code scanning, and a check has to say so rather than fail on code
 * scanning's 403 or report drift no {@code --fix} can clear.
 */
@ExtendWith(LoopbackWireMock.class)
class UnavailableFeaturesCheckTest {

	private static final ObjectMapper MAPPER = new ObjectMapper()
			.setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
			.configure(
					DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
					false
			);

	private static final String CODE_SCANNING_NOT_ENABLED = "Code scanning is not enabled for this repository. Please enable code scanning in the repository settings.";

	private static final String UPGRADE = "Upgrade to GitHub Pro or make this repository public to enable this feature.";

	private static final List<Drifty.GroupName> GROUPS = List.of(
			Drifty.GroupName.REPO_SETTINGS,
			Drifty.GroupName.SECRET_SCANNING,
			Drifty.GroupName.SECRET_SCANNING_PUSH_PROTECTION,
			Drifty.GroupName.CODE_SCANNING_DEFAULT_SETUP
	);

	private RepositoryChecker checker;

	@BeforeEach
	void setUp(WireMockRuntimeInfo wm) {
		checker = new RepositoryChecker(
				ImpatientClient.at(wm.getHttpBaseUrl()),
				false
		);
		stubPlan("ArloL", false);
	}

	/**
	 * The issue's own config — nothing but {@code visibility = "private"} —
	 * against the issue's own repository: no error, and each feature the schema
	 * defaults on is reported with why it cannot be had, with nothing offered
	 * to {@code --fix}.
	 */
	@Test
	void theSchemaDefaultsAreReportedAsUnavailableNotAsDrift()
			throws Exception {
		stubPrivateRepository("ArloL", "stuff", "User", false);

		CheckResult.Entry entry = checkOne("ArloL", "stuff", desired("stuff"));

		assertThat(entry.error()).isNull();
		assertThat(entry.status()).isEqualTo(CheckResult.Status.DRIFT);
		assertThat(entry.diffs()).containsExactlyInAnyOrder(
				"repo_settings.has_wiki: want=true unavailable: GitHub offers this on a private repository only with a paid plan, and ArloL is on GitHub Free",
				"secret_scanning.enabled: want=true unavailable: GitHub offers secret scanning and advanced security on a private repository only to organizations",
				"secret_scanning_push_protection.enabled: want=true unavailable: GitHub offers secret scanning and advanced security on a private repository only to organizations"
		);
		assertThat(entry.fixPreview()).isEmpty();
	}

	@Test
	void aConfigThatWantsThemOffIsOk() throws Exception {
		stubPrivateRepository("ArloL", "stuff", "User", false);

		CheckResult.Entry entry = checkOne(
				"ArloL",
				"stuff",
				desired("stuff").withHasWiki(false)
						.withSecretScanning(false)
						.withSecretScanningPushProtection(false)
		);

		assertThat(entry.error()).isNull();
		assertThat(entry.diffs()).isEmpty();
		assertThat(entry.status()).isEqualTo(CheckResult.Status.OK);
	}

	@Test
	void codeScanningWantedOnCarriesGitHubsReason() throws Exception {
		stubPrivateRepository("ArloL", "stuff", "User", false);

		CheckResult.Entry entry = checkOne(
				"ArloL",
				"stuff",
				desired("stuff").withHasWiki(false)
						.withSecretScanning(false)
						.withSecretScanningPushProtection(false)
						.withCodeScanningDefaultSetup(true)
		);

		assertThat(entry.diffs()).containsExactly(
				"code_scanning_default_setup.enabled: want=true unavailable: "
						+ CODE_SCANNING_NOT_ENABLED
		);
		assertThat(entry.fixPreview()).isEmpty();
	}

	/** GitHub's words tell it from what the repository cannot have. */
	@Test
	void aScope403OnCodeScanningKeepsGitHubsReason() throws Exception {
		stubPrivateRepository("ArloL", "stuff", "User", false);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/ArloL/stuff/code-scanning/default-setup"
						)
				).willReturn(
						aResponse().withStatus(403)
								.withBody(
										"""
												{"message": "Resource not accessible by personal access token"}
												"""
								)
				)
		);

		CheckResult.Entry entry = checkOne(
				"ArloL",
				"stuff",
				desired("stuff").withCodeScanningDefaultSetup(true)
		);

		assertThat(entry.error()).isNull();
		assertThat(entry.status()).isEqualTo(CheckResult.Status.DRIFT);
		assertThat(entry.diffs())
				.filteredOn(diff -> diff.startsWith("code_scanning"))
				.singleElement()
				.asString()
				.contains(
						"unavailable: HTTP 403",
						"Resource not accessible by personal access token"
				);
	}

	/**
	 * Every repository of an account shares one read of its plan, and a
	 * repository that has the wiki it wants — or is public — sends none.
	 */
	@Test
	void thePlanIsReadOncePerAccountAndOnlyWhereItMatters() throws Exception {
		stubPrivateRepository("ArloL", "one", "User", false);
		stubPrivateRepository("ArloL", "two", "User", false);
		stubPrivateRepository("ArloL", "three", "User", true);

		checker.check(
				"ArloL",
				summaries("one", "two", "three"),
				List.of(desired("one"), desired("two"), desired("three"))
		);

		verify(1, getRequestedFor(urlPathMatching(".*/rulesets")));
	}

	@Test
	void aPrivateRepositoryWithItsWikiOnSendsNoPlanRead() throws Exception {
		stubPrivateRepository("ArloL", "stuff", "User", true);

		checkOne("ArloL", "stuff", desired("stuff"));

		verify(0, getRequestedFor(urlPathMatching(".*/rulesets")));
	}

	/** Where nothing says why, the wiki is drift, and something to fix. */
	@Test
	void anUnknownPlanLeavesTheWikiOrdinaryDrift() throws Exception {
		stubPrivateRepository("someone-else", "stuff", "User", false);

		CheckResult.Entry entry = checkOne(
				"someone-else",
				"stuff",
				desired("stuff").withSecretScanning(false)
						.withSecretScanningPushProtection(false)
		);

		assertThat(entry.diffs())
				.containsExactly("repo_settings.has_wiki: want=true got=false");
		assertThat(entry.fixPreview()).containsExactly("repo_settings");
	}

	/**
	 * GitHub refuses the rulesets for other reasons too. Taken for the plan's,
	 * a token without the permission would hide every ruleset and protection.
	 */
	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			403 | Resource not accessible by personal access token
			403 | Resource not accessible by integration
			403 | API rate limit exceeded for user ID 1.
			403 | You have exceeded a secondary rate limit.
			429 | You have exceeded a secondary rate limit.
			404 | Not Found
			""")
	void onlyARefusalOverThePlanMeansFree(int status, String message)
			throws Exception {
		stubPrivateRepository("ArloL", "stuff", "User", false);
		stubProtections(null);
		stubFor(
				get(urlPathEqualTo("/repos/ArloL/stuff/rulesets")).willReturn(
						aResponse().withStatus(status)
								.withBody("{\"message\": \"" + message + "\"}")
				)
		);

		CheckResult.Entry entry = checkOne(
				"ArloL",
				"stuff",
				desired("stuff").withManaged(
						new Drifty.Managed(
								Drifty.ManageMode.ONLY,
								List.of(
										Drifty.GroupName.REPO_SETTINGS,
										Drifty.GroupName.RULESETS,
										Drifty.GroupName.BRANCH_PROTECTION
								)
						)
				)
						.withRulesets(Map.of("main", Desired.ruleset()))
						.withBranchProtections(mainEnforcesAdmins())
		);

		assertThat(entry.error()).isNull();
		assertThat(entry.diffs()).containsExactlyInAnyOrder(
				"repo_settings.has_wiki: want=true got=false",
				"rulesets.main: missing",
				"branch_protection.main: missing"
		);
	}

	/** An organization's plan comes from GET /orgs/{org}, for its owners. */
	@Test
	void aFreeOrganizationsPrivateRepositoryHasNoWiki() throws Exception {
		stubPrivateRepository("acme", "stuff", "Organization", false);
		stubFor(get(urlPathEqualTo("/orgs/acme")).willReturn(okJson("""
				{"login": "acme", "plan": {"name": "free"}}
				""")));

		CheckResult.Entry entry = checkOne(
				"acme",
				"stuff",
				desired("stuff").withSecretScanning(false)
						.withSecretScanningPushProtection(false)
		);

		assertThat(entry.diffs()).containsExactly(
				"repo_settings.has_wiki: want=true unavailable: GitHub offers this on a private repository only with a paid plan, and acme is on GitHub Free"
		);
	}

	/**
	 * Without the plan, which GitHub shows to owners only, its refusal does.
	 */
	@Test
	void anOrganizationThatWithholdsItsPlanIsAskedAnotherWay()
			throws Exception {
		stubPrivateRepository("acme", "stuff", "Organization", false);
		stubFor(get(urlPathEqualTo("/orgs/acme")).willReturn(okJson("""
				{"login": "acme"}
				""")));
		stubPlan("acme", false);

		assertThat(checkOne("acme", "stuff", wantingOnlyRepoSettings()).diffs())
				.singleElement()
				.asString()
				.startsWith("repo_settings.has_wiki: want=true unavailable:");
	}

	/** GitHub answers 200 to the switch and leaves it off (issue #203). */
	@Test
	void autoMergeNeedsAPaidPlanToo() throws Exception {
		stubPrivateRepository("ArloL", "stuff", "User", false);

		assertThat(
				checkOne(
						"ArloL",
						"stuff",
						wantingOnlyRepoSettings().withHasWiki(false)
								.withAllowAutoMerge(true)
				).diffs()
		).singleElement()
				.asString()
				.startsWith(
						"repo_settings.allow_auto_merge: want=true unavailable:"
				);
	}

	/** GitHub refuses them with the same 403 as the classic protections. */
	@Test
	void aFreePlansPrivateRepositoryCanHaveNoRulesets() throws Exception {
		stubPrivateRepository("ArloL", "stuff", "User", false);
		stubProtections(null);
		var managed = new Drifty.Managed(
				Drifty.ManageMode.ONLY,
				List.of(Drifty.GroupName.RULESETS)
		);

		var declared = checkOne(
				"ArloL",
				"stuff",
				desired("stuff").withManaged(managed)
						.withRulesets(Map.of("main", Desired.ruleset()))
		);
		assertThat(declared.diffs()).containsExactly(
				"rulesets.main: want=true unavailable: GitHub offers this on a private repository only with a paid plan, and ArloL is on GitHub Free"
		);
		assertThat(declared.fixPreview()).isEmpty();

		assertThat(
				checkOne(
						"ArloL",
						"stuff",
						desired("stuff").withManaged(managed)
				).status()
		).isEqualTo(CheckResult.Status.OK);
	}

	/** What the plan lacks is no failure, whoever finds out: check or write. */
	@Test
	void aFixCallsItUnavailableNotFailed(WireMockRuntimeInfo wm)
			throws Exception {
		stubPrivateRepository("ArloL", "stuff", "User", false);
		String message = "Your current plan does not support GitHub Pages for this repository.";
		stubFor(
				post(urlPathEqualTo("/repos/ArloL/stuff/pages")).willReturn(
						aResponse().withStatus(422)
								.withBody("{\"message\": \"" + message + "\"}")
				)
		);

		var result = CheckResult.ofRepos(
				new RepositoryChecker(
						new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
						true
				).check(
						"ArloL",
						summaries("stuff"),
						List.of(
								desired("stuff").withPages(Desired.pages())
										.withManaged(
												new Drifty.Managed(
														Drifty.ManageMode.ONLY,
														List.of(
																Drifty.GroupName.REPO_SETTINGS,
																Drifty.GroupName.PAGES
														)
												)
										)
						)
				)
		);

		assertThat(result.repos().getFirst().fixReports())
				.extracting(CheckResult.FixReport::message)
				.satisfiesExactlyInAnyOrder(
						wiki -> assertThat(wiki).startsWith(
								"repo_settings.has_wiki: UNAVAILABLE (GitHub offers this"
						),
						pages -> assertThat(pages)
								.startsWith("pages: UNAVAILABLE (")
								.contains(message)
				);
		assertThat(result.fixFailures()).isEmpty();
		assertThat(result.hasDrift()).isTrue();
	}

	private static Drifty.Repository wantingOnlyRepoSettings() {
		return desired("stuff").withSecretScanning(false)
				.withSecretScanningPushProtection(false);
	}

	@Test
	void anOrganizationOnAPaidPlanCanHaveOne() throws Exception {
		stubPrivateRepository("acme", "stuff", "Organization", false);
		stubFor(get(urlPathEqualTo("/orgs/acme")).willReturn(okJson("""
				{"login": "acme", "plan": {"name": "team"}}
				""")));

		CheckResult.Entry entry = checkOne(
				"acme",
				"stuff",
				desired("stuff").withSecretScanning(false)
						.withSecretScanningPushProtection(false)
		);

		assertThat(entry.diffs())
				.containsExactly("repo_settings.has_wiki: want=true got=false");
	}

	/** A plan read that fails is no plan, not an error for the repository. */
	@Test
	void aFailedPlanReadLeavesTheWikiOrdinaryDrift() throws Exception {
		stubPrivateRepository("acme", "stuff", "Organization", false);
		stubFor(
				get(urlPathEqualTo("/orgs/acme"))
						.willReturn(aResponse().withStatus(500))
		);

		CheckResult.Entry entry = checkOne(
				"acme",
				"stuff",
				desired("stuff").withSecretScanning(false)
						.withSecretScanningPushProtection(false)
		);

		assertThat(entry.error()).isNull();
		assertThat(entry.diffs())
				.containsExactly("repo_settings.has_wiki: want=true got=false");
	}

	// ─── Fixtures
	// ──────────────────────────────────────────────────────────

	private CheckResult.Entry checkOne(
			String owner,
			String name,
			Drifty.Repository desired
	) throws Exception {
		return checker.check(owner, summaries(name), List.of(desired))
				.getFirst();
	}

	private static Drifty.Repository desired(String name) {
		return Desired.repository(name)
				.withVisibility(Drifty.Visibility.PRIVATE)
				.withManaged(
						new Drifty.Managed(Drifty.ManageMode.ONLY, GROUPS)
				);
	}

	private static List<RepositorySummaryResponse> summaries(String... names) {
		return Arrays.stream(names).map(name -> {
			try {
				return MAPPER.readValue(
						"""
								{"name": "%s", "archived": false, "visibility": "private"}
								"""
								.formatted(name),
						RepositorySummaryResponse.class
				);
			} catch (Exception e) {
				throw new IllegalStateException(e);
			}
		}).toList();
	}

	/**
	 * What says whether a personal account is on a paid plan: {@code GET /user}
	 * names the plan only to a token with a scope nobody is asked for.
	 */
	private static void stubPlan(String owner, boolean paid) {
		stubFor(
				get(
						urlPathMatching("/repos/" + owner + "/[^/]+/rulesets")
				).willReturn(
						paid ? okJson("[]")
								: aResponse().withStatus(403).withBody("""
										{"message": "%s", "status": "403"}
										""".formatted(UPGRADE))
				)
		);
	}

	/**
	 * A private repository as a Free account's token sees it: no
	 * {@code security_and_analysis} section, and code scanning's 403.
	 */
	private static void stubPrivateRepository(
			String owner,
			String name,
			String ownerType,
			boolean hasWiki
	) {
		stubFor(
				get(
						urlPathEqualTo("/repos/" + owner + "/" + name)
				).willReturn(okJson("""
						{
						  "id": 1,
						  "name": "%s",
						  "owner": {"login": "%s", "type": "%s"},
						  "private": true,
						  "fork": false,
						  "archived": false,
						  "disabled": false,
						  "is_template": false,
						  "visibility": "private",
						  "default_branch": "main",
						  "has_issues": true,
						  "has_projects": true,
						  "has_wiki": %s,
						  "has_discussions": false,
						  "has_pages": false,
						  "allow_forking": true,
						  "web_commit_signoff_required": false,
						  "allow_squash_merge": true,
						  "allow_merge_commit": true,
						  "allow_rebase_merge": true,
						  "allow_auto_merge": false,
						  "delete_branch_on_merge": false,
						  "allow_update_branch": false,
						  "squash_merge_commit_title": "COMMIT_OR_PR_TITLE",
						  "squash_merge_commit_message": "COMMIT_MESSAGES",
						  "merge_commit_title": "MERGE_MESSAGE",
						  "merge_commit_message": "PR_TITLE"
						}
						""".formatted(name, owner, ownerType, hasWiki)))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/" + owner + "/" + name
										+ "/code-scanning/default-setup"
						)
				).willReturn(
						aResponse().withStatus(403)
								.withHeader("Content-Type", "application/json")
								.withBody(
										"""
												{"message": "%s", "status": "403"}
												"""
												.formatted(
														CODE_SCANNING_NOT_ENABLED
												)
								)
				)
		);
	}

	// ─── Branch protection
	// ──────────────────────────────────────────────────────────

	private static final String MAIN_ENFORCES_ADMINS = """
			{"pattern": "main", "matchingRefs": {"nodes": [{"name": "main"}]},
			 "isAdminEnforced": true}
			""";

	private static final String PROTECTION_REFUSED = """
			{"data": {"rs": null, "bp": null, "co": null, "va": null},
			 "errors": [{"path": ["bp", "branchProtectionRules"],
			             "message": "%s"}]}
			""";

	private static Drifty.Repository protecting(
			Map<String, Drifty.BranchProtection> protections
	) {
		return desired("stuff")
				.withManaged(
						new Drifty.Managed(
								Drifty.ManageMode.ONLY,
								List.of(Drifty.GroupName.BRANCH_PROTECTION)
						)
				)
				.withBranchProtections(protections);
	}

	private static Map<String, Drifty.BranchProtection> mainEnforcesAdmins() {
		return Map
				.of("main", Desired.branchProtection().withEnforceAdmins(true));
	}

	private static void stubProtections(String nodes) {
		stubFor(
				GraphQlStub.answering(
						GraphQlStub.sections(null, nodes, null, true)
				)
		);
	}

	@Test
	void aPaidPlansPrivateRepositoryHasItsProtectionsCompared()
			throws Exception {
		stubPlan("ArloL", true);
		stubPrivateRepository("ArloL", "stuff", "User", true);
		stubProtections(MAIN_ENFORCES_ADMINS);

		assertThat(
				checkOne("ArloL", "stuff", protecting(mainEnforcesAdmins()))
						.diffs()
		).isEmpty();

		var undeclared = checkOne("ArloL", "stuff", protecting(Map.of()));
		assertThat(undeclared.diffs()).containsExactly(
				"branch_protection.main: extra (should not exist)"
		);
		assertThat(undeclared.fixPreview())
				.containsExactly("branch_protection");
	}

	/**
	 * GitHub refuses every write to a protection there, so a declared one is
	 * unavailable and one left over from a paid plan or a public past is not
	 * offered for deletion.
	 */
	@Test
	void aFreePlansPrivateRepositoryCanHaveNoProtection() throws Exception {
		stubPrivateRepository("ArloL", "stuff", "User", true);

		for (String nodes : Arrays.asList(null, MAIN_ENFORCES_ADMINS)) {
			stubProtections(nodes);

			var declared = checkOne(
					"ArloL",
					"stuff",
					protecting(mainEnforcesAdmins())
			);
			assertThat(declared.error()).isNull();
			assertThat(declared.diffs()).containsExactly(
					"branch_protection.main: want=true unavailable: GitHub offers this on a private repository only with a paid plan, and ArloL is on GitHub Free"
			);
			assertThat(declared.fixPreview()).isEmpty();

			assertThat(
					checkOne("ArloL", "stuff", protecting(Map.of())).status()
			).isEqualTo(CheckResult.Status.OK);
		}
	}

	@Test
	void protectionsAFreePlanIsRefusedAreNotAnError() throws Exception {
		stubPrivateRepository("ArloL", "stuff", "User", true);
		stubFor(
				GraphQlStub.answering(PROTECTION_REFUSED.formatted("Forbidden"))
		);

		assertThat(checkOne("ArloL", "stuff", protecting(Map.of())).status())
				.isEqualTo(CheckResult.Status.OK);
	}

	/** With no plan to read, GitHub's own words are what says why. */
	@Test
	void gitHubAskingForAnUpgradeIsNotAnErrorEither() throws Exception {
		stubPrivateRepository("someone-else", "stuff", "User", true);
		stubFor(GraphQlStub.answering(PROTECTION_REFUSED.formatted(UPGRADE)));

		assertThat(
				checkOne(
						"someone-else",
						"stuff",
						protecting(mainEnforcesAdmins())
				).diffs()
		).containsExactly(
				"branch_protection.main: want=true unavailable: " + UPGRADE
		);
	}

	@Test
	void protectionsAPaidPlanRefusesAreAnError() throws Exception {
		stubPlan("ArloL", true);
		stubPrivateRepository("ArloL", "stuff", "User", true);
		stubFor(
				GraphQlStub.answering(PROTECTION_REFUSED.formatted("Forbidden"))
		);

		assertThat(checkOne("ArloL", "stuff", protecting(Map.of())).error())
				.contains("Forbidden");
	}

	@Test
	void noProtectionDeclaredOrFoundSendsNoPlanRead() throws Exception {
		stubPrivateRepository("ArloL", "stuff", "User", true);
		stubFor(
				GraphQlStub.answering(
						GraphQlStub.branches(
								GraphQlStub.sections(null, null, null, true),
								GraphQlStub.branch("main", null)
						)
				)
		);

		assertThat(checkOne("ArloL", "stuff", protecting(Map.of())).status())
				.isEqualTo(CheckResult.Status.OK);

		verify(0, getRequestedFor(urlPathMatching(".*/rulesets")));
	}

	/** GitHub does not enforce the rule there, so who sees it is moot. */
	@Test
	void aWithheldRuleOnAFreePlanIsNotAnError() throws Exception {
		stubPlan("ArloL", false);
		stubPrivateRepository("ArloL", "stuff", "User", true);
		stubFor(
				GraphQlStub.answering(
						GraphQlStub.branches(
								GraphQlStub.sections(null, null, null, true),
								GraphQlStub.branch("main", "main")
						)
				)
		);

		assertThat(checkOne("ArloL", "stuff", protecting(Map.of())).status())
				.isEqualTo(CheckResult.Status.OK);
	}

}
