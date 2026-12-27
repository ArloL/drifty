package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.GraphQlStub;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;

/**
 * Covers {@link RepositoryChecker#check}, and in particular which account each
 * repository is looked up under. {@code drifty.pkl} nests repositories under
 * the organization or user that owns them and SPEC.md calls that the targeting
 * mechanism, so a config naming two accounts has to reach both.
 */
@ExtendWith(LoopbackWireMock.class)
class RepositoryCheckerCheckTest {

	private GitHubClient client;
	private RepositoryChecker checker;

	@BeforeEach
	void setUp(WireMockRuntimeInfo wm) {
		client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		checker = new RepositoryChecker(client, false);
		stubFor(GraphQlStub.atDefaults());
	}

	@Test
	void checksEachRepositoryUnderTheOwnerItsConfigDeclares() throws Exception {
		stubOwner("alpha", "one");
		stubOwner("beta", "two");
		stubRepoSubResources();

		List<CheckResult.Entry> results = new ArrayList<>();
		results.addAll(check("alpha", entry("one")));
		results.addAll(check("beta", entry("two")));

		// Found under its own owner, so neither MISSING (declared but not
		// found there) nor UNKNOWN (found but not declared).
		assertThat(results)
				.extracting(CheckResult.Entry::name, CheckResult.Entry::status)
				.containsExactlyInAnyOrder(
						tuple("one", CheckResult.Status.DRIFT),
						tuple("two", CheckResult.Status.DRIFT)
				);
		// The details of each repository are read under its own owner.
		verify(1, getRequestedFor(urlPathEqualTo("/repos/alpha/one")));
		verify(1, getRequestedFor(urlPathEqualTo("/repos/beta/two")));
	}

	/**
	 * Repository names are only unique within an owner, so two owners may both
	 * have one of the same name and each must be checked against its own config
	 * entry rather than collapsing into one.
	 */
	@Test
	void tellsApartSameNamedRepositoriesUnderDifferentOwners()
			throws Exception {
		stubOwner("alpha", "shared");
		stubOwner("beta", "shared");
		stubRepoSubResources();

		List<CheckResult.Entry> results = new ArrayList<>();
		results.addAll(check("alpha", entry("shared")));
		results.addAll(check("beta", entry("shared")));

		CheckResult result = CheckResult.ofRepos(results);
		assertThat(result.repos()).hasSize(2);
		assertThat(result.missingCount()).isZero();
		assertThat(result.unknownCount()).isZero();
		verify(1, getRequestedFor(urlPathEqualTo("/repos/alpha/shared")));
		verify(1, getRequestedFor(urlPathEqualTo("/repos/beta/shared")));
	}

	/** Declared under this owner but not listed there. */
	@Test
	void reportsADeclaredRepositoryGitHubDoesNotListAsMissing()
			throws Exception {
		stubOwner("alpha", "one");
		stubRepoSubResources();

		List<CheckResult.Entry> results = check(
				"alpha",
				entry("one"),
				entry("gone")
		);

		assertThat(results)
				.extracting(CheckResult.Entry::name, CheckResult.Entry::status)
				.contains(tuple("gone", CheckResult.Status.MISSING));
	}

	/** Listed under this owner but declared by nobody. */
	@Test
	void reportsAnUndeclaredRepositoryAsUnknown() throws Exception {
		stubOwner("alpha", "one");
		stubRepoSubResources();

		List<CheckResult.Entry> results = check("alpha");

		assertThat(results)
				.extracting(CheckResult.Entry::name, CheckResult.Entry::status)
				.containsExactly(tuple("one", CheckResult.Status.UNKNOWN));
	}

	/**
	 * {@code Would fix:} is what an operator reads to decide whether to run
	 * {@code --fix}, so it must name the groups that drifted and no others.
	 * Both groups managed here return a fix object whether or not they found
	 * drift — its item list is what says — and keying the preview on that
	 * object rather than on its items named {@code vulnerability_alerts} too,
	 * on a repository whose vulnerability alerts already held the wanted value.
	 */
	@Test
	void fixPreviewNamesOnlyTheGroupThatDrifted() throws Exception {
		stubOwner("alpha", "one");
		stubRepoSubResources();
		// Vulnerability alerts come off the one query.
		stubFor(
				GraphQlStub.answering(
						GraphQlStub.sections(null, null, null, false)
				)
		);

		Drifty.Repository desired = entry("one")
				.withManaged(
						new Drifty.Managed(
								Drifty.ManageMode.ONLY,
								List.of(
										Drifty.GroupName.VULNERABILITY_ALERTS,
										Drifty.GroupName.WORKFLOW_PERMISSIONS
								)
						)
				)
				// 404 on the alerts endpoint reads as disabled, which is what
				// this asks for, so only the workflow permissions drift.
				.withVulnerabilityAlerts(false)
				.withDefaultWorkflowPermissions(
						Drifty.WorkflowPermissions.WRITE
				);

		List<CheckResult.Entry> results = check("alpha", desired);

		assertThat(results).singleElement().satisfies(result -> {
			assertThat(result.status()).isEqualTo(CheckResult.Status.DRIFT);
			assertThat(result.diffs()).singleElement()
					.asString()
					.startsWith("workflow_permissions.default:");
			assertThat(result.fixPreview())
					.containsExactly("workflow_permissions");
		});
	}

	/** The query answers three other groups, and nobody wants those here. */
	@Test
	void undeclaredAlertsAreNotAskedFor() throws Exception {
		stubOwner("alpha", "one");
		stubRepoSubResources();

		List<CheckResult.Entry> results = check(
				"alpha",
				entry("one").withManaged(
						new Drifty.Managed(
								Drifty.ManageMode.ONLY,
								List.of(Drifty.GroupName.VULNERABILITY_ALERTS)
						)
				)
		);

		assertThat(results).singleElement()
				.extracting(CheckResult.Entry::status)
				.isEqualTo(CheckResult.Status.OK);
		verify(0, postRequestedFor(urlPathEqualTo("/graphql")));
	}

	/**
	 * Issue #156: a group whose drift {@code --fix} only reports has nothing to
	 * preview. {@code collaborators} never removes anyone, so naming it read as
	 * an offer to drop a collaborator from a repository — which is what every
	 * personal repository's report said, about its own owner. The drift line
	 * still prints; the {@code Would fix:} line does not.
	 */
	@Test
	void fixPreviewSkipsAGroupThatOnlyReportsItsDrift() throws Exception {
		stubOwner("alpha", "one");
		stubRepoSubResources();
		stubFor(GraphQlStub.answering(GraphQlStub.sections(null, null, """
				{"permission": "WRITE", "node": {"login": "stray"}}
				""", true)));

		Drifty.Repository desired = entry("one").withManaged(
				new Drifty.Managed(
						Drifty.ManageMode.ONLY,
						List.of(Drifty.GroupName.COLLABORATORS)
				)
		);

		List<CheckResult.Entry> results = check("alpha", desired);

		assertThat(results).singleElement().satisfies(result -> {
			assertThat(result.status()).isEqualTo(CheckResult.Status.DRIFT);
			assertThat(result.diffs()).containsExactly(
					"collaborators.stray: extra (should not exist)"
			);
			assertThat(result.fixPreview()).isEmpty();
		});
		assertThat(capturePrintReport(CheckResult.ofRepos(results)))
				.doesNotContain("Would fix");
	}

	@Test
	void anUndeclaredPagesSiteIsReportedUnlessItsGroupIsExcluded()
			throws Exception {
		stubOwner("alpha", "one", true);
		stubRepoSubResources();
		stubFor(
				get(urlPathEqualTo("/repos/alpha/one/pages"))
						.willReturn(okJson("""
								{
									"build_type": "workflow",
									"html_url": "https://alpha.github.io/one/",
									"https_enforced": true,
									"public": true,
									"custom_404": false
								}
								"""))
		);
		// GitHub's own, and gone from the report with the site it belongs to.
		stubFor(
				get(urlPathEqualTo("/repos/alpha/one/environments"))
						.willReturn(okJson("""
								{"environments": [{"name": "github-pages"}]}
								"""))
		);

		assertThat(
				check(
						"alpha",
						allExcept(
								Drifty.GroupName.REPO_SETTINGS,
								Drifty.GroupName.ENVIRONMENT_SECRETS,
								Drifty.GroupName.ENVIRONMENT_VARIABLES
						)
				)
		).singleElement().satisfies(result -> {
			assertThat(result.status()).isEqualTo(CheckResult.Status.DRIFT);
			assertThat(result.diffs()).containsExactly(
					"pages: extra (should not exist): https://alpha.github.io/one/"
			);
			assertThat(result.fixPreview()).isEmpty();
		});
		verify(1, getRequestedFor(urlPathEqualTo("/repos/alpha/one/pages")));

		var excluded = allExcept(
				Drifty.GroupName.REPO_SETTINGS,
				Drifty.GroupName.ENVIRONMENT_SECRETS,
				Drifty.GroupName.ENVIRONMENT_VARIABLES,
				Drifty.GroupName.PAGES
		);
		assertThat(check("alpha", excluded)).singleElement()
				.satisfies(
						result -> assertThat(result.diffs()).containsExactly(
								"environment_config.github-pages: extra (should not exist)"
						)
				);
		verify(1, getRequestedFor(urlPathEqualTo("/repos/alpha/one/pages")));
	}

	/** The fixture's details leave out the merge titles of the settings. */
	private static Drifty.Repository allExcept(Drifty.GroupName... groups) {
		return entry("one").withManaged(
				new Drifty.Managed(
						Drifty.ManageMode.ALL_EXCEPT,
						List.of(groups)
				)
		);
	}

	// ─── Workflows that are switched off
	// ─────────────────────────────────

	/**
	 * Both kinds of switched-off workflow are drift, but only the one GitHub
	 * paused is offered: somebody may have stopped the other for a reason. The
	 * line {@code Would fix: workflow_state} covers both, so the one left alone
	 * says so itself.
	 */
	@Test
	void aWorkflowSwitchedOffByHandIsMarkedAsLeftAlone() throws Exception {
		stubFor(GraphQlStub.workflowFiles("deploy.yaml", "nightly.yaml"));

		CheckResult.Entry result = checkWorkflows(
				List.of(),
				workflow("deploy.yaml", "disabled_manually"),
				workflow("nightly.yaml", "disabled_inactivity")
		);

		assertThat(result.diffs()).containsExactly(
				"workflow_state.deploy.yaml: want=active got=disabled by hand (left alone by --fix)",
				"workflow_state.nightly.yaml: want=active got=disabled by GitHub for inactivity"
		);
		assertThat(result.fixPreview()).containsExactly("workflow_state");
	}

	@Test
	void aWorkflowSwitchedOffByHandIsNotOfferedOnItsOwn() throws Exception {
		stubFor(GraphQlStub.workflowFiles("deploy.yaml"));

		CheckResult.Entry result = checkWorkflows(
				List.of(),
				workflow("deploy.yaml", "disabled_manually")
		);

		assertThat(result.status()).isEqualTo(CheckResult.Status.DRIFT);
		assertThat(result.fixPreview()).isEmpty();
	}

	/**
	 * GitHub goes on listing a workflow whose file is gone, in the state it had
	 * last.
	 */
	@Test
	void aSwitchedOffWorkflowWhoseFileIsGoneIsNoDrift() throws Exception {
		stubFor(GraphQlStub.workflowFiles("main.yaml"));

		assertThat(
				checkWorkflows(
						List.of(),
						workflow("main.yaml", "active"),
						workflow("old.yaml", "disabled_manually"),
						workflow("older.yaml", "disabled_inactivity")
				).status()
		).isEqualTo(CheckResult.Status.OK);
	}

	/**
	 * GitHub answers null, without an error, for a repository without the
	 * directory and for one without a commit.
	 */
	@Test
	void withoutTheDirectoryNoWorkflowHasAFile() throws Exception {
		stubFor(GraphQlStub.workflowFiles());

		assertThat(
				checkWorkflows(
						List.of(),
						workflow("old.yaml", "disabled_manually")
				).status()
		).isEqualTo(CheckResult.Status.OK);
	}

	/** Whatever state GitHub still lists it in, there is nothing to disable. */
	@Test
	void aDeclaredWorkflowWhoseFileIsGoneIsMissing() throws Exception {
		stubFor(GraphQlStub.workflowFiles("main.yaml"));

		for (String state : List.of("active", "disabled_manually")) {
			CheckResult.Entry result = checkWorkflows(
					List.of("old.yaml"),
					workflow("old.yaml", state)
			);

			assertThat(result.diffs()).as(state)
					.containsExactly("workflow_state.old.yaml: missing");
			assertThat(result.fixPreview()).as(state).isEmpty();
		}
	}

	/** Read as "no files", either answer would hide the paused workflow. */
	@Test
	void anUnreadListOfWorkflowFilesFailsTheEntry() throws Exception {
		for (String path : List.of("\"path\": [\"wf\", \"object\"],", "")) {
			stubFor(GraphQlStub.answering("""
					{"data": {"wf": {"object": null}},
					 "errors": [{%s "message": "Resource not accessible"}]}
					""".formatted(path)));

			CheckResult.Entry result = checkWorkflows(
					List.of(),
					workflow("nightly.yaml", "disabled_inactivity")
			);

			assertThat(result.status()).isEqualTo(CheckResult.Status.ERROR);
			assertThat(result.error()).contains(".github/workflows")
					.contains("Resource not accessible");
		}
	}

	/**
	 * What GitHub runs without a file, for Dependabot or CodeQL default setup,
	 * is never drift: it has no file for the config to name.
	 */
	@Test
	void aWorkflowThatNeverHadAFileIsNoDrift() throws Exception {
		stubFor(GraphQlStub.workflowFiles("main.yaml"));

		assertThat(
				checkWorkflows(
						List.of(),
						"""
								{"id": 1, "path": "dynamic/dependabot/dependabot-updates", "state": "disabled_manually"}
								"""
				).status()
		).isEqualTo(CheckResult.Status.OK);
	}

	/**
	 * The list comes with the query other groups send. A config that manages
	 * none of those asks for it only where it can change the answer.
	 */
	@Test
	void theWorkflowFilesAreAskedForOnTheirOwnOnlyWhenNeeded()
			throws Exception {
		stubFor(GraphQlStub.workflowFiles("main.yaml"));

		checkWorkflows(List.of(), workflow("main.yaml", "active"));
		verify(0, postRequestedFor(urlPathEqualTo("/graphql")));

		checkWorkflows(List.of(), workflow("main.yaml", "disabled_manually"));
		verify(1, postRequestedFor(urlPathEqualTo("/graphql")));

		checkWorkflows(List.of("main.yaml"), workflow("main.yaml", "active"));
		verify(2, postRequestedFor(urlPathEqualTo("/graphql")));
	}

	private static String workflow(String file, String state) {
		return """
				{"id": 1, "path": ".github/workflows/%s", "state": "%s"}
				""".formatted(file, state);
	}

	/** Checks {@code workflow_state} alone, on GitHub's listing given. */
	private CheckResult.Entry checkWorkflows(
			List<String> disabledWorkflows,
			String... listed
	) throws Exception {
		stubOwner("alpha", "one");
		stubRepoSubResources();
		stubFor(
				get(urlPathEqualTo("/repos/alpha/one/actions/workflows"))
						.willReturn(
								okJson(
										"{\"workflows\": ["
												+ String.join(",", listed)
												+ "]}"
								)
						)
		);
		return check(
				"alpha",
				entry("one").withDisabledWorkflows(disabledWorkflows)
						.withManaged(
								new Drifty.Managed(
										Drifty.ManageMode.ONLY,
										List.of(Drifty.GroupName.WORKFLOW_STATE)
								)
						)
		).getFirst();
	}

	/**
	 * The owner of a personal account's repository comes back from
	 * {@code affiliation=direct} as an admin collaborator, and reporting them
	 * left 36 of one account's repositories drifting on nothing else (issue
	 * #156).
	 */
	@Test
	void theOwnerIsNotReportedAsAnExtraCollaborator() throws Exception {
		stubOwner("alpha", "one");
		stubRepoSubResources();
		stubFor(GraphQlStub.answering(GraphQlStub.sections(null, null, """
				{"permission": "ADMIN", "node": {"login": "alpha"}}
				""", true)));

		Drifty.Repository desired = entry("one").withManaged(
				new Drifty.Managed(
						Drifty.ManageMode.ONLY,
						List.of(Drifty.GroupName.COLLABORATORS)
				)
		);

		assertThat(check("alpha", desired)).singleElement()
				.extracting(CheckResult.Entry::status)
				.isEqualTo(CheckResult.Status.OK);
	}

	/**
	 * GitHub creates {@code github-pages} itself when a site is published, so a
	 * repository whose config asks for Pages gets the environment it never
	 * declared. Reporting it would drift every Pages repository against the
	 * config that asked for Pages (issue #157).
	 */
	@Test
	void theGithubPagesEnvironmentIsNotExtraWhenTheConfigDeclaresPages()
			throws Exception {
		stubOwner("alpha", "one", true);
		stubRepoSubResources();
		stubFor(
				get(urlPathEqualTo("/repos/alpha/one/environments"))
						.willReturn(okJson("""
								{"environments": [{"name": "github-pages"}]}
								"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/alpha/one/pages"))
						.willReturn(okJson("""
								{
									"build_type": "workflow",
									"custom_404": false,
									"public": true,
									"https_enforced": true
								}
								"""))
		);

		Drifty.Repository desired = entry("one").withPages(Desired.pages())
				.withManaged(
						new Drifty.Managed(
								Drifty.ManageMode.ONLY,
								List.of(
										Drifty.GroupName.ENVIRONMENT_CONFIG,
										Drifty.GroupName.PAGES
								)
						)
				);

		List<CheckResult.Entry> results = check("alpha", desired);

		assertThat(results).singleElement().satisfies(result -> {
			assertThat(result.error()).isNull();
			assertThat(result.diffs()).isEmpty();
			assertThat(result.status()).isEqualTo(CheckResult.Status.OK);
		});
	}

	/**
	 * In fix mode the report is a FIXED/FAILED line per setting, and every
	 * failure has to say why — SPEC.md's per-setting fix results and its
	 * end-of-run failure summary.
	 */
	@Test
	void fixModeReportsEachSettingAsFixedOrFailedWithAReason(
			WireMockRuntimeInfo wm
	) throws Exception {
		stubOwner("alpha", "one");
		stubRepoSubResources();
		// Vulnerability alerts come off the one query.
		stubFor(
				GraphQlStub.answering(
						GraphQlStub.sections(null, null, null, false)
				)
		);
		stubFor(
				patch(urlPathMatching("/repos/[^/]+/[^/]+"))
						.willReturn(PatchResponse.applyingToRepository())
		);
		stubFor(
				put(urlPathMatching("/repos/[^/]+/[^/]+/vulnerability-alerts"))
						.willReturn(aResponse().withStatus(500))
		);

		var fixer = new RepositoryChecker(
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				true
		);

		CheckResult result = CheckResult
				.ofRepos(
						fixer.check(
								"alpha",
								client.listOrgRepos("alpha").orElseThrow(),
								List.of(
										entry("one")
												.withVulnerabilityAlerts(true)
								)
						)
				);

		var reports = result.repos().getFirst().fixReports();
		assertThat(reports).isNotEmpty();
		assertThat(reports).anyMatch(CheckResult.FixReport::fixed);

		// The one write that failed is reported as such, with the HTTP status.
		assertThat(result.fixFailures()).singleElement().satisfies(failure -> {
			assertThat(failure).startsWith("one: vulnerability_alerts.enabled:")
					.contains("FAILED")
					.contains("500");
		});
		assertThat(result.hasDrift()).as("a failed fix leaves the repo drifted")
				.isTrue();
	}

	@Test
	void printReportShowsFixResultsAndSummarisesFailures(WireMockRuntimeInfo wm)
			throws Exception {
		stubOwner("alpha", "one");
		stubRepoSubResources();
		// Vulnerability alerts come off the one query.
		stubFor(
				GraphQlStub.answering(
						GraphQlStub.sections(null, null, null, false)
				)
		);
		stubFor(
				patch(urlPathMatching("/repos/[^/]+/[^/]+"))
						.willReturn(PatchResponse.applyingToRepository())
		);
		stubFor(
				put(urlPathMatching("/repos/[^/]+/[^/]+/vulnerability-alerts"))
						.willReturn(aResponse().withStatus(500))
		);

		var fixer = new RepositoryChecker(
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				true
		);
		CheckResult result = CheckResult
				.ofRepos(
						fixer.check(
								"alpha",
								client.listOrgRepos("alpha").orElseThrow(),
								List.of(
										entry("one")
												.withVulnerabilityAlerts(true)
								)
						)
				);

		String report = capturePrintReport(result);

		assertThat(report).contains(": FIXED")
				.contains("vulnerability_alerts.enabled: FAILED")
				.contains("=== Failed fixes (1) ===");
	}

	/** Of one repository, with the run still ending in drift. */
	@Test
	void theSummaryHasTheFailedFixButNotWhatIsLeftAlone(WireMockRuntimeInfo wm)
			throws Exception {
		stubOwner("alpha", "one");
		stubRepoSubResources();
		stubFor(
				GraphQlStub.answering(
						GraphQlStub.sections(null, null, null, false)
				)
		);
		stubFor(
				patch(urlPathMatching("/repos/[^/]+/[^/]+"))
						.willReturn(PatchResponse.applyingToRepository())
		);
		stubFor(
				put(urlPathMatching("/repos/[^/]+/[^/]+/vulnerability-alerts"))
						.willReturn(aResponse().withStatus(500))
		);

		CheckResult result = CheckResult.ofRepos(
				new RepositoryChecker(
						new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
						true
				).check(
						"alpha",
						client.listOrgRepos("alpha").orElseThrow(),
						List.of(
								entry("one").withVulnerabilityAlerts(true)
										.withVisibility(
												Drifty.Visibility.INTERNAL
										)
						)
				)
		);

		String[] report = capturePrintReport(result)
				.split("=== Failed fixes \\(1\\) ===");
		assertThat(report).hasSize(2);
		assertThat(report[0]).contains(
				"[DRIFT]   one:",
				"repo_settings.visibility: LEFT ALONE (",
				"vulnerability_alerts.enabled: FAILED ("
		);
		assertThat(report[1])
				.contains("one: vulnerability_alerts.enabled: FAILED (")
				.doesNotContain("visibility");
		assertThat(result.hasDrift()).isTrue();
	}

	@Test
	void printReportNamesUnmanagedGroups() {
		var result = CheckResult.ofRepos(
				List.of(CheckResult.Entry.ok("repo", List.of("action_secrets")))
		);

		String output = capturePrintReport(result);

		assertThat(output).contains("Unmanaged: action_secrets");
	}

	/**
	 * A group's request failing is a {@code GitHubApiException}, which is a
	 * {@code RuntimeException}: uncaught it escapes the virtual thread
	 * {@code checkOne} runs on and comes back out of {@code Future.get()} as an
	 * {@code ExecutionException} that nothing above {@code check} handles, so
	 * one repository's 403 took the report for every repository with it. The
	 * repository that failed is one ERROR entry and the rest still report.
	 */
	@Test
	void oneRepositorysFailedRequestDoesNotEndTheRun() throws Exception {
		stubFor(get(urlPathEqualTo("/orgs/alpha/repos")).willReturn(okJson("""
				[
				  {"name": "one", "archived": false, "visibility": "private"},
				  {"name": "two", "archived": false, "visibility": "private"}
				]
				""")));
		stubFor(
				get(urlPathEqualTo("/repos/alpha/one"))
						.willReturn(okJson(details("one")))
		);
		stubFor(
				get(urlPathEqualTo("/repos/alpha/two"))
						.willReturn(okJson(details("two")))
		);
		stubRepoSubResources();
		stubFor(
				get(urlPathEqualTo("/repos/alpha/one/hooks"))
						.willReturn(aResponse().withStatus(403))
		);

		List<CheckResult.Entry> results = check(
				"alpha",
				entry("one"),
				entry("two")
		);

		assertThat(results)
				.extracting(CheckResult.Entry::name, CheckResult.Entry::status)
				.containsExactlyInAnyOrder(
						tuple("one", CheckResult.Status.ERROR),
						tuple("two", CheckResult.Status.DRIFT)
				);
		assertThat(results).filteredOn(result -> "one".equals(result.name()))
				.singleElement()
				.extracting(CheckResult.Entry::error)
				.asString()
				.contains("403");
	}

	private static String capturePrintReport(CheckResult result) {
		PrintStream original = System.out;
		var captured = new ByteArrayOutputStream();
		try (var out = new PrintStream(
				captured,
				true,
				StandardCharsets.UTF_8
		)) {
			System.setOut(out);
			Report.print(result);
		} finally {
			System.setOut(original);
		}
		return captured.toString(StandardCharsets.UTF_8);
	}

	/**
	 * A repository the config wants archived is compared on {@code archived}
	 * alone — {@code createDriftGroups} returns {@code ArchivedDriftGroup} and
	 * no other — and the listing the checker is handed already says whether it
	 * is. 51 archived repositories of one 101-repository account spent a
	 * request each on a boolean in hand.
	 */
	@Test
	void anArchivedRepositoryTheConfigWantsArchivedIsNotFetched()
			throws Exception {
		stubListing("acme", "frozen", true);

		List<CheckResult.Entry> results = check(
				"acme",
				Desired.repository("frozen").withArchived(true)
		);

		assertThat(results)
				.extracting(CheckResult.Entry::name, CheckResult.Entry::status)
				.containsExactly(tuple("frozen", CheckResult.Status.OK));
		verify(0, getRequestedFor(urlPathMatching("/repos/acme/frozen.*")));
	}

	/**
	 * The same listing is what reports the drift when the repository is not
	 * archived yet, so narrowing the fetch away does not narrow the report.
	 */
	@Test
	void archivingDriftIsReportedFromTheListingAlone() throws Exception {
		stubListing("acme", "thawed", false);

		List<CheckResult.Entry> results = check(
				"acme",
				Desired.repository("thawed").withArchived(true)
		);

		assertThat(results).singleElement().satisfies(entry -> {
			assertThat(entry.status()).isEqualTo(CheckResult.Status.DRIFT);
			assertThat(entry.diffs()).isNotEmpty();
		});
		verify(0, getRequestedFor(urlPathMatching("/repos/acme/thawed.*")));
	}

	/** One owner listing one repository, and nothing below it. */
	private static void stubListing(
			String owner,
			String repo,
			boolean archived
	) {
		stubFor(
				get(urlPathEqualTo("/orgs/" + owner + "/repos")).willReturn(
						okJson(
								"""
										[{"name": "%s", "archived": %s, "visibility": "private"}]
										"""
										.formatted(repo, archived)
						)
				)
		);
	}

	/** Checks one owner's listed repositories against what it declares. */
	private List<CheckResult.Entry> check(
			String owner,
			Drifty.Repository... desired
	) throws Exception {
		return checker.check(
				owner,
				client.listOrgRepos(owner).orElseThrow(),
				List.of(desired)
		);
	}

	/**
	 * The details below carry no owner, which reads as a personal account's
	 * private repository — one GitHub offers no secret scanning (issue #202),
	 * so the config for it does not ask for any.
	 */
	private static Drifty.Repository entry(String name) {
		return Desired.repository(name)
				.withVisibility(Drifty.Visibility.PRIVATE)
				.withSecretScanning(false)
				.withSecretScanningPushProtection(false);
	}

	/** One owner with one repository, plus that repository's details. */
	private static void stubOwner(String owner, String repo) {
		stubOwner(owner, repo, false);
	}

	/**
	 * {@code has_pages} is read off the details response, not off the account
	 * listing, so a repository with a Pages site has to say so here.
	 */
	private static void stubOwner(String owner, String repo, boolean hasPages) {
		stubFor(
				get(urlPathEqualTo("/orgs/" + owner + "/repos")).willReturn(
						okJson(
								"""
										[{"name": "%s", "archived": false, "visibility": "private"}]
										"""
										.formatted(repo)
						)
				)
		);
		stubFor(
				get(urlPathEqualTo("/repos/" + owner + "/" + repo))
						.willReturn(okJson(details(repo, hasPages)))
		);
	}

	private static String details(String name) {
		return details(name, false);
	}

	/** One title is not the default, so that every repository drifts. */
	private static String details(String name, boolean hasPages) {
		return """
				{
					"id": 1,
					"name": "%s",
					"private": true,
					"fork": false,
					"archived": false,
					"disabled": false,
					"is_template": false,
					"visibility": "private",
					"default_branch": "main",
					"has_issues": true,
					"has_projects": true,
					"has_wiki": true,
					"has_discussions": false,
					"has_pages": %s,
					"allow_forking": true,
					"web_commit_signoff_required": false,
					"allow_squash_merge": true,
					"allow_merge_commit": true,
					"allow_rebase_merge": true,
					"allow_auto_merge": false,
					"delete_branch_on_merge": false,
					"allow_update_branch": false,
					"squash_merge_commit_title": "PR_TITLE",
					"squash_merge_commit_message": "COMMIT_MESSAGES",
					"merge_commit_title": "MERGE_MESSAGE",
					"merge_commit_message": "PR_TITLE"
				}
				""".formatted(name, hasPages);
	}

	/**
	 * The per-repository reads behind {@code fetchState}, stubbed for any owner
	 * and repository since the tests only care about which owner the repository
	 * list came from.
	 */
	private static void stubRepoSubResources() {
		stubFor(
				get(urlPathMatching("/repos/[^/]+/[^/]+/vulnerability-alerts"))
						.willReturn(aResponse().withStatus(404))
		);
		stubFor(
				get(
						urlPathMatching(
								"/repos/[^/]+/[^/]+/automated-security-fixes"
						)
				).willReturn(okJson("{\"enabled\": false}"))
		);
		stubFor(
				get(
						urlPathMatching("/repos/[^/]+/[^/]+/immutable-releases")
				).willReturn(
						okJson(
								"{\"enabled\": false, \"enforced_by_owner\": false}"
						)
				)
		);
		stubFor(
				get(
						urlPathMatching(
								"/repos/[^/]+/[^/]+/private-vulnerability-reporting"
						)
				).willReturn(okJson("{\"enabled\": false}"))
		);
		stubFor(
				get(
						urlPathMatching(
								"/repos/[^/]+/[^/]+/code-scanning/default-setup"
						)
				).willReturn(okJson("{\"state\": \"not-configured\"}"))
		);
		stubFor(
				get(urlPathMatching("/repos/[^/]+/[^/]+/actions/secrets"))
						.willReturn(okJson("{\"secrets\": []}"))
		);
		stubFor(
				get(urlPathMatching("/repos/[^/]+/[^/]+/dependabot/secrets"))
						.willReturn(okJson("{\"secrets\": []}"))
		);
		stubFor(
				get(urlPathMatching("/repos/[^/]+/[^/]+/actions/variables"))
						.willReturn(okJson("{\"variables\": []}"))
		);
		stubFor(
				get(urlPathMatching("/repos/[^/]+/[^/]+/hooks"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathMatching("/repos/[^/]+/[^/]+/properties/values"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathMatching("/repos/[^/]+/[^/]+/collaborators"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathMatching("/repos/[^/]+/[^/]+/teams"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathMatching("/repos/[^/]+/[^/]+/environments"))
						.willReturn(okJson("{\"environments\": []}"))
		);
		stubFor(
				get(
						urlPathMatching(
								"/repos/[^/]+/[^/]+/actions/permissions/workflow"
						)
				).willReturn(
						okJson(
								"{\"default_workflow_permissions\": \"read\","
										+ " \"can_approve_pull_request_reviews\": false}"
						)
				)
		);
		stubFor(
				get(urlPathMatching("/repos/[^/]+/[^/]+/rulesets"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathMatching("/repos/[^/]+/[^/]+/pages"))
						.willReturn(aResponse().withStatus(404))
		);
	}

	@Test
	void anotherCaseIsTheSameRepository() throws Exception {
		stubOwner("alpha", "one");
		stubFor(
				get(urlPathEqualTo("/repos/alpha/One"))
						.willReturn(okJson(details("one")))
		);
		stubRepoSubResources();

		assertThat(check("alpha", entry("One")))
				.extracting(CheckResult.Entry::name, CheckResult.Entry::status)
				.containsExactly(tuple("One", CheckResult.Status.DRIFT));
		assertThat(check("alpha", entry("One").withArchived(true)))
				.extracting(CheckResult.Entry::name, CheckResult.Entry::status)
				.containsExactly(tuple("one", CheckResult.Status.DRIFT));
	}

}
