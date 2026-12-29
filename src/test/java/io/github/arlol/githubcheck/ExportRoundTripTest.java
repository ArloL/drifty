package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.FieldSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.GraphQlStub;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;
import io.github.arlol.githubcheck.testsupport.PklFormat;

/**
 * Exports a state and loads the exported file straight back through
 * {@link PklConfigLoader} and {@link GitHubCheck#check}, against the same
 * WireMock state the export was taken from: the property this protects is that
 * {@code --export}'s output is a config an unmodified {@code drifty} accepts as
 * already-satisfied, not merely a file that parses.
 * <p>
 * A file that reports drift against the state it came from would tell a
 * {@code --fix} run to change something back to a value the organization never
 * chose — every exporter's own unit tests check what one field renders as, but
 * only loading the assembled file back through the real checker can catch a
 * field the assembler dropped, mis-keyed, or paired with the wrong schema
 * default. The fixture below is deliberately not at GitHub's defaults: an
 * organization at its defaults exports an empty file and would pass this test
 * whether or not the exporter worked at all.
 * <p>
 * Two ways a section can be in the fixture and still prove nothing, both of
 * which have happened. A stub answering an empty listing exports nothing, and a
 * stub answering something drifty cannot parse fails the group, which the
 * export then writes out as a {@code managed} exclusion the check skips —
 * silently, and indistinguishably from a section that round-tripped. The
 * assertion that no group was left unmanaged catches the second;
 * {@link #assertTheHardSectionsAreInThere} catches the first, by naming a
 * distinctive value out of each section a stub could answer emptily. Before it
 * there was only reading the fixture, and three ruleset conditions and a
 * deployment branch policy sat outside this test while it passed.
 * <p>
 * GitHub never returns a secret's value. The file lists every secret under
 * {@code unknownSecrets} instead, so nothing here has a state file or a value.
 */
@ExtendWith(LoopbackWireMock.class)
class ExportRoundTripTest {

	private static final String SCHEMA = Path.of("config/drifty.pkl")
			.toAbsolutePath()
			.toString();

	@Test
	void anExportedFileReportsNoDriftAgainstTheStateItCameFrom(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganization();
		stubRepository();
		stubFor(
				GraphQlStub
						.answering(GraphQlStub.restricted(REPOSITORY_GRAPHQL))
		);
		stubFor(
				get(urlPathEqualTo("/repos/my-org/widget/rulesets/42"))
						.willReturn(okJson(MAIN_RULES_REST))
		);

		GitHubClient client = new GitHubClient(
				wm.getHttpBaseUrl(),
				"test-token"
		);
		Path out = dir.resolve("export.pkl");

		int exitCode = ExportRunner.run(client, List.of("my-org"), out, SCHEMA);
		assertThat(exitCode).isZero();

		PklFormat.assertFormatted(out);
		assertTheHardSectionsAreInThere(Files.readString(out));

		DriftyConfig config = PklConfigLoader.load(out);
		// A group whose read failed is exported as a `managed` exclusion, and
		// the check then skips it — so a stub answering something drifty
		// cannot parse makes its whole section pass this test by not being
		// there. Stating that nothing was excluded is what keeps every stub
		// below honest: a Pages payload missing one primitive field slipped
		// through exactly this way.
		Drifty.Organization org = config.organizations().get("my-org");
		assertThat(org.managed.groups).isEmpty();
		assertThat(org.repositories).allSatisfy(
				repository -> assertThat(repository.managed.groups).isEmpty()
		);

		CheckResult result = checkWithoutState(config, client);

		// hasDrift() alone would only say "something is wrong" — naming the
		// diffs is what turns a failure here into "fix this exporter field"
		// instead of an hour spent re-deriving which one from scratch.
		assertThat(problems(result)).isEmpty();
		assertThat(result.hasDrift()).isFalse();
	}

	/** All twelve kinds of place, so nobody has to find a value first. */
	@Test
	void everySecretIsListedAndNeitherACheckNorAFixNeedsIt(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubASecretInEveryPlace();
		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("export.pkl");

		assertThat(ExportRunner.run(client, List.of("my-org"), out, SCHEMA))
				.isZero();

		PklFormat.assertFormatted(out);
		DriftyConfig config = PklConfigLoader.load(out);
		assertThat(config.unknownSecrets()).containsExactlyInAnyOrder(
				"org-my-org-ORG_TOKEN",
				"dependabot/org-my-org-ORG_DEPENDABOT_TOKEN",
				"codespaces/org-my-org-ORG_CODESPACES_TOKEN",
				"agents/org-my-org-ORG_AGENTS_TOKEN",
				"registries/my-org/NPM_REGISTRY_SECRET",
				"org-my-org-webhook-example.com/hook",
				"widget-OLD_TOKEN",
				"dependabot/widget-NPM_TOKEN",
				"codespaces/widget-DEV_TOKEN",
				"agents/widget-COPILOT_MCP_KEY",
				"widget-prod-DEPLOY_KEY",
				"widget-webhook-example.com/hook"
		);
		assertThat(GitHubCheck.collectMissingSecrets(config, Map.of()))
				.isEmpty();

		for (boolean fix : new boolean[] { false, true }) {
			WireMock.resetAllRequests();
			CheckResult result = run(fix, config, client);

			assertThat(problems(result)).isEmpty();
			assertThat(result.hasDrift()).isFalse();
			assertThat(result.unknownSecretCount()).isEqualTo(12);
			assertThat(WireMock.getAllServeEvents())
					.extracting(
							event -> event.getRequest().getMethod() + " "
									+ event.getRequest().getUrl()
					)
					.allMatch(
							request -> request.startsWith("GET ")
									|| request.equals("POST /graphql")
					);
		}
	}

	/** Its key is an error there, so the notes do not name the list either. */
	@Test
	void aSchemaWithoutTheListGetsNone(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubASecretInEveryPlace();
		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path older = Files.writeString(
				dir.resolve("older.pkl"),
				Files.readString(Path.of(SCHEMA))
						.replaceAll("(?m)^ *unknownSecrets.*\\R", "")
		);
		Path out = dir.resolve("export.pkl");

		assertThat(
				ExportRunner
						.run(client, List.of("my-org"), out, older.toString())
		).isZero();

		assertThat(Files.readString(out)).doesNotContain("unknownSecrets")
				.contains("secret values are never returned by GitHub");
		assertThat(PklConfigLoader.load(out).unknownSecrets()).isEmpty();
	}

	/** The list comes from the file, which this schema refuses. */
	@Test
	void aFileThatDoesNotLoadIsWrittenWithoutTheList(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubASecretInEveryPlace();
		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path strict = Files.writeString(
				dir.resolve("strict.pkl"),
				Files.readString(Path.of(SCHEMA))
						.replace(
								"secret: Boolean = false",
								"secret: Boolean(this == false) = false"
						)
		);
		Path out = dir.resolve("export.pkl");

		assertThat(
				ExportRunner
						.run(client, List.of("my-org"), out, strict.toString())
		).isZero();

		assertThat(Files.readString(out)).contains("secret = true")
				.doesNotContain("unknownSecrets {");
	}

	/** Which of the two a short key means, nobody could tell. */
	@Test
	void aRepositoryInTwoAccountsIsListedByItsFullKeys(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubASecretInEveryPlace();
		stubPersonalAccount("public");
		stubFor(
				get(urlPathEqualTo("/user/repos")).willReturn(
						okJson(
								"[{\"name\": \"widget\", \"archived\": true, \"visibility\": \"public\", \"owner\": {\"login\": \"solo\"}}]"
						)
				)
		);
		stubFor(
				get(urlPathEqualTo("/repos/solo/widget"))
						.willReturn(okJson(PatchResponse.REPOSITORY))
		);
		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("export.pkl");

		assertThat(
				ExportRunner.run(client, List.of("my-org", "solo"), out, SCHEMA)
		).isZero();

		var config = PklConfigLoader.load(out);
		assertThat(config.sharedRepositoryNames()).containsExactly("widget");
		assertThat(config.unknownSecrets())
				.contains(
						"@my-org/widget/OLD_TOKEN",
						"@my-org/widget/prod-DEPLOY_KEY",
						"webhook/@my-org/widget/example.com/hook",
						"dependabot/@my-org/widget/NPM_TOKEN",
						"org-my-org-ORG_TOKEN"
				)
				.noneMatch(key -> key.startsWith("widget-"));
		assertThat(GitHubCheck.unknownSecretErrors(config, Map.of())).isEmpty();
	}

	/**
	 * Under one line for both, the value of one would later replace the other.
	 */
	@Test
	void secretsOfOneShortKeyAreListedByTheirFullKeys(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubASecretInEveryPlace();
		stubFor(get(urlPathEqualTo("/orgs/my-org/repos")).willReturn(okJson("""
				[{"id": 1, "name": "widget", "archived": false,
				  "visibility": "public"},
				 {"id": 2, "name": "widget-prod", "archived": false,
				  "visibility": "public"},
				 {"id": 3, "name": "org-my-org", "archived": false,
				  "visibility": "public"}]
				""")));
		Map.of("widget-prod", "DEPLOY_KEY", "org-my-org", "ORG_TOKEN")
				.forEach((name, secret) -> {
					String repository = "/repos/my-org/" + name;
					stubFor(
							get(urlPathEqualTo(repository)).willReturn(
									okJson(PatchResponse.REPOSITORY)
							)
					);
					stubFor(
							get(urlPathEqualTo(repository + "/actions/secrets"))
									.willReturn(
											okJson(
													"""
															{"secrets": [{"name": "%s",
															 "updated_at": "2024-01-02T00:00:00Z"}]}
															"""
															.formatted(secret)
											)
									)
					);
				});
		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("export.pkl");

		assertThat(ExportRunner.run(client, List.of("my-org"), out, SCHEMA))
				.isZero();

		var config = PklConfigLoader.load(out);
		assertThat(config.unknownSecrets())
				.contains(
						"@my-org/widget/prod-DEPLOY_KEY",
						"@my-org/widget-prod/DEPLOY_KEY",
						"org-my-org-ORG_TOKEN",
						"@my-org/org-my-org/ORG_TOKEN",
						"widget-OLD_TOKEN"
				)
				.doesNotContain("widget-prod-DEPLOY_KEY")
				.hasSize(14);
		assertThat(GitHubCheck.unknownSecretErrors(config, Map.of())).isEmpty();
		assertThat(GitHubCheck.collectMissingSecrets(config, Map.of()))
				.isEmpty();
	}

	/** The fixture's own, and one in each place it leaves empty. */
	private static void stubASecretInEveryPlace() {
		stubOrganization();
		stubRepository();
		stubFor(GraphQlStub.atDefaults());
		String hooks = """
				[{"id": 7, "name": "web", "active": true, "events": ["push"],
				  "config": {"url": "https://example.com/hook",
				   "secret": "********"},
				  "updated_at": "2024-01-01T00:00:00Z"}]
				""";
		String secret = """
				{"secrets": [{"name": "%s", "visibility": "all",
				  "updated_at": "2024-01-02T00:00:00Z"}]}
				""";
		Map.of(
				"/orgs/my-org/hooks",
				hooks,
				"/repos/my-org/widget/hooks",
				hooks,
				"/orgs/my-org/actions/secrets",
				secret.formatted("ORG_TOKEN"),
				"/repos/my-org/widget/actions/secrets",
				secret.formatted("OLD_TOKEN"),
				"/repos/my-org/widget/environments/prod/secrets",
				secret.formatted("DEPLOY_KEY")
		)
				.forEach(
						(path, answer) -> stubFor(
								get(urlPathEqualTo(path))
										.willReturn(okJson(answer))
						)
				);
	}

	/**
	 * GitHub shows a repository the organization's Actions policy as its own.
	 * Declared there, it would undo a later change at the organization.
	 */
	@Test
	void whatARepositoryHasFromItsOrganizationFollowsTheOrganization(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganization();
		stubRepository();
		stubFor(
				GraphQlStub
						.answering(GraphQlStub.restricted(REPOSITORY_GRAPHQL))
		);
		stubFor(
				get(urlPathEqualTo("/repos/my-org/widget/rulesets/42"))
						.willReturn(okJson(MAIN_RULES_REST))
		);
		stubActionsPolicy("/orgs/my-org", "acme/*", 30);
		stubActionsPolicy("/repos/my-org/widget", "acme/*", 30);
		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("export.pkl");

		assertThat(ExportRunner.run(client, List.of("my-org"), out, SCHEMA))
				.isZero();

		PklFormat.assertFormatted(out);
		assertThat(Files.readString(out)).containsOnlyOnce("selectedActions {")
				.containsOnlyOnce("allowedActions = ")
				.containsOnlyOnce("shaPinningRequired = ")
				.containsOnlyOnce("forkPullRequestApproval = ")
				.containsOnlyOnce("artifactAndLogRetentionDays = ")
				.containsOnlyOnce("Settings equal to the organization's");
		assertThat(
				Files.readString(out).replaceAll("\\s+(// )?", " ")
		).contains(
				"is not undone: actionsPermissions.allowedActions, actionsPermissions.selectedActions, actionsPermissions.shaPinningRequired, artifactAndLogRetentionDays, codeScanningDefaultSetup, forkPullRequestApproval, secretScanningDelegatedBypass, vulnerabilityAlerts new {"
		);
		DriftyConfig config = PklConfigLoader.load(out);
		assertThat(problemsOfACheck(config, client)).isEmpty();

		stubActionsPolicy("/orgs/my-org", "other/*", 20);
		stubActionsPolicy("/repos/my-org/widget", "other/*", 20);

		assertThat(problemsOfACheck(config, client)).hasSize(2)
				.allMatch(problem -> problem.contains("org_"));
	}

	private static List<String> problemsOfACheck(
			DriftyConfig config,
			GitHubClient client
	) throws Exception {
		return problems(checkWithoutState(config, client));
	}

	private static void stubActionsPolicy(
			String of,
			String pattern,
			int retentionDays
	) {
		String policy = of + "/actions/permissions";
		stubFor(get(urlPathEqualTo(policy)).willReturn(okJson("""
				{"enabled": true, "enabled_repositories": "all",
				 "allowed_actions": "selected", "sha_pinning_required": true}
				""")));
		stubFor(
				get(urlPathEqualTo(policy + "/selected-actions"))
						.willReturn(okJson("""
								{"github_owned_allowed": true,
								 "verified_allowed": false,
								 "patterns_allowed": ["%s"]}
								""".formatted(pattern)))
		);
		stubFor(
				get(urlPathEqualTo(policy + "/fork-pr-contributor-approval"))
						.willReturn(okJson("""
								{"approval_policy": "all_external_contributors"}
								"""))
		);
		stubFor(
				get(urlPathEqualTo(policy + "/artifact-and-log-retention"))
						.willReturn(okJson("""
								{"days": %d, "maximum_allowed_days": 90}
								""".formatted(retentionDays)))
		);
	}

	/**
	 * A list at the schema's defaults has to be in the file, or a check never
	 * notices that somebody allowed more.
	 */
	@Test
	void anAllowListAtTheSchemaDefaultsIsComparedAfterTheExport(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganization();
		stubRepository();
		stubFor(
				GraphQlStub
						.answering(GraphQlStub.restricted(REPOSITORY_GRAPHQL))
		);
		stubFor(
				get(urlPathEqualTo("/repos/my-org/widget/rulesets/42"))
						.willReturn(okJson(MAIN_RULES_REST))
		);
		stubOrganizationAllowList("""
				{"github_owned_allowed": true, "verified_allowed": false,
				 "patterns_allowed": []}
				""");
		GitHubClient client = new GitHubClient(
				wm.getHttpBaseUrl(),
				"test-token"
		);
		Path out = dir.resolve("export.pkl");
		assertThat(ExportRunner.run(client, List.of("my-org"), out, SCHEMA))
				.isZero();
		PklFormat.assertFormatted(out);
		DriftyConfig config = PklConfigLoader.load(out);

		assertThat(problems(checkWithoutState(config, client))).isEmpty();

		stubOrganizationAllowList("""
				{"github_owned_allowed": true, "verified_allowed": true,
				 "patterns_allowed": ["anyone/*"]}
				""");

		assertThat(problems(checkWithoutState(config, client))).hasSize(2)
				.allMatch(problem -> problem.contains("selected_actions"));
	}

	private static void stubOrganizationAllowList(String json) {
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/actions/permissions/selected-actions"
						)
				).willReturn(okJson(json))
		);
	}

	/**
	 * The sections a stub can answer emptily without anyone noticing.
	 * <p>
	 * "No drift" is not evidence that a section was exported: a listing that
	 * answers nothing produces no config and then agrees with itself, which is
	 * how three ruleset conditions and a deployment branch policy sat outside
	 * this fixture while it passed. Naming the values here is the check the
	 * follow-up asked for — before it, the only thing standing against an empty
	 * stub was reading the fixture.
	 * <p>
	 * Each is a distinctive value, not a shape: a field name would also match
	 * the schema default rendered beside it, and a whole-file comparison would
	 * fail on every unrelated change.
	 */
	private static void assertTheHardSectionsAreInThere(String exported) {
		assertThat(exported).as("what only an owner sees")
				.contains("billingEmail = \"billing@my-org.example\"")
				.as("the pull request settings")
				.contains("hasPullRequests = false")
				.contains("pullRequestCreationPolicy = \"collaborators_only\"")
				.as("the settings only GraphQL has")
				.contains("issueCreationPolicy = \"collaborators_only\"")
				.contains("hasSponsorships = true")
				.as("a tag-targeted repository ruleset")
				.contains("target = \"tag\"")
				.contains("refs/tags/v0*")
				.as("a collaborator's custom role")
				.contains("[\"dave\"] = \"security-reviewer\"")
				.as("a pattern rule's name and negation")
				.contains("name = \"CORP\"")
				.contains("negate = true")
				.as("a code scanning tool's alert thresholds")
				.contains("alertsThreshold = \"none\"")
				.contains("securityAlertsThreshold = \"medium_or_higher\"")
				.as(
						"a push-targeted repository ruleset, which has no ref conditions"
				)
				.contains("target = \"push\"")
				.contains("maxFilePathLength = 255")
				.as("an organization ruleset's repository-name condition")
				.contains("repositoryNameExclude")
				.contains("repositoryNameProtected = true")
				.as("an organization ruleset's repository-property conditions")
				.contains("repositoryPropertyInclude")
				.contains("repositoryPropertyExclude")
				.as("an organization ruleset's selected repositories")
				.contains("repositories = new Listing {")
				.as("a required workflow's SHA, and a flag without a default")
				.contains("sha = \"0f1e2d3c\"")
				.contains("doNotEnforceWorkflowsOnCreate = false")
				.as("an environment's custom deployment branch policies")
				.contains("deploymentBranchPatterns")
				.contains("deploymentTagPatterns")
				.as("an environment administrators may not bypass")
				.contains("adminsCanBypass = false")
				.as("a repository's Dependabot secrets")
				.contains("dependabotSecrets")
				.contains("NPM_TOKEN")
				.as("a repository's Codespaces secrets")
				.contains("codespacesSecrets")
				.contains("DEV_TOKEN")
				.as("the secrets and variables of Copilot's agent")
				.contains("COPILOT_MCP_KEY")
				.contains("[\"REGISTRY\"] = \"npm.example.com\"")
				.as(
						"a ruleset read again over REST for its dismissal actors and reviewers"
				)
				.contains("restrictReviewDismissals = true")
				.contains("teamId = 8")
				.as("the review rules, a float written as a Pkl Float")
				.contains("codeQualitySeverity = \"warnings\"")
				.contains("minimumCoverage = 80.0")
				.as("an allow-list, an empty listing included")
				.contains("patternsAllowed = new Listing {}")
				.contains(
						"forkPullRequestApproval = \"all_external_contributors\""
				)
				.contains("artifactAndLogRetentionDays = 30")
				.as("what an organization shares with its repositories")
				.contains(
						"forkPullRequestApproval = \"first_time_contributors_new_to_github\""
				)
				.contains("artifactAndLogRetentionDays = 45")
				.contains("privateForkPullRequestWorkflows {")
				.contains("selfHostedRunners {")
				.contains("aiScan {")
				.contains("allowedActors {")
				.contains("allowUnguardedPullRequestTarget = true")
				.contains("enforcedRepositories = \"selected\"")
				.contains("\"job_workflow_ref\"")
				.contains("oidcCustomProperties = new Listing {")
				.contains("dependabotRepositoryAccess = new Listing {")
				.contains("[\"NPM_REGISTRY_SECRET\"]")
				.contains("authType = \"username_password\"")
				.contains("[\"AGENT_REGION\"]")
				.contains("[\"ORG_AGENTS_TOKEN\"]")
				.contains("[\"ORG_CODESPACES_TOKEN\"]")
				.contains("[\"ORG_DEPENDABOT_TOKEN\"]")
				.contains("actionsCacheLimits {")
				.contains("copilotCloudAgent {")
				.contains("copilotContentExclusion {")
				.contains("[\"*\"]")
				.contains("copilotCodeReview {")
				.contains("defaultReviewEffort = \"lite\"")
				.contains("enabled = false")
				.contains("maxRetentionDays = 14")
				.contains("organizationRoles {")
				.contains("issueTypes {")
				.contains("sku = \"actions_linux\"")
				.contains("imageVersion = \"1.2.0\"")
				.contains("staticIp = true")
				.doesNotContain("[\"going\"]")
				.contains("user = \"mona\"")
				.doesNotContain("product = \"packages\"")
				.contains("color = \"orange\"")
				.contains("issueFields {")
				.containsSubsequence(
						"dataType = \"single_select\"",
						"visibility = \"restricted\"",
						"name = \"Outage\"",
						"name = \"Annoyance\""
				)
				.contains("maxOpenPullRequests = 3")
				.contains("maxOpenPullRequests = 5")
				.doesNotContain("all_repo_read")
				.contains("pullRequests = true")
				.contains("licenseComplianceScanning = true")
				.as(
						"a branch protection that nobody may push to or dismiss reviews on"
				)
				.contains("[\"release/1\"]")
				.contains("restrictPushes = true")
				.contains("restrictDismissals = true")
				.contains("codeSecurity = true")
				.contains("""
						    pushProtectionPatterns {
						      provider {
						        ["A_TOKEN"] = "enabled"
						        ["B_TOKEN"] = "disabled"
						      }
						      custom {
						        ["cp_2"] = "enabled"
						      }
						    }
						""")
				.contains("""
						    githubCodeSecurityConfigurations {
						      ["GitHub recommended"] {
						        defaultForNewRepos = "private_and_internal"
						        repositories = new Listing {
						          "gadget"
						        }
						      }
						    }
						""")
				.as("what the baseline configuration switches on")
				.doesNotContain("vulnerabilityAlerts = true")
				.as("a team with the role GitHub has no permission boolean for")
				.contains("[\"moderators\"] = \"moderate\"")
				.as("a secret scanning bypass reviewer's mode")
				.contains("mode = \"EXEMPT\"")
				.as("how code scanning default setup runs")
				.contains("querySuite = \"extended\"")
				.contains("runnerLabel = \"codeql\"")
				.as("a policy that leaves pull_request_target open")
				.contains("allowUnguardedPullRequestTarget = true")
				.as("a workflow somebody switched off")
				.contains("disabledWorkflows")
				.contains("legacy.yaml")
				.as("workflows that are not the config's to name")
				.doesNotContain("dependabot-updates")
				.doesNotContain("removed.yaml")
				.doesNotContain("upstream.yaml");
	}

	/**
	 * An export of an unchanged account produces the identical file every time.
	 * That is what lets an adopter commit the file and read a later diff as
	 * "something on GitHub changed" rather than "drifty ran again", and nothing
	 * tested it.
	 * <p>
	 * What actually provides it, established by reversing each in turn: the
	 * {@code sorted()} in {@code AccountExporter.addUnmanagedGroups} orders the
	 * {@code managed} block, and {@code addFailureNote} emits each note where
	 * the exporter puts that group's section, so note order is the exporter's
	 * fixed order rather than arrival order. {@code FetchFailures.Collecting}'s
	 * own {@code sorted()} is redundant here — every consumer sorts again — and
	 * removing it leaves this test green. Its {@code synchronized} is the half
	 * that is load-bearing, because one repository's groups now fail on
	 * different threads.
	 * <p>
	 * Two of the three failures are in the same repository on purpose: there is
	 * one {@code Collecting} per entity, so a fixture with one failure each
	 * would sort trivially and pass whatever the ordering rule did.
	 * <p>
	 * Three runs rather than two. Thread scheduling is what varies, and one
	 * repeat is weak evidence about a race; three is not proof either, but the
	 * ordering assertion below is the part that does not depend on luck.
	 */
	@Test
	void anExportIsByteIdenticalEveryTimeItRuns(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganization();
		stubRepository();
		stubFor(GraphQlStub.atDefaults());
		// Three failures, and two of them in the same repository on purpose:
		// one Collecting per entity, so a single failure sorts trivially and
		// would prove nothing about the ordering rule.
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/teams"))
						.willReturn(aResponse().withStatus(403).withBody("""
								{"message": "Forbidden"}
								"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/my-org/widget/actions/secrets"))
						.willReturn(aResponse().withStatus(403).withBody("""
								{"message": "Forbidden"}
								"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/my-org/widget/hooks"))
						.willReturn(aResponse().withStatus(403).withBody("""
								{"message": "Forbidden"}
								"""))
		);

		var bodies = new ArrayList<String>();
		for (int run = 0; run < 3; run++) {
			Path out = dir.resolve("export-" + run + ".pkl");
			// A fresh client each time, so every run is cold: the question is
			// whether thread order reaches the file, not whether the response
			// cache does.
			int exitCode = ExportRunner.run(
					new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
					List.of("my-org"),
					out,
					SCHEMA
			);
			assertThat(exitCode).isZero();
			bodies.add(Files.readString(out));
		}

		assertThat(bodies).as("three cold exports of the same state")
				.containsOnly(bodies.getFirst());
		// Not vacuous: the two same-entity failures have to be in the file,
		// in the order the comparator puts them, or there is nothing for the
		// sort to have got right.
		assertThat(bodies.getFirst()).contains("// org_teams:");
		assertThat(bodies.getFirst()).containsSubsequence(
				"\"action_secrets\"",
				"\"webhooks\"",
				"// action_secrets:",
				"// webhooks:"
		);
	}

	/**
	 * Issue #136: a group the export could not read has to come back as an
	 * unmanaged group, not only as a {@code //} note.
	 * <p>
	 * The note says which request failed and why, but no later run can act on a
	 * comment — so an export whose token could not read one group produced a
	 * file whose very first {@code drifty} run died on exactly the request the
	 * export had already given up on. Both 403s below stay stubbed for the
	 * check that follows: the run passes because {@code managed} keeps the
	 * requests from being sent at all, not because the endpoints recovered.
	 * <p>
	 * One organization group and one repository group, since {@code managed}
	 * and {@code OrgManaged} are separate fields on separate types and an
	 * export that filled in only one of them would still leave half its file
	 * uncheckable.
	 */
	@Test
	void aGroupTheExportCouldNotReadIsLeftUnmanagedSoTheFileStillChecks(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganization();
		stubRepository();
		stubFor(GraphQlStub.atDefaults());
		// Registered last, so WireMock resolves these two paths to the 403
		// rather than to the success stubs above.
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/teams"))
						.willReturn(aResponse().withStatus(403).withBody("""
								{"message": "Forbidden"}
								"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/my-org/widget/actions/secrets"))
						.willReturn(aResponse().withStatus(403).withBody("""
								{"message": "Forbidden"}
								"""))
		);

		GitHubClient client = new GitHubClient(
				wm.getHttpBaseUrl(),
				"test-token"
		);
		Path out = dir.resolve("export.pkl");

		int exitCode = ExportRunner.run(client, List.of("my-org"), out, SCHEMA);
		assertThat(exitCode).isZero();

		PklFormat.assertFormatted(out);

		DriftyConfig config = PklConfigLoader.load(out);
		assertThat(config.organizations().get("my-org").managed.groups)
				.containsExactly(Drifty.OrgGroupName.ORG_TEAMS);
		assertThat(
				config.organizations().get("my-org").repositories.stream()
						.filter(r -> "widget".equals(r.name))
						.findFirst()
						.orElseThrow().managed.groups
		).containsExactly(Drifty.GroupName.ACTION_SECRETS);

		CheckResult result = checkWithoutState(config, client);

		assertThat(problems(result)).isEmpty();
		assertThat(result.hasDrift()).isFalse();
	}

	/** Written, both would be one key twice, which Pkl refuses to load. */
	@Test
	void rolesOfOneNameAreNotedAndNotWritten(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganization();
		stubRepository();
		stubFor(GraphQlStub.atDefaults());
		stubFor(
				get(
						urlPathEqualTo("/orgs/my-org/organization-roles")
				).willReturn(okJson("""
						{"roles": [{"id": 138, "name": "security_manager"},
						 {"id": 9000, "name": "auditor"},
						 {"id": 8132, "name": "auditor"},
						 {"id": 1, "name": "unheld"},
						 {"id": 2, "name": "unheld"}]}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/organization-roles/9000/users"
						)
				).willReturn(okJson("""
						[{"login": "alice", "assignment": "direct"}]
						"""))
		);
		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("export.pkl");

		assertThat(ExportRunner.run(client, List.of("my-org"), out, SCHEMA))
				.isZero();

		PklFormat.assertFormatted(out);
		assertThat(Files.readString(out).replaceAll("\\s+// ", " ")).contains(
				"several organization roles are named \"auditor\" (ids 8132, 9000)"
		).doesNotContain("unheld");
		assertThat(
				PklConfigLoader.load(out)
						.organizations()
						.get("my-org").organizationRoles
		).containsOnlyKeys("security_manager");
	}

	/** A token without owner rights gets the profile and little else. */
	@Test
	void whatGitHubShowsOnlyToAnOwnerIsNotedAndNotWritten(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganization();
		stubRepository();
		stubFor(GraphQlStub.atDefaults());
		stubFor(get(urlPathEqualTo("/orgs/my-org")).willReturn(okJson("""
				{"login": "my-org", "description": "Widgets, Inc.",
				 "has_organization_projects": true,
				 "has_repository_projects": true}
				""")));
		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("export.pkl");

		assertThat(ExportRunner.run(client, List.of("my-org"), out, SCHEMA))
				.isZero();

		PklFormat.assertFormatted(out);
		assertThat(Files.readString(out)).contains(
				"description = \"Widgets, Inc.\"",
				"// org_settings: GitHub shows what members may do only to an owner"
		)
				.doesNotContain(
						"defaultRepositoryPermission",
						"membersCan",
						"secretScanningPushProtectionCustomLink",
						"billingEmail",
						"defaultRepositoryBranch"
				);
		assertThat(
				PklConfigLoader.load(out)
						.organizations()
						.get("my-org").managed.groups
		).containsExactly(Drifty.OrgGroupName.ORG_SETTINGS);
		assertThat(problems(checkFile(client, out))).isEmpty();
	}

	@Test
	void anUnknownDefaultPermissionIsNotedAndComparedOnceDeclared(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganization();
		stubRepository();
		stubFor(GraphQlStub.atDefaults());
		stubFor(get(urlPathEqualTo("/orgs/my-org")).willReturn(okJson("""
				{"login": "my-org", "default_repository_permission": "triage"}
				""")));
		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("export.pkl");

		assertThat(ExportRunner.run(client, List.of("my-org"), out, SCHEMA))
				.isZero();

		PklFormat.assertFormatted(out);
		String exported = Files.readString(out);
		String note = "// org_settings: drifty does not know";
		assertThat(exported).containsOnlyOnce(note)
				.doesNotContain("defaultRepositoryPermission");
		assertThat(problems(checkFile(client, out))).isEmpty();

		Files.writeString(
				out,
				exported.replace(
						note,
						"defaultRepositoryPermission = \"read\"\n" + note
				)
		);

		assertThat(problems(checkFile(client, out))).singleElement()
				.asString()
				.contains("default_repository_permission");
	}

	/** The schema refuses an empty list, so the file must not have one. */
	@Test
	void aWebhookWithoutEventsLeavesItsGroupUnmanaged(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganization();
		stubRepository();
		stubFor(GraphQlStub.atDefaults());
		for (String hooks : List
				.of("/orgs/my-org/hooks", "/repos/my-org/widget/hooks")) {
			stubFor(get(urlPathEqualTo(hooks)).willReturn(okJson("""
					[{"id": 7, "name": "web", "active": true, "events": [],
					  "config": {"url": "https://example.com/none"},
					  "updated_at": "2024-01-01T00:00:00Z"}]
					""")));
		}
		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("export.pkl");

		assertThat(ExportRunner.run(client, List.of("my-org"), out, SCHEMA))
				.isZero();

		PklFormat.assertFormatted(out);
		assertThat(Files.readString(out)).contains(
				"// org_webhooks: no event is set on GitHub for",
				"// webhooks: no event is set on GitHub for"
		);
		var org = PklConfigLoader.load(out).organizations().get("my-org");
		assertThat(org.managed.groups)
				.containsExactly(Drifty.OrgGroupName.ORG_WEBHOOKS);
		assertThat(problems(checkFile(client, out))).isEmpty();
	}

	@Test
	void webhooksThatDifferOnlyInTheQueryLoadAndCheckClean(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		assertTwoWebhooksRoundTrip(
				wm,
				dir,
				"https://example.com/hook?token=one",
				"https://example.com/hook?token=two",
				"example.com/hook (id 7)",
				"example.com/hook (id 8)"
		);
	}

	@Test
	void ofTwoWebhooksWithOneUrlTheFirstIsExportedAndChecksClean(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		assertTwoWebhooksRoundTrip(
				wm,
				dir,
				"https://example.com/hook",
				"https://example.com/hook",
				"example.com/hook"
		);
	}

	@Test
	void webhooksWithUrlsJavaCannotTakeApartLoadAndCheckClean(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		assertTwoWebhooksRoundTrip(
				wm,
				dir,
				"https://example.com/hook?token=a|b",
				"https://my_ci.example.com/hook",
				"webhook",
				"my_ci.example.com/hook"
		);
	}

	private static void assertTwoWebhooksRoundTrip(
			WireMockRuntimeInfo wm,
			Path dir,
			String url,
			String otherUrl,
			String... keys
	) throws Exception {
		stubOrganization();
		stubRepository();
		stubFor(GraphQlStub.atDefaults());
		for (String hooks : List
				.of("/orgs/my-org/hooks", "/repos/my-org/widget/hooks")) {
			stubFor(get(urlPathEqualTo(hooks)).willReturn(okJson("""
					[{"id": 7, "name": "web", "active": true,
					  "events": ["push"], "config": {"url": "%s"},
					  "updated_at": "2024-01-01T00:00:00Z"},
					 {"id": 8, "name": "web", "active": true,
					  "events": ["release"], "config": {"url": "%s"},
					  "updated_at": "2024-01-01T00:00:00Z"}]
					""".formatted(url, otherUrl))));
		}
		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("export.pkl");

		assertThat(ExportRunner.run(client, List.of("my-org"), out, SCHEMA))
				.isZero();

		PklFormat.assertFormatted(out);
		var org = PklConfigLoader.load(out).organizations().get("my-org");
		assertThat(org.webhooks).containsOnlyKeys(keys);
		assertThat(org.repositories)
				.filteredOn(repository -> repository.name.equals("widget"))
				.singleElement()
				.satisfies(
						repository -> assertThat(repository.webhooks)
								.containsOnlyKeys(keys)
				);
		assertThat(org.managed.groups).isEmpty();
		assertThat(problems(checkFile(client, out))).isEmpty();
	}

	/**
	 * A check of the file does not read the limit, so nothing has to keep it
	 * out. An exclusion would hide the limit somebody declares later.
	 */
	@Test
	void aLimitTheExportCouldNotReadIsCheckedOnceDeclared(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubForbiddenPullRequestLimit();
		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("export.pkl");

		assertThat(ExportRunner.run(client, List.of("my-org"), out, SCHEMA))
				.isZero();

		PklFormat.assertFormatted(out);
		String exported = Files.readString(out);
		assertThat(exported).contains("// pull_request_limit: HTTP 403");
		assertThat(problems(checkFile(client, out))).isEmpty();

		String name = "name = \"widget\"";
		assertThat(exported).containsOnlyOnce(name);
		Files.writeString(
				out,
				exported.replace(
						name,
						name + "\npullRequestLimit { bypassUsers { \"octocat\" } }"
				)
		);

		assertThat(checkFile(client, out).repos())
				.filteredOn(entry -> entry.status() == CheckResult.Status.DRIFT)
				.singleElement()
				.satisfies(
						entry -> assertThat(entry.diffs()).singleElement()
								.asString()
								.contains(
										"unavailable: HTTP 403 for pull request limit"
								)
				);
	}

	/** An exclusion would hide the field somebody declares later. */
	@ParameterizedTest
	@MethodSource
	void aValueDriftyDoesNotKnowIsComparedOnceDeclared(
			String path,
			String answer,
			String note,
			String before,
			String declared,
			String drift,
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganization();
		stubRepository();
		stubFor(GraphQlStub.atDefaults());
		stubFor(
				get(urlPathEqualTo("/repos/my-org/widget" + path))
						.willReturn(okJson(answer))
		);
		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("export.pkl");

		assertThat(ExportRunner.run(client, List.of("my-org"), out, SCHEMA))
				.isZero();

		PklFormat.assertFormatted(out);
		String exported = Files.readString(out);
		assertThat(exported).contains(note).containsOnlyOnce(before);
		assertThat(problems(checkFile(client, out))).isEmpty();

		Files.writeString(out, exported.replace(before, declared));

		assertThat(problems(checkFile(client, out))).singleElement()
				.asString()
				.contains(drift);
	}

	static Stream<Arguments> aValueDriftyDoesNotKnowIsComparedOnceDeclared() {
		return Stream.of(
				Arguments.of(
						COPILOT_CODE_REVIEW,
						UNKNOWN_SEVERITY_FILTER,
						"// copilot_code_review: drifty does not know the severity filter",
						"reviewEffort = \"lite\"",
						"reviewEffort = \"lite\"; severityFilter = \"low\"",
						"copilot_code_review.severity_filter: want=low got=high_too"
				),
				Arguments.of(
						CODE_QUALITY,
						UNKNOWN_RUNNER,
						"// code_quality: drifty does not know the runner type arm",
						"aiFindings = \"on_push\"",
						"aiFindings = \"on_push\"; runnerType = \"standard\"",
						"code_quality.runner_type: want=standard got=arm"
				),
				Arguments.of(
						CODE_QUALITY,
						UNKNOWN_RUNNER.replace("configured", "paused"),
						"// code_quality: drifty does not know the state paused",
						"name = \"widget\"",
						"name = \"widget\"; codeQuality { enabled = true }",
						"code_quality.enabled: GitHub reports the state paused"
				)
		);
	}

	private static final String COPILOT_CODE_REVIEW = "/copilot/code-review/settings";
	private static final String UNKNOWN_SEVERITY_FILTER = """
			{"review_effort": {"configured": "lite", "effective": "lite"},
			 "available_review_efforts": ["lite", "balanced"],
			 "severity_filter": "high_too", "custom_instructions_enabled": true,
			 "mcp_enabled": true, "cross_repo_context_enabled": true}
			""";
	private static final String CODE_QUALITY = "/code-quality/setup";
	private static final String UNKNOWN_RUNNER = """
			{"state": "configured", "languages": ["go"], "runner_type": "arm",
			 "runner_label": null, "schedule": "weekly",
			 "ai_findings_option": "on_push"}
			""";

	/** The schema refuses the first, and has no form for the second. */
	@ParameterizedTest
	@CsvSource(
			delimiter = '|',
			quoteCharacter = '`',
			value = {
					"{\"Widget\": [\"/a\"], \"widget\": [\"/b\"]} | GitHub has rules for Widget, widget, which differ only in case",
					"{\"widget\": [{\"ifAnyMatch\": [\"/a\"]}]} | drifty does not know the form of a rule for widget" }
	)
	void aContentExclusionNoConfigCanDeclareIsANote(
			String answer,
			String note,
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganization();
		stubRepository();
		stubFor(GraphQlStub.atDefaults());
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/copilot/content_exclusion"))
						.willReturn(okJson(answer))
		);
		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("export.pkl");

		assertThat(ExportRunner.run(client, List.of("my-org"), out, SCHEMA))
				.isZero();

		assertThat(Files.readString(out).replace("\n    // ", " "))
				.contains("org_copilot_content_exclusion: " + note)
				.doesNotContain("copilotContentExclusion");
		assertThat(problems(checkFile(client, out))).isEmpty();
	}

	/** Here a check does compare what the export could not write. */
	@ParameterizedTest
	@CsvSource(
			quoteCharacter = '`',
			value = {
					"pull_request_limit, pullRequestLimit: PullRequestLimit, bypassUsers { \"octocat\" }",
					"copilot_code_review, copilotCodeReview: CopilotCodeReview, severityFilter = \"low\"",
					"code_quality, codeQuality: CodeQuality, runnerType = \"standard\"" }
	)
	void aSettingTheSchemaDeclaresIsLeftUnmanagedWhereItCouldNotBeRead(
			String group,
			String property,
			String declared,
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubForbiddenPullRequestLimit();
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/my-org/widget" + COPILOT_CODE_REVIEW
						)
				).willReturn(okJson(UNKNOWN_SEVERITY_FILTER))
		);
		stubFor(
				get(urlPathEqualTo("/repos/my-org/widget" + CODE_QUALITY))
						.willReturn(okJson(UNKNOWN_RUNNER))
		);
		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("export.pkl");
		String undeclared = property + " = new {}";
		String original = Files.readString(Path.of(SCHEMA));
		assertThat(original).containsOnlyOnce(undeclared);
		Path schema = Files.writeString(
				dir.resolve("schema.pkl"),
				original.replace(
						undeclared,
						property + " = new { " + declared + " }"
				)
		);

		assertThat(
				ExportRunner
						.run(client, List.of("my-org"), out, schema.toString())
		).isZero();

		assertThat(
				PklConfigLoader.load(out)
						.organizations()
						.get("my-org").repositories
		).filteredOn(repository -> "widget".equals(repository.name))
				.singleElement()
				.satisfies(
						repository -> assertThat(repository.managed.groups)
								.extracting(Drifty.GroupName::toString)
								.containsExactly(group)
				);
		assertThat(problems(checkFile(client, out))).isEmpty();
	}

	/** GraphQL answers it, with every other setting of the repository. */
	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void anIssueCreationPolicyDriftyDoesNotKnowIsLeftUnmanagedOnlyWhereTheSchemaHasOne(
			boolean declared,
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganization();
		stubRepository();
		String answer = GraphQlStub.sections(null, null, null, true);
		assertThat(answer).contains("\"ALL\"");
		stubFor(GraphQlStub.answering(answer.replace("\"ALL\"", "\"NOBODY\"")));
		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("export.pkl");
		String unset = "issueCreationPolicy: IssueCreationPolicy?";
		String original = Files.readString(Path.of(SCHEMA));
		assertThat(original).containsOnlyOnce(unset);
		Path schema = Files.writeString(
				dir.resolve("schema.pkl"),
				original.replace(unset, unset + (declared ? " = \"all\"" : ""))
		);

		assertThat(
				ExportRunner
						.run(client, List.of("my-org"), out, schema.toString())
		).isZero();

		PklFormat.assertFormatted(out);
		String exported = Files.readString(out);
		assertThat(exported).contains(
				"// issue_creation_policy: drifty does not know the policy NOBODY"
		);
		assertThat(exported.contains("managed {")).isEqualTo(declared);
		assertThat(problems(checkFile(client, out))).isEmpty();
		if (declared) {
			return;
		}

		String name = "name = \"widget\"";
		Files.writeString(
				out,
				exported.replace(name, name + "; issueCreationPolicy = \"all\"")
		);

		assertThat(problems(checkFile(client, out))).singleElement()
				.asString()
				.contains("issue_creation_policy: want=all got=NOBODY");
	}

	private static final String[] RUNNERS_NO_CONFIG_CAN_DECLARE = {
			"""
					{"runner_type": "larger", "runner_labels": ["xl"], "runner_group": null}
					""",
			"""
					{"runner_type": "labeled", "runner_labels": ["linux", "x64"], "runner_group": null}
					""",
			"""
					{"runner_type": "labeled", "runner_labels": [], "runner_group": null}
					""" };

	/** On a private repository, since GitHub ignores the runner elsewhere. */
	@ParameterizedTest
	@FieldSource("RUNNERS_NO_CONFIG_CAN_DECLARE")
	void aRunnerTheConfigCannotExpressIsComparedOnceDeclared(
			String answer,
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubPersonalAccount("private");
		stubDependabotRunner(answer);
		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("export.pkl");

		assertThat(ExportRunner.run(client, List.of("solo"), out, SCHEMA))
				.isZero();

		PklFormat.assertFormatted(out);
		String exported = Files.readString(out);
		String name = "name = \"sketch\"";
		assertThat(exported).contains(
				"// dependabot_runner: the config cannot express what GitHub reports"
		).doesNotContain("dependabotRunner", "managed").containsOnlyOnce(name);
		assertThat(problems(checkFile(client, out))).isEmpty();

		Files.writeString(
				out,
				exported.replace(
						name,
						name + "\ndependabotRunner { runnerType = \"standard\" }"
				)
		);

		assertThat(problems(checkFile(client, out))).singleElement()
				.asString()
				.contains("dependabot_runner.runner_type: want=standard");
	}

	/** The file would inherit the schema's runner, and a check find drift. */
	@ParameterizedTest
	@FieldSource("RUNNERS_NO_CONFIG_CAN_DECLARE")
	void aRunnerTheConfigCannotExpressIsLeftUnmanagedWhereTheSchemaHasOne(
			String answer,
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubPersonalAccount("private");
		stubDependabotRunner(answer);
		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("export.pkl");
		String unset = "dependabotRunner: DependabotRunner?";
		String original = Files.readString(Path.of(SCHEMA));
		assertThat(original).containsOnlyOnce(unset);
		Path schema = Files.writeString(
				dir.resolve("schema.pkl"),
				original.replace(
						unset,
						unset + " = new { runnerType = \"standard\" }"
				)
		);

		assertThat(
				ExportRunner
						.run(client, List.of("solo"), out, schema.toString())
		).isZero();

		assertThat(PklConfigLoader.load(out).users().get("solo").repositories)
				.singleElement()
				.satisfies(
						repository -> assertThat(repository.managed.groups)
								.containsExactly(
										Drifty.GroupName.DEPENDABOT_RUNNER
								)
				);
		assertThat(problems(checkFile(client, out))).isEmpty();
	}

	/** The policies by themselves, under the ids 1 and up. */
	private static void stubActionsPolicies(String... policies) {
		stubPolicies("/repos/my-org/widget/actions/policies", policies);
	}

	private static void stubOrgActionsPolicies(String... policies) {
		stubPolicies("/orgs/my-org/actions/policies", policies);
	}

	private static void stubPolicies(String path, String... policies) {
		stubFor(
				get(urlPathEqualTo(path)).willReturn(
						okJson(
								"{\"total_count\": " + policies.length
										+ ", \"policies\": ["
										+ String.join(",", policies) + "]}"
						)
				)
		);
		for (int i = 0; i < policies.length; i++) {
			stubFor(
					get(urlPathEqualTo(path + "/" + (i + 1)))
							.willReturn(okJson(policies[i]))
			);
		}
	}

	private static void stubDependabotRunner(String answer) {
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/solo/sketch/dependabot/runner-settings"
						)
				).willReturn(okJson(answer))
		);
	}

	private static void stubForbiddenPullRequestLimit() {
		stubOrganization();
		stubRepository();
		stubFor(GraphQlStub.atDefaults());
		for (String path : List.of("creation-cap", "bypass-list")) {
			stubFor(
					get(
							urlPathEqualTo(
									"/repos/my-org/widget/interaction-limits/pulls/"
											+ path
							)
					).willReturn(aResponse().withStatus(403).withBody("""
							{"message": "Forbidden"}
							"""))
			);
		}
	}

	private static CheckResult checkFile(GitHubClient client, Path file)
			throws Exception {
		return checkWithoutState(PklConfigLoader.load(file), client);
	}

	/**
	 * A bypass list GitHub withholds is a group the export could not read. An
	 * exported ruleset without the list would say "nobody", and a later
	 * {@code --fix} with a stronger token would remove everyone on it. Both
	 * shapes are here: GraphQL's null per actor and REST's missing field.
	 */
	@Test
	void aWithheldBypassListLeavesTheRulesetsUnmanaged(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganization();
		stubRepository();
		stubFor(GraphQlStub.answering(GraphQlStub.sections("""
				{
				  "databaseId": 42, "name": "main-rules",
				  "target": "BRANCH", "enforcement": "ACTIVE",
				  "source": {"__typename": "Repository"},
				  "bypassActors": {"nodes": [null]},
				  "rules": {"nodes": []}
				}
				""", null, null, true)));
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/rulesets/2")).willReturn(
						okJson(
								"""
										{"id": 2, "name": "protect-owned", "target": "branch",
										 "enforcement": "active",
										 "conditions": {"repository_name": {"include": ["~ALL"]}},
										 "source_type": "Organization", "rules": []}
										"""
						)
				)
		);

		GitHubClient client = new GitHubClient(
				wm.getHttpBaseUrl(),
				"test-token"
		);
		Path out = dir.resolve("export.pkl");

		assertThat(ExportRunner.run(client, List.of("my-org"), out, SCHEMA))
				.isZero();

		PklFormat.assertFormatted(out);
		String exported = Files.readString(out);
		assertThat(exported.replaceAll("\\s*\n\\s*// ", " "))
				.contains("withholds the bypass list of main-rules")
				.contains("withholds the bypass list of protect-owned");
		var org = PklConfigLoader.load(out).organizations().get("my-org");
		assertThat(org.managed.groups)
				.containsExactly(Drifty.OrgGroupName.ORG_RULESETS);
		assertThat(org.repositories)
				.filteredOn(repository -> "widget".equals(repository.name))
				.singleElement()
				.satisfies(
						repository -> assertThat(repository.managed.groups)
								.containsExactly(Drifty.GroupName.RULESETS)
				);
	}

	/**
	 * A rule the schema cannot express is a part of the group the export has no
	 * value for, so the group is left unmanaged with a note naming the rule,
	 * and the file still checks clean.
	 */
	@Test
	void anUnknownRuleLeavesTheRulesetsUnmanaged(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganization();
		stubRepository();
		stubFor(GraphQlStub.answering(GraphQlStub.sections("""
				{
				  "databaseId": 42, "name": "main-rules",
				  "target": "BRANCH", "enforcement": "ACTIVE",
				  "source": {"__typename": "Repository"},
				  "bypassActors": {"nodes": []},
				  "rules": {"nodes": [{"type": "SECRET_SCANNING"}]}
				}
				""", null, null, true)));
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/rulesets/2")).willReturn(
						okJson(
								"""
										{"id": 2, "name": "protect-owned", "target": "branch",
										 "enforcement": "active",
										 "conditions": {"repository_name": {"include": ["~ALL"]}}, "bypass_actors": [],
										 "source_type": "Organization",
										 "rules": [{"type": "secret_scanning"}]}
										"""
						)
				)
		);

		String exported = exportLeavingRulesetsUnmanaged(wm, dir);
		assertThat(exported).contains(
				"drifty does not know a rule of main-rules (secret_scanning)"
		)
				.contains(
						"drifty does not know a rule of protect-owned (secret_scanning)"
				);
	}

	/** The policy it can declare is written, and nothing is checked. */
	@Test
	void anActionsPolicyWithoutAnActorLeavesThePoliciesUnmanaged(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganization();
		stubRepository();
		stubActionsPolicies(
				"""
						{"id": 1, "name": "admins", "source_type": "Repository", "enforcement": "active",
						 "conditions": {"workflow_path": {"include": ["~ALL"], "exclude": []}},
						 "rules": [{"type": "restrict_actions_actors", "parameters": {"allowed_actors": []}}]}
						""",
				"""
						{"id": 2, "name": "lock", "source_type": "Repository", "enforcement": "active",
						 "conditions": {"workflow_path": {"include": ["~ALL"], "exclude": []}},
						 "rules": [{"type": "require_lockfile"}]}
						"""
		);
		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("export.pkl");

		assertThat(ExportRunner.run(client, List.of("my-org"), out, SCHEMA))
				.isZero();

		PklFormat.assertFormatted(out);
		assertThat(Files.readString(out).replaceAll("\\s*\\R\\s*// ", " "))
				.contains("actions_policies: ", "admins")
				.contains("it allows nobody");
		assertThat(
				PklConfigLoader.load(out)
						.organizations()
						.get("my-org").repositories
		).filteredOn(repository -> "widget".equals(repository.name))
				.singleElement()
				.satisfies(repository -> {
					assertThat(repository.actionsPolicies)
							.containsOnlyKeys("lock");
					assertThat(repository.managed.groups)
							.contains(Drifty.GroupName.ACTIONS_POLICIES);
				});
		assertThat(problems(checkFile(client, out))).isEmpty();
	}

	private static String selectedRepositories(String ids) {
		return """
				{"id": 3, "name": "protect-selected", "target": "branch",
				 "enforcement": "active", "source_type": "Organization",
				 "conditions": {"ref_name": {"include": ["~ALL"], "exclude": []},
				                "repository_id": {"repository_ids": [%s]}},
				 "rules": [], "bypass_actors": []}
				"""
				.formatted(ids);
	}

	/** Without the note the file would not say that the ruleset exists. */
	@Test
	void aRulesetForARepositoryTheTokenCannotSeeIsLeftOut(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganization();
		stubRepository();
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/rulesets/3"))
						.willReturn(okJson(selectedRepositories("1, 99")))
		);
		GitHubClient client = new GitHubClient(
				wm.getHttpBaseUrl(),
				"test-token"
		);
		Path out = dir.resolve("export.pkl");

		assertThat(ExportRunner.run(client, List.of("my-org"), out, SCHEMA))
				.isZero();

		PklFormat.assertFormatted(out);
		assertThat(
				Files.readString(out).replaceAll("\\s*\n\\s*// ", " ")
		).contains(
				"left out the ruleset protect-selected: it covers repositories that are deleted or not visible to drifty's token, by id [99]"
		);
		var org = PklConfigLoader.load(out).organizations().get("my-org");
		assertThat(org.managed.groups)
				.containsExactly(Drifty.OrgGroupName.ORG_RULESETS);
		assertThat(org.rulesets)
				.containsOnlyKeys("protect-main", "protect-owned");
		assertThat(problems(checkFile(client, out))).isEmpty();
	}

	@Test
	void anUnknownBypassActorLeavesTheRulesetsUnmanaged(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganization();
		stubRepository();
		stubFor(GraphQlStub.answering(GraphQlStub.sections("""
				{
				  "databaseId": 42, "name": "main-rules",
				  "target": "BRANCH", "enforcement": "ACTIVE",
				  "source": {"__typename": "Repository"},
				  "bypassActors": {"nodes": [
				    {"bypassMode": "ALWAYS", "enterpriseOwner": true}]},
				  "rules": {"nodes": []}
				}
				""", null, null, true)));
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/rulesets/2")).willReturn(
						okJson(
								"""
										{"id": 2, "name": "protect-owned", "target": "branch",
										 "enforcement": "active",
										 "conditions": {"repository_name": {"include": ["~ALL"]}}, "rules": [],
										 "source_type": "Organization",
										 "bypass_actors": [{"actor_id": 42,
										   "actor_type": "EnterpriseRole", "bypass_mode": "always"}]}
										"""
						)
				)
		);

		assertThat(exportLeavingRulesetsUnmanaged(wm, dir)).contains(
				"drifty does not know a bypass actor of main-rules (EnterpriseOwner:null:always)"
		)
				.contains(
						"drifty does not know a bypass actor of protect-owned (EnterpriseRole:42:always)"
				);
	}

	@Test
	void aTeamsCustomRoleIsExportedAsOne(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganization();
		stubRepository();
		stubFor(
				GraphQlStub
						.answering(GraphQlStub.sections(null, null, null, true))
		);
		stubFor(
				get(urlPathEqualTo("/repos/my-org/widget/teams")).willReturn(
						okJson(
								"""
										[{"slug": "sec", "permission": "security-reviewer", "access_source": "direct",
										  "permissions": {"pull": true, "triage": false, "push": false,
										                  "maintain": false, "admin": false}}]
										"""
						)
				)
		);
		GitHubClient client = new GitHubClient(
				wm.getHttpBaseUrl(),
				"test-token"
		);
		Path out = dir.resolve("export.pkl");

		assertThat(ExportRunner.run(client, List.of("my-org"), out, SCHEMA))
				.isZero();

		PklFormat.assertFormatted(out);
		assertThat(Files.readString(out).replaceAll("\n *// ", " "))
				.contains("teamCustomRoles")
				.doesNotContain("teamPermissions");
		DriftyConfig config = PklConfigLoader.load(out);
		assertThat(config.organizations().get("my-org").repositories)
				.filteredOn(repository -> "widget".equals(repository.name))
				.singleElement()
				.satisfies(
						repository -> assertThat(repository.managed.groups)
								.isEmpty()
				);
		assertThat(problems(checkOf(config, client))).isEmpty();
	}

	/** The exported file on one line per note, after a check of it. */
	private static String exportLeavingRulesetsUnmanaged(
			WireMockRuntimeInfo wm,
			Path dir
	) throws Exception {
		GitHubClient client = new GitHubClient(
				wm.getHttpBaseUrl(),
				"test-token"
		);
		Path out = dir.resolve("export.pkl");
		assertThat(ExportRunner.run(client, List.of("my-org"), out, SCHEMA))
				.isZero();
		PklFormat.assertFormatted(out);

		DriftyConfig config = PklConfigLoader.load(out);
		var org = config.organizations().get("my-org");
		assertThat(org.managed.groups)
				.containsExactly(Drifty.OrgGroupName.ORG_RULESETS);
		assertThat(org.repositories)
				.filteredOn(repository -> "widget".equals(repository.name))
				.singleElement()
				.satisfies(
						repository -> assertThat(repository.managed.groups)
								.containsExactly(Drifty.GroupName.RULESETS)
				);
		assertThat(problems(checkOf(config, client))).isEmpty();
		return Files.readString(out).replaceAll("\\s*\n\\s*// ", " ");
	}

	private static CheckResult checkOf(DriftyConfig config, GitHubClient client)
			throws Exception {
		return checkWithoutState(config, client);
	}

	/**
	 * No config can declare a rule for a pattern, so exporting the other
	 * protections as managed would give a file that drifts on every run.
	 */
	@Test
	void aProtectionRuleForAPatternLeavesBranchProtectionUnmanaged(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganization();
		stubRepository();
		stubFor(
				GraphQlStub.answering(
						GraphQlStub.sections(
								null,
								"""
										{"pattern": "main", "matchingRefs": {"nodes": [{"name": "main"}]}},
										{"pattern": "release/*", "matchingRefs": {"nodes": []}},
										{"pattern": "hotfix/*", "matchingRefs": {"nodes": [{"name": "hotfix/1"}]}}
										""",
								null,
								true
						)
				)
		);
		Path out = dir.resolve("export.pkl");

		assertThat(
				ExportRunner.run(
						new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
						List.of("my-org"),
						out,
						SCHEMA
				)
		).isZero();

		PklFormat.assertFormatted(out);
		assertThat(Files.readString(out).replaceAll("\\s*\n\\s*// ", " "))
				.contains("[\"main\"]")
				.contains(
						"classic protection rules for hotfix/*, release/* are for a pattern"
				)
				.contains(
						"Drop branch_protection from managed to have drifty manage the protections of single branches above"
				)
				.contains(
						"drifty could not export these groups in full; leaving them unmanaged"
				)
				.doesNotContain("[\"hotfix/1\"]");
		assertThat(
				PklConfigLoader.load(out)
						.organizations()
						.get("my-org").repositories
		).filteredOn(repository -> "widget".equals(repository.name))
				.singleElement()
				.satisfies(
						repository -> assertThat(repository.managed.groups)
								.containsExactly(
										Drifty.GroupName.BRANCH_PROTECTION
								)
				);
	}

	/** REST says true while there is a bypass list, and GraphQL false. */
	@Test
	void aForcePushBypassListIsNotExportedAsAllowedForcePushes(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganization();
		stubRepository();
		stubFor(
				GraphQlStub.answering(
						GraphQlStub.sections(
								null,
								"""
										{"pattern": "main", "matchingRefs": {"nodes": [{"name": "main"}]},
										 "bypassForcePushAllowances": {"totalCount": 1},
										 "requiresStatusChecks": true,
										 "requiredStatusChecks": [{"context": "ci", "app": null}]}
										""",
								null,
								true
						)
				)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/my-org/widget/branches/main/protection"
						)
				).willReturn(okJson("""
						{"allow_force_pushes": {"enabled": true},
						 "required_status_checks": {"strict": false,
						  "checks": [{"context": "ci", "app_id": 99}]}}
						"""))
		);
		Path out = dir.resolve("export.pkl");

		assertThat(
				ExportRunner.run(
						new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
						List.of("my-org"),
						out,
						SCHEMA
				)
		).isZero();

		assertThat(Files.readString(out)).contains("[\"main\"]", "99")
				.doesNotContain("allowForcePushes");
	}

	/**
	 * Every diff, plus an ERROR's message and a MISSING entry's name, since
	 * neither of those carry a diff of its own but both mean the round trip
	 * failed just as much as a DRIFT would.
	 */
	private static List<String> problems(CheckResult result) {
		List<String> problems = new ArrayList<>();
		for (CheckResult.Entry entry : result.orgs()) {
			problems.addAll(problemsFor(entry));
		}
		for (CheckResult.Entry entry : result.repos()) {
			problems.addAll(problemsFor(entry));
		}
		return problems;
	}

	private static List<String> problemsFor(CheckResult.Entry entry) {
		var problems = new ArrayList<String>();
		problems.addAll(entry.diffs());
		if (entry.status() == CheckResult.Status.ERROR) {
			problems.add(entry.name() + ": ERROR: " + entry.error());
		}
		if (entry.status() == CheckResult.Status.MISSING) {
			problems.add(entry.name() + ": MISSING");
		}
		// UNKNOWN is a repository GitHub has that the config never names —
		// exactly what happens to one the export could not fetch details
		// for: it becomes a note in the listing rather than an entry, so the
		// round trip's own config omits it too. That is real information
		// this test exists to catch, not something to wave through the way
		// skipping this status did.
		if (entry.status() == CheckResult.Status.UNKNOWN) {
			problems.add(entry.name() + ": UNKNOWN");
		}
		return problems;
	}

	/**
	 * The same property for a personal account, which reaches none of the code
	 * above: its repositories come from {@code /user/repos} rather than an
	 * organization listing, and the file nests them under {@code users} instead
	 * of {@code organizations}. Two repository reads are skipped as well —
	 * {@code /teams} and {@code /properties/values} answer 404 on a user-owned
	 * repository whatever the token can do — so a config naming either would be
	 * one drifty could not satisfy.
	 * <p>
	 * One repository off its defaults in one field is enough: everything
	 * between the listing and the file is the same code the organization test
	 * above already drives. It is private in one run, for the settings GitHub
	 * has only there.
	 */
	@ParameterizedTest
	@ValueSource(strings = { "public", "private" })
	void aPersonalAccountsExportReportsNoDriftEither(
			String visibility,
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubPersonalAccount(visibility);

		GitHubClient client = new GitHubClient(
				wm.getHttpBaseUrl(),
				"test-token"
		);
		Path out = dir.resolve("export.pkl");

		assertThat(ExportRunner.run(client, List.of("solo"), out, SCHEMA))
				.isZero();

		PklFormat.assertFormatted(out);
		if (visibility.equals("private")) {
			assertThat(Files.readString(out))
					.contains("actionsAccessLevel = \"user\"")
					.contains("runnerLabel = \"linux\"")
					.doesNotContain("runnerGroup")
					.contains("runWorkflows = true")
					.contains("sendSecretsAndVariables = true")
					.contains("requireApproval = true")
					.doesNotContain("sendWriteTokens");
		}

		DriftyConfig config = PklConfigLoader.load(out);
		assertThat(config.users()).containsOnlyKeys("solo");
		assertThat(config.users().get("solo").repositories).allSatisfy(
				repository -> assertThat(repository.managed.groups).isEmpty()
		);

		CheckResult result = checkWithoutState(config, client);

		assertThat(problems(result)).isEmpty();
		assertThat(result.hasDrift()).isFalse();
	}

	/** As the first run after an export: no value, and no state file. */
	private static CheckResult checkWithoutState(
			DriftyConfig config,
			GitHubClient client
	) throws Exception {
		return run(false, config, client);
	}

	private static CheckResult run(
			boolean fix,
			DriftyConfig config,
			GitHubClient client
	) throws Exception {
		assertThat(GitHubCheck.unknownSecretErrors(config, Map.of())).isEmpty();
		var state = new DriftyState();
		return GitHubCheck.check(
				config,
				client,
				GitHubCheck.organizationChecker(
						config,
						client,
						fix,
						Map.of(),
						state
				),
				GitHubCheck
						.repositoryChecker(config, client, fix, Map.of(), state)
		);
	}

	// ─── Stubs ────────────────────────────────────────────────────────────

	/**
	 * The one query {@code fetchState} sends, answered with a repository
	 * ruleset, a branch protection and a direct collaborator. These three
	 * groups are reachable only through GraphQL — the REST reads they replaced
	 * are gone — so a fixture that stubs the endpoints and leaves this at
	 * {@code atDefaults()} exercises none of them.
	 */
	/**
	 * Ruleset 42 as REST answers it: GraphQL names its dismissal actors and
	 * reviewers by node id, so the reader asks for it again. It also carries
	 * the four review rules, whose floats have to come back as Pkl Floats.
	 */
	private static final String MAIN_RULES_REST = """
			{"id": 42, "name": "main-rules", "target": "branch",
			 "enforcement": "active", "source_type": "Repository",
			 "conditions": {"ref_name": {"include": ["~DEFAULT_BRANCH"], "exclude": []}},
			 "bypass_actors": [],
			 "rules": [
			   {"type": "required_linear_history"},
			   {"type": "non_fast_forward"},
			   {"type": "pull_request", "parameters": {
			     "required_approving_review_count": 1,
			     "dismiss_stale_reviews_on_push": false,
			     "require_code_owner_review": false,
			     "require_last_push_approval": false,
			     "required_review_thread_resolution": false,
			     "allowed_merge_methods": ["merge", "squash", "rebase"],
			     "dismissal_restriction": {"enabled": true,
			       "allowed_actors": [{"id": 7, "type": "Team"}]},
			     "required_reviewers": [{"file_patterns": ["src/**"],
			       "minimum_approvals": 1, "reviewer": {"id": 8, "type": "Team"}}]
			   }},
			   {"type": "code_quality", "parameters": {"severity": "warnings"}},
			   {"type": "code_coverage", "parameters": {
			     "max_coverage_drop": 2.5, "minimum_coverage": 80}},
			   {"type": "copilot_code_review", "parameters": {
			     "review_on_push": true, "review_draft_pull_requests": false}},
			   {"type": "license_compliance_scanning"}
			 ]}
			""";

	private static final String REPOSITORY_GRAPHQL = GraphQlStub.sections(
			"""
					{
					  "databaseId": 42, "name": "main-rules",
					  "target": "BRANCH", "enforcement": "ACTIVE",
					  "source": {"__typename": "Repository"},
					  "conditions": {"refName": {"include": ["~DEFAULT_BRANCH"], "exclude": []}},
					  "bypassActors": {"nodes": []},
					  "rules": {"nodes": [
					    {"type": "REQUIRED_LINEAR_HISTORY", "parameters": null},
					    {"type": "NON_FAST_FORWARD", "parameters": null},
					    {"type": "PULL_REQUEST", "parameters": {
					      "__typename": "PullRequestParameters",
					      "requiredApprovingReviewCount": 1,
					      "dismissalRestriction": {"enabled": true},
					      "requiredReviewers": [{"minimumApprovals": 1}]
					    }}
					  ]}
					},
					{
					  "databaseId": 43, "name": "release-tags",
					  "target": "TAG", "enforcement": "EVALUATE",
					  "source": {"__typename": "Repository"},
					  "conditions": {"refName": {"include": ["refs/tags/v*"], "exclude": ["refs/tags/v0*"]}},
					  "bypassActors": {"nodes": []},
					  "rules": {"nodes": [
					    {"type": "TAG_NAME_PATTERN", "parameters": {
					      "name": "semver", "negate": false, "operator": "STARTS_WITH", "pattern": "v"
					    }},
					    {"type": "COMMITTER_EMAIL_PATTERN", "parameters": {
					      "name": "CORP", "negate": true, "operator": "ENDS_WITH", "pattern": "@example.com"
					    }},
					    {"type": "CODE_SCANNING", "parameters": {"codeScanningTools": [
					      {"tool": "CodeQL", "alertsThreshold": "NONE", "securityAlertsThreshold": "MEDIUM_OR_HIGHER"}
					    ]}},
					    {"type": "PULL_REQUEST", "parameters": {"allowedMergeMethods": ["SQUASH"]}}
					  ]}
					},
					{
					  "databaseId": 44, "name": "no-binaries",
					  "target": "PUSH", "enforcement": "ACTIVE",
					  "source": {"__typename": "Repository"},
					  "conditions": null,
					  "bypassActors": {"nodes": []},
					  "rules": {"nodes": [
					    {"type": "FILE_PATH_RESTRICTION", "parameters": {"restrictedFilePaths": ["secrets/*"]}},
					    {"type": "MAX_FILE_PATH_LENGTH", "parameters": {"maxFilePathLength": 255}},
					    {"type": "FILE_EXTENSION_RESTRICTION", "parameters": {"restrictedFileExtensions": [".exe"]}},
					    {"type": "MAX_FILE_SIZE", "parameters": {"maxFileSize": 100}}
					  ]}
					}
					""",
			"""
					{
					  "pattern": "release/1",
					  "matchingRefs": {"nodes": [{"name": "release/1"}]},
					  "requiresCommitSignatures": true,
					  "isAdminEnforced": true, "requiresLinearHistory": true,
					  "requiresStatusChecks": false, "requiresApprovingReviews": true,
					  "restrictsReviewDismissals": true,
					  "reviewDismissalAllowances": {"nodes": []},
					  "bypassPullRequestAllowances": {"nodes": []},
					  "restrictsPushes": true, "pushAllowances": {"nodes": []},
					  "allowsForcePushes": false,
					  "requiresConversationResolution": true
					}
					""",
			"""
					{"permission": "MAINTAIN", "node": {"login": "carol"}},
					{"permission": "READ", "node": {"login": "dave"}}
					""",
			true,
			"main.yaml",
			"legacy.yaml",
			"upstream.yaml"
	);

	/**
	 * An organization with a non-default {@code description}, a check-only
	 * setting drifty can report but never write
	 * ({@code twoFactorRequirementEnabled}), one team, one ruleset with a
	 * {@code pullRequest} rule, and one webhook. Every other field matches
	 * {@code config/drifty.pkl}'s defaults, so only the fields named above are
	 * expected to appear in the exported file.
	 */
	/**
	 * One organization-owned configuration, off GitHub's defaults in every
	 * field {@code config/drifty.pkl} declares, plus the two sub-option objects
	 * the schema leaves nullable. A configuration set to the schema's defaults
	 * would round-trip as an empty body and prove nothing about the toggles.
	 */
	private static final String CODE_SECURITY_CONFIGURATIONS = """
			[
			  {
			    "id": 3,
			    "target_type": "organization",
			    "name": "baseline",
			    "description": "The one every repository gets",
			    "advanced_security": "enabled",
			    "dependency_graph": "enabled",
			    "dependency_graph_autosubmit_action": "enabled",
			    "dependency_graph_autosubmit_action_options": {"labeled_runners": true},
			    "dependabot_alerts": "enabled",
			    "dependabot_security_updates": "enabled",
			    "dependabot_delegated_alert_dismissal": "enabled",
			    "dependabot_reachability": "enabled",
			    "code_scanning_default_setup": "enabled",
			    "code_scanning_default_setup_options": {
			      "runner_type": "labeled", "runner_label": "code-scanning"
			    },
			    "code_scanning_options": {"allow_advanced": true},
			    "code_scanning_delegated_alert_dismissal": "enabled",
			    "secret_scanning": "enabled",
			    "secret_scanning_push_protection": "enabled",
			    "secret_scanning_delegated_bypass": "enabled",
			    "secret_scanning_delegated_bypass_options": {
			      "reviewers": [{"security_configuration_id": 3, "reviewer_id": 1, "reviewer_type": "TEAM"}]
			    },
			    "secret_scanning_validity_checks": "enabled",
			    "secret_scanning_non_provider_patterns": "enabled",
			    "secret_scanning_generic_secrets": "enabled",
			    "secret_scanning_generic_secrets_push_protection": "enabled",
			    "secret_scanning_delegated_alert_dismissal": "enabled",
			    "secret_scanning_extended_metadata": "enabled",
			    "private_vulnerability_reporting": "enabled",
			    "enforcement": "unenforced"
			  },
			  {
			    "id": 4,
			    "target_type": "organization",
			    "name": "nobody may bypass",
			    "advanced_security": "disabled",
			    "enforcement": "enforced",
			    "secret_scanning_delegated_bypass_options": {"reviewers": []}
			  },
			  {"id": 17, "target_type": "global", "name": "GitHub recommended"}
			]
			""";

	private static void stubOrganization() {
		stubFor(get(urlPathEqualTo("/orgs/my-org")).willReturn(okJson("""
				{
				  "login": "my-org",
				  "description": "Widgets, Inc.",
				  "billing_email": "billing@my-org.example",
				  "default_repository_permission": "read",
				  "default_repository_branch": "main",
				  "has_organization_projects": true,
				  "has_repository_projects": true,
				  "members_can_create_repositories": true,
				  "members_can_create_public_repositories": true,
				  "members_can_create_private_repositories": true,
				  "members_can_create_pages": true,
				  "members_can_create_public_pages": true,
				  "members_can_create_private_pages": true,
				  "members_can_delete_repositories": true,
				  "members_can_change_repo_visibility": true,
				  "members_can_invite_outside_collaborators": true,
				  "members_can_create_teams": true,
				  "members_can_view_dependency_insights": true,
				  "readers_can_create_discussions": true,
				  "two_factor_requirement_enabled": true
				}
				""")));
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/actions/permissions"))
						.willReturn(okJson("""
								{
								  "enabled_repositories": "selected",
								  "allowed_actions": "selected"
								}
								"""))
		);
		// Both "selected" modes, each of which hangs a second listing off the
		// permissions read — the allow-list and the repository selection.
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/actions/permissions/selected-actions"
						)
				).willReturn(okJson("""
						{
						  "github_owned_allowed": false,
						  "verified_allowed": true,
						  "patterns_allowed": ["my-org/*"]
						}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/actions/permissions/repositories"
						)
				).willReturn(
						okJson(
								"""
										{"repositories": [{"id": 1, "name": "widget", "archived": false}]}
										"""
						)
				)
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/actions/permissions/workflow"))
						.willReturn(okJson("""
								{
								  "default_workflow_permissions": "write",
								  "can_approve_pull_request_reviews": true
								}
								"""))
		);
		stubOrgActionsPolicies(
				"""
						{"id": 1, "name": "say \\"hi\\"", "source_type": "Organization", "enforcement": "evaluate",
						 "conditions": {"workflow_path": {"include": [".github/workflows/ci.yaml"], "exclude": []},
						                "repository_name": {"include": ["wid*"], "exclude": ["old"], "protected": true}},
						 "rules": [{"type": "restrict_action_events", "parameters": {"allowed_events": ["push", "release"]}},
						           {"type": "restrict_actions_actors", "parameters": {"allowed_actors": [{"id": 5, "type": "RepositoryRole"}, {"id": 7, "type": "User"}]}}]}
						""",
				"""
						{"id": 2, "name": "by id", "source_type": "Organization", "enforcement": "active",
						 "conditions": {"workflow_path": {"include": ["~ALL"], "exclude": []},
						                "repository_id": {"repository_ids": [1]}},
						 "rules": [{"type": "require_lockfile"}]}
						""",
				"""
						{"id": 3, "name": "by property", "source_type": "Organization", "enforcement": "disabled",
						 "conditions": {"workflow_path": {"include": ["~ALL"], "exclude": []},
						                "repository_property": {"include": [{"name": "visibility", "property_values": ["public"], "source": "system"}], "exclude": [{"name": "tier", "property_values": ["test"]}]}},
						 "rules": [{"type": "require_lockfile"}]}
						"""
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/actions/permissions/fork-pr-contributor-approval"
						)
				).willReturn(
						okJson(
								"""
										{"approval_policy": "first_time_contributors_new_to_github"}
										"""
						)
				)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/actions/permissions/artifact-and-log-retention"
						)
				).willReturn(okJson("""
						{"days": 45, "maximum_allowed_days": 90}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/actions/permissions/fork-pr-workflows-private-repos"
						)
				).willReturn(okJson("""
						{"run_workflows_from_fork_pull_requests": true,
						 "send_write_tokens_to_workflows": false,
						 "send_secrets_and_variables": true,
						 "require_approval_for_fork_pr_workflows": true}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/actions/permissions/self-hosted-runners"
						)
				).willReturn(okJson("""
						{"enabled_repositories": "selected"}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/actions/permissions/self-hosted-runners/repositories"
						)
				).willReturn(okJson("""
						{"total_count": 0, "repositories": []}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/actions/oidc/customization/sub"
						)
				).willReturn(
						okJson(
								"""
										{"include_claim_keys": ["repo", "context", "job_workflow_ref"],
										 "use_immutable_subject": true}
										"""
						)
				)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/actions/oidc/customization/properties/repo"
						)
				).willReturn(
						okJson(
								"""
										[{"custom_property_name": "tier", "inclusion_source": "organization"}]
										"""
						)
				)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/organizations/my-org/actions/cache/retention-limit"
						)
				).willReturn(okJson("{\"max_cache_retention_days\": 14}"))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/organizations/my-org/actions/cache/storage-limit"
						)
				).willReturn(okJson("{\"max_cache_size_gb\": 20}"))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/copilot/policies/code-review"))
						.willReturn(
								okJson(
										"""
												{"configured_state": "disabled", "effective_state": "disabled",
												 "editable": true, "managed_by": "organization"}
												"""
								)
						)
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/copilot/code-review/settings"))
						.willReturn(
								okJson(
										"""
												{"default_review_effort": {"configured": "lite",
												   "effective": "lite", "github_default": "balanced",
												   "editable": true, "managed_by": "organization"},
												 "available_review_efforts": ["lite"]}
												"""
								)
						)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/interaction-limits/pulls/creation-cap"
						)
				).willReturn(
						okJson(
								"""
										{"enabled": true, "max_open_pull_requests": 3, "include_drafts": true}
										"""
						)
				)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/organizations/my-org/settings/billing/budgets"
						)
				).willReturn(
						okJson(
								"""
										{"budgets": [
										 {"id": "a", "budget_type": "ProductPricing", "budget_product_sku": "packages",
										  "budget_scope": "organization", "budget_entity_name": "my-org",
										  "budget_amount": 0, "prevent_further_usage": true,
										  "budget_alerting": {"will_alert": true, "alert_recipients": ["mona"]}},
										 {"id": "b", "budget_type": "SkuPricing", "budget_product_sku": "actions_linux",
										  "budget_scope": "repository", "budget_entity_name": "my-org/repo",
										  "budget_amount": 20, "prevent_further_usage": false,
										  "budget_alerting": {"will_alert": false, "alert_recipients": []}},
										 {"id": "d", "budget_type": "SkuPricing", "budget_product_sku": "actions_macos",
										  "budget_scope": "organization", "budget_entity_name": "my-org",
										  "budget_amount": 30, "prevent_further_usage": true,
										  "budget_alerting": {"alert_recipients": ["mona"]}},
										 {"id": "c", "budget_type": "BundlePricing", "budget_product_sku": "ai_credits",
										  "budget_scope": "user", "user": "mona",
										  "budget_amount": 5, "prevent_further_usage": true,
										  "budget_alerting": {"will_alert": false, "alert_recipients": []}}
										]}
										"""
						)
				)
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/issue-types")).willReturn(
						okJson(
								"""
										[{"id": 1, "name": "Task", "description": null,
										  "color": "yellow", "is_enabled": false},
										 {"id": 2, "name": "Incident", "color": "orange",
										  "description": "Something is down",
										  "is_enabled": true}]
										"""
						)
				)
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/issue-fields")).willReturn(
						okJson(
								"""
										[{"id": 1, "name": "Severity", "data_type": "single_select",
										  "description": "How much is broken",
										  "visibility": "organization_members_only",
										  "options": [
										   {"id": 12, "name": "Annoyance", "color": "yellow",
										    "description": "There is a way round it", "priority": 2},
										   {"id": 11, "name": "Outage", "color": "red",
										    "description": null, "priority": 1}]},
										 {"id": 2, "name": "Due", "data_type": "date",
										  "description": null, "visibility": "all"}]
										"""
						)
				)
		);
		stubFor(
				get(
						urlPathEqualTo("/orgs/my-org/organization-roles")
				).willReturn(okJson("""
						{"roles": [{"id": 138, "name": "security_manager"},
						 {"id": 8132, "name": "all_repo_read"}]}
						"""))
		);
		stubFor(
				get(
						urlPathMatching(
								"/orgs/my-org/organization-roles/[0-9]+/(teams|users)"
						)
				).willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/organization-roles/138/teams"))
						.willReturn(okJson("""
								[{"slug": "platform", "assignment": "direct"}]
								"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/copilot/coding-agent/permissions"
						)
				).willReturn(okJson("""
						{"enabled_repositories": "selected"}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/copilot/coding-agent/permissions/repositories"
						)
				).willReturn(okJson("""
						{"total_count": 0, "repositories": []}
						"""))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/copilot/content_exclusion"))
						.willReturn(okJson("""
								{"widget": ["/b/**", "/a.txt"], "*": ["/.env"]}
								"""))
		);
		stubFor(
				get(
						urlPathEqualTo("/orgs/my-org/code-scanning/ai-scan")
				).willReturn(okJson("""
						{"pr_scan": "enabled", "repository_scan": "disabled"}
						"""))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/settings/immutable-releases"))
						.willReturn(okJson("""
								{"enforced_repositories": "selected"}
								"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/settings/immutable-releases/repositories"
						)
				).willReturn(okJson("""
						{"total_count": 0, "repositories": []}
						"""))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/actions/secrets"))
						.willReturn(okJson("""
								{"secrets": []}
								"""))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/actions/variables"))
						.willReturn(
								okJson(
										"""
												{"variables": [
												  {"name": "REGION", "value": "eu-central-1", "visibility": "all"}
												]}
												"""
								)
						)
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/dependabot/secrets"))
						.willReturn(
								okJson(
										"""
												{"secrets": [{"name": "ORG_DEPENDABOT_TOKEN", "created_at": "2024-01-01T00:00:00Z", "updated_at": "2024-01-02T00:00:00Z", "visibility": "selected"}]}
												"""
								)
						)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/dependabot/secrets/ORG_DEPENDABOT_TOKEN/repositories"
						)
				).willReturn(okJson("""
						{"repositories": [{"id": 1, "name": "widget"}]}
						"""))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/codespaces/secrets"))
						.willReturn(
								okJson(
										"""
												{"secrets": [{"name": "ORG_CODESPACES_TOKEN", "created_at": "2024-01-01T00:00:00Z", "updated_at": "2024-01-02T00:00:00Z", "visibility": "selected"}]}
												"""
								)
						)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/codespaces/secrets/ORG_CODESPACES_TOKEN/repositories"
						)
				).willReturn(okJson("""
						{"repositories": [{"id": 1, "name": "widget"}]}
						"""))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/agents/secrets")).willReturn(
						okJson(
								"""
										{"secrets": [{"name": "ORG_AGENTS_TOKEN", "created_at": "2024-01-01T00:00:00Z", "updated_at": "2024-01-02T00:00:00Z", "visibility": "selected"}]}
										"""
						)
				)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/agents/secrets/ORG_AGENTS_TOKEN/repositories"
						)
				).willReturn(okJson("""
						{"repositories": [{"id": 1, "name": "widget"}]}
						"""))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/agents/variables")).willReturn(
						okJson(
								"""
										{"variables": [{"name": "AGENT_REGION", "value": "eu", "visibility": "selected"}]}
										"""
						)
				)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/agents/variables/AGENT_REGION/repositories"
						)
				).willReturn(okJson("""
						{"repositories": [{"id": 1, "name": "widget"}]}
						"""))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/dependabot/repository-access"))
						.willReturn(
								okJson(
										"""
												{"accessible_repositories": [
												  {"id": 1, "name": "widget", "full_name": "my-org/widget"}
												]}
												"""
								)
						)
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/private-registries"))
						.willReturn(
								okJson(
										"""
												{"configurations": [{"name": "NPM_REGISTRY_SECRET", "registry_type": "npm_registry", "auth_type": "username_password", "url": "https://npm.example.com", "username": "ci", "replaces_base": true, "created_at": "2024-01-01T00:00:00Z", "updated_at": "2024-01-02T00:00:00Z", "visibility": "selected"}]}
												"""
								)
						)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/private-registries/NPM_REGISTRY_SECRET"
						)
				).willReturn(
						okJson(
								"""
										{"name": "NPM_REGISTRY_SECRET", "registry_type": "npm_registry", "auth_type": "username_password", "url": "https://npm.example.com", "username": "ci", "replaces_base": true, "created_at": "2024-01-01T00:00:00Z", "updated_at": "2024-01-02T00:00:00Z", "visibility": "selected", "selected_repository_ids": [1]}
										"""
						)
				)
		);
		stubFor(get(urlPathEqualTo("/orgs/my-org/hooks")).willReturn(okJson("""
				[
				  {
				    "id": 7,
				    "name": "web",
				    "active": true,
				    "events": ["pull_request"],
				    "config": {
				      "url": "https://example.com/hook",
				      "content_type": "json",
				      "insecure_ssl": "0"
				    },
				    "updated_at": "2024-01-01T00:00:00Z"
				  }
				]
				""")));
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/properties/schema"))
						.willReturn(
								okJson(
										"""
												[
												  {"property_name": "owning-team", "source_type": "organization",
												   "value_type": "single_select", "required": true,
												   "default_value": "platform", "description": "Who is paged",
												   "allowed_values": ["platform", "payments"],
												   "values_editable_by": "org_actors", "require_explicit_values": true}
												]
												"""
								)
						)
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/rulesets")).willReturn(
						okJson(
								"""
										[
										  {"id": 1, "name": "protect-main", "source_type": "Organization", "enforcement": "active"},
										  {"id": 2, "name": "protect-owned", "source_type": "Organization", "enforcement": "active"},
										  {"id": 3, "name": "protect-selected", "source_type": "Organization", "enforcement": "active"}
										]
										"""
						)
				)
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/rulesets/1")).willReturn(
						okJson(
								"""
										{
										  "id": 1,
										  "name": "protect-main",
										  "target": "branch",
										  "enforcement": "active",
										  "source_type": "Organization",
										  "conditions": {
										    "ref_name": {"include": ["~DEFAULT_BRANCH"], "exclude": []},
										    "repository_name": {"include": ["widget"], "exclude": ["legacy"], "protected": true}
										  },
										  "rules": [
										    {"type": "pull_request", "parameters": {"required_approving_review_count": 1}},
										    {"type": "required_status_checks", "parameters": {
										      "strict_required_status_checks_policy": true,
										      "required_status_checks": [{"context": "build", "integration_id": 15368}]
										    }},
										    {"type": "workflows", "parameters": {"do_not_enforce_on_create": false, "workflows": [
										      {"path": ".github/workflows/ci.yml", "repository_id": 1, "ref": "refs/heads/main"},
										      {"path": ".github/workflows/pinned.yml", "repository_id": 1, "sha": "0f1e2d3c"}
										    ]}},
										    {"type": "merge_queue", "parameters": {
										      "check_response_timeout_minutes": 60,
										      "grouping_strategy": "ALLGREEN",
										      "max_entries_to_build": 5,
										      "max_entries_to_merge": 5,
										      "merge_method": "SQUASH",
										      "min_entries_to_merge": 1,
										      "min_entries_to_merge_wait_minutes": 5
										    }}
										  ],
										  "bypass_actors": [
										    {"actor_id": null, "actor_type": "OrganizationAdmin", "bypass_mode": "always"},
										    {"actor_id": 5, "actor_type": "RepositoryRole", "bypass_mode": "pull_request"},
										    {"actor_id": 7, "actor_type": "Team", "bypass_mode": "always"},
										    {"actor_id": 9, "actor_type": "Integration", "bypass_mode": "exempt"},
										    {"actor_id": 11, "actor_type": "User", "bypass_mode": "always"},
										    {"actor_id": null, "actor_type": "DeployKey", "bypass_mode": "always"}
										  ]
										}
										"""
						)
				)
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/rulesets/2")).willReturn(
						okJson(
								"""
										{
										  "id": 2,
										  "name": "protect-owned",
										  "target": "branch",
										  "enforcement": "active",
										  "source_type": "Organization",
										  "conditions": {
										    "ref_name": {"include": ["~ALL"], "exclude": []},
										    "repository_property": {
										      "include": [{"name": "owning-team", "property_values": ["platform"], "source": "custom"}],
										      "exclude": [{"name": "tier", "property_values": ["experimental"], "source": "custom"}]
										    }
										  },
										  "rules": [
										    {"type": "required_signatures"}
										  ],
										  "bypass_actors": []
										}
										"""
						)
				)
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/rulesets/3"))
						.willReturn(okJson(selectedRepositories("1, 2")))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/code-security/configurations"))
						.willReturn(okJson(CODE_SECURITY_CONFIGURATIONS))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/code-security/configurations/defaults"
						)
				).willReturn(
						okJson(
								"""
														[{"default_for_new_repos": "public", "configuration": {"id": 3,
										"target_type": "organization", "name": "baseline"}},
														 {"default_for_new_repos": "private_and_internal", "configuration": {"id": 17,
										"target_type": "global", "name": "GitHub recommended"}}]
														"""
						)
				)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/code-security/configurations/4/repositories"
						)
				).willReturn(okJson("[]"))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/code-security/configurations/3/repositories"
						)
				).willReturn(
						okJson(
								"""
										[{"status": "attached", "repository": {"id": 1, "name": "widget"}}]
										"""
						)
				)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/code-security/configurations/17/repositories"
						)
				).willReturn(
						okJson(
								"""
										[{"status": "attached", "repository": {"id": 2, "name": "gadget"}}]
										"""
						)
				)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/secret-scanning/pattern-configurations"
						)
				).willReturn(
						okJson(
								"""
										{"pattern_config_version": "1",
										 "provider_pattern_overrides": [
										   {"token_type": "B_TOKEN", "default_setting": "enabled", "setting": "disabled"},
										   {"token_type": "A_TOKEN", "default_setting": "disabled", "setting": "enabled"},
										   {"token_type": "AT_DEFAULT", "default_setting": "enabled", "setting": "enabled"},
										   {"token_type": "UNSET", "default_setting": "enabled", "setting": "not-set"}],
										 "custom_pattern_overrides": [
										   {"token_type": "cp_2", "custom_pattern_version": "1", "default_setting": "not-set", "setting": "enabled"},
										   {"token_type": "cp_3", "custom_pattern_version": "1", "default_setting": "not-set", "setting": "not-set"}]}
										"""
						)
				)
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/teams")).willReturn(
						okJson(
								"""
										[
										  {"id": 1, "name": "platform", "slug": "platform", "description": null, "privacy": "closed",
										   "notification_setting": "notifications_enabled", "parent": null}
										]
										"""
						)
				)
		);
		stubFor(
				post(urlPathEqualTo("/graphql"))
						.withRequestBody(
								matchingJsonPath(
										"$.variables.team",
										equalTo("platform")
								)
						)
						.atPriority(1)
						.willReturn(
								okJson(
										"""
												{"data": {"organization": {"team": {"members": {
												  "pageInfo": {"hasNextPage": false}, "edges": [
												    {"role": "MEMBER", "node": {"login": "bob"}},
												    {"role": "MAINTAINER", "node": {"login": "alice"}}
												]}, "childTeams": {"pageInfo": {"hasNextPage": false}, "nodes": []}}}}}
												"""
								)
						)
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/members"))
						.withQueryParam("role", equalTo("admin"))
						.willReturn(okJson("""
								[{"login": "alice", "id": 1}]
								"""))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/members"))
						.withQueryParam("role", equalTo("member"))
						.willReturn(okJson("""
								[{"login": "bob", "id": 2}]
								"""))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/actions/runner-groups"))
						.willReturn(
								okJson(
										"""
												{"runner_groups": [
												  {"id": 2, "name": "gpu", "visibility": "all", "default": false,
												   "inherited": false, "allows_public_repositories": false,
												   "restricted_to_workflows": false, "selected_workflows": []}
												]}
												"""
								)
						)
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/actions/hosted-runners"))
						.willReturn(
								okJson(
										"""
												{"runners": [
												  {"id": 7, "name": "big", "status": "Ready", "platform": "linux-x64",
												   "runner_group_id": 2, "maximum_runners": 4, "public_ip_enabled": false,
												   "image_details": {"id": "ubuntu-24.04", "source": "github", "version": "latest"},
												   "machine_size_details": {"id": "8-core"}},
												  {"id": 8, "name": "own", "status": "Provisioning", "platform": "linux-x64",
												   "runner_group_id": 2, "maximum_runners": 1, "public_ip_enabled": true,
												   "image_details": {"id": 3, "source": "custom", "version": "1.2.0"},
												   "machine_size_details": {"id": "4-core"}},
												  {"id": 9, "name": "going", "status": "Deleting", "platform": "linux-x64",
												   "runner_group_id": 2, "maximum_runners": 1, "public_ip_enabled": false,
												   "image_details": {"id": "ubuntu-24.04", "source": "github"},
												   "machine_size_details": {"id": "4-core"}}
												]}
												"""
								)
						)
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/repos")).willReturn(
						okJson(
								"""
										[
										  {"id": 1, "name": "widget", "archived": false, "visibility": "public"},
										  {"id": 2, "name": "legacy", "archived": true, "visibility": "private"}
										]
										"""
						)
				)
		);
	}

	/**
	 * One repository with a non-default merge setting
	 * ({@code deleteBranchOnMerge}), a description long enough that the
	 * exported assignment wraps, and one environment with a non-default wait
	 * timer. Every other field matches {@code config/drifty.pkl}'s repository
	 * defaults.
	 * <p>
	 * The description is that long on purpose: {@code pkl format} moves the
	 * value of an assignment past a hundred columns onto its own line, so
	 * {@link io.github.arlol.githubcheck.export.PklWriter} does too, and only
	 * evaluating the file again proves the wrapped form is still the same
	 * string Pkl reads back (issue #138).
	 */
	private static void stubRepository() {
		stubFor(
				get(urlPathEqualTo("/repos/my-org/widget/actions/permissions"))
						.willReturn(
								okJson(
										"""
												{"enabled": true, "allowed_actions": "selected", "sha_pinning_required": true}
												"""
								)
						)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/my-org/widget/actions/permissions/selected-actions"
						)
				).willReturn(
						okJson(
								"""
										{"github_owned_allowed": true, "verified_allowed": false, "patterns_allowed": []}
										"""
						)
				)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/my-org/widget/actions/permissions/fork-pr-contributor-approval"
						)
				).willReturn(okJson("""
						{"approval_policy": "all_external_contributors"}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/my-org/widget/actions/oidc/customization/sub"
						)
				).willReturn(
						okJson(
								"""
										{"use_default": false, "use_immutable_subject": true,
										 "include_claim_keys": ["repository_owner_id", "repository_id", "context"],
										 "sub_claim_prefix": "repo:my-org@1/widget@2"}
										"""
						)
				)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/my-org/widget/actions/cache/retention-limit"
						)
				).willReturn(okJson("{\"max_cache_retention_days\": 30}"))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/my-org/widget/actions/cache/storage-limit"
						)
				).willReturn(okJson("{\"max_cache_size_gb\": 20}"))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/my-org/widget/interaction-limits/pulls/creation-cap"
						)
				).willReturn(
						okJson(
								"""
										{"enabled": true, "max_open_pull_requests": 5, "include_drafts": false}
										"""
						)
				)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/my-org/widget/interaction-limits/pulls/bypass-list"
						)
				).willReturn(okJson("""
						[{"login": "Octocat"}, {"login": "hubot"}]
						"""))
		);
		// Two keys may share a title.
		stubFor(
				get(urlPathEqualTo("/repos/my-org/widget/keys")).willReturn(
						okJson(
								"""
										[{"id": 1, "title": "ci", "key": "%s", "read_only": false, "enabled": true, "created_at": "2021-10-15T06:29:16Z", "added_by": "octocat", "last_used": null},
										 {"id": 2, "title": "ci", "key": "%s", "read_only": true, "enabled": true, "created_at": "2021-10-15T06:29:16Z", "added_by": "octocat", "last_used": null}]
										"""
										.formatted(
												"ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIAICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgIC",
												"ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIAEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEB"
										)
						)
				)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/my-org/widget/copilot/code-review/settings"
						)
				).willReturn(
						okJson(
								"""
										{"review_effort": {"configured": "lite", "effective": "balanced"},
										 "available_review_efforts": ["adaptive", "lite", "balanced", "max"],
										 "severity_filter": "low", "custom_instructions_enabled": false,
										 "mcp_enabled": true, "cross_repo_context_enabled": false}
										"""
						)
				)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/my-org/widget/code-scanning/ai-scan"
						)
				).willReturn(okJson("""
						{"pr_scan": "disabled", "repository_scan": "disabled"}
						"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/my-org/widget/code-quality/setup"))
						.willReturn(
								okJson(
										"""
												{"state": "configured", "languages": ["go"], "runner_type": "labeled",
												 "runner_label": "quality", "schedule": "weekly",
												 "ai_findings_option": "on_push"}
												"""
								)
						)
		);
		stubFor(
				get(urlPathEqualTo("/repos/my-org/widget/labels")).willReturn(
						okJson(
								"""
										[{"name": "bug", "color": "d73a4a", "description": "Something isn't working", "default": true, "archived_at": null},
										 {"name": "prio/\\"high\\" \\\\(1) 🐛", "color": "B60205", "description": "Do this first", "default": false, "archived_at": null},
										 {"name": "old", "color": "ededed", "description": null, "default": false, "archived_at": "2026-12-01T12:00:00Z"}]
										"""
						)
				)
		);
		stubActionsPolicies(
				"""
						{"id": 1, "name": "say \\"hi\\"", "target": "actions", "source_type": "Repository", "source": "my-org/widget",
						 "enforcement": "evaluate", "conditions": {"workflow_path": {"include": [".github/workflows/ci.yaml"], "exclude": []}},
						 "rules": [{"type": "restrict_action_events", "parameters": {"allowed_events": ["push", "release"]}},
						           {"type": "restrict_actions_actors", "parameters": {"allowed_actors": [{"id": 5, "type": "RepositoryRole"}, {"id": 1, "type": "User"}]}},
						           {"type": "require_lockfile"}]}
						"""
		);
		stubFor(
				get(urlPathEqualTo("/repos/my-org/widget/autolinks"))
						.willReturn(
								okJson(
										"""
												[{"id": 1, "key_prefix": "BUG-", "url_template": "https://bugs.example.com/<num>", "is_alphanumeric": false},
												 {"id": 2, "key_prefix": "JIRA-", "url_template": "https://jira.example.com/browse/JIRA-<num>", "is_alphanumeric": true}]
												"""
								)
						)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/my-org/widget/actions/permissions/artifact-and-log-retention"
						)
				).willReturn(okJson("""
						{"days": 30, "maximum_allowed_days": 90}
						"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/my-org/widget")).willReturn(
						okJson(
								"""
										{
										  "id": 1,
										  "name": "widget",
										  "owner": {"login": "my-org", "type": "Organization"},
										  "description": "A GitHub Actions action that creates a new version using a CalVer-style derivative and pushes it",
										  "private": false,
										  "fork": false,
										  "archived": false,
										  "disabled": false,
										  "is_template": false,
										  "visibility": "public",
										  "default_branch": "main",
										  "has_issues": true,
										  "has_projects": true,
										  "has_wiki": true,
										  "has_discussions": false,
										  "has_pull_requests": false,
										  "pull_request_creation_policy": "collaborators_only",
										  "has_pages": true,
										  "allow_forking": true,
										  "web_commit_signoff_required": false,
										  "allow_squash_merge": true,
										  "allow_merge_commit": true,
										  "allow_rebase_merge": true,
										  "allow_auto_merge": false,
										  "delete_branch_on_merge": true,
										  "allow_update_branch": false,
										  "squash_merge_commit_title": "COMMIT_OR_PR_TITLE",
										  "squash_merge_commit_message": "COMMIT_MESSAGES",
										  "merge_commit_title": "MERGE_MESSAGE",
										  "merge_commit_message": "PR_TITLE",
										  "security_and_analysis": {
										    "secret_scanning": {"status": "enabled"},
										    "secret_scanning_push_protection": {"status": "enabled"},
										    "secret_scanning_non_provider_patterns": {"status": "disabled"},
										    "secret_scanning_validity_checks": {"status": "disabled"},
										    "code_security": {"status": "enabled"},
										    "secret_scanning_delegated_bypass": {"status": "enabled"},
										    "secret_scanning_delegated_bypass_options": {
										      "reviewers": [
										        {"reviewer_id": 7, "reviewer_type": "TEAM", "mode": "EXEMPT"}
										      ]
										    }
										  }
										}
										"""
						)
				)
		);
		stubFor(
				get(urlPathEqualTo("/repos/my-org/widget/vulnerability-alerts"))
						.willReturn(aResponse().withStatus(204))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/my-org/widget/automated-security-fixes"
						)
				).willReturn(okJson("""
						{"enabled": false}
						"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/my-org/widget/immutable-releases"))
						.willReturn(okJson("""
								{"enabled": false, "enforced_by_owner": false}
								"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/my-org/widget/private-vulnerability-reporting"
						)
				).willReturn(okJson("""
						{"enabled": false}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/my-org/widget/code-scanning/default-setup"
						)
				).willReturn(okJson("""
						{
						  "state": "configured", "query_suite": "extended",
						  "threat_model": "remote_and_local",
						  "runner_type": "labeled", "runner_label": "codeql"
						}
						"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/my-org/widget/branches"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo("/repos/my-org/widget/actions/secrets"))
						.willReturn(okJson("""
								{"secrets": []}
								"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/my-org/widget/agents/secrets"))
						.willReturn(
								okJson(
										"""
												{"secrets": [{"name": "COPILOT_MCP_KEY", "created_at": "2024-01-01T00:00:00Z", "updated_at": "2024-01-02T00:00:00Z"}]}
												"""
								)
						)
		);
		stubFor(
				get(urlPathEqualTo("/repos/my-org/widget/agents/variables"))
						.willReturn(
								okJson(
										"""
												{"variables": [{"name": "REGISTRY", "value": "npm.example.com", "created_at": "2024-01-01T00:00:00Z", "updated_at": "2024-01-02T00:00:00Z"}]}
												"""
								)
						)
		);
		stubFor(
				get(urlPathEqualTo("/repos/my-org/widget/codespaces/secrets"))
						.willReturn(
								okJson(
										"""
												{"secrets": [{"name": "DEV_TOKEN", "created_at": "2024-01-01T00:00:00Z", "updated_at": "2024-01-02T00:00:00Z"}]}
												"""
								)
						)
		);
		stubFor(
				get(urlPathEqualTo("/repos/my-org/widget/dependabot/secrets"))
						.willReturn(
								okJson(
										"""
												{"secrets": [{"name": "NPM_TOKEN", "created_at": "2024-01-01T00:00:00Z", "updated_at": "2024-01-02T00:00:00Z"}]}
												"""
								)
						)
		);
		stubFor(
				get(urlPathEqualTo("/repos/my-org/widget/actions/variables"))
						.willReturn(
								okJson(
										"""
												{"variables": [{"name": "STAGE", "value": "production"}]}
												"""
								)
						)
		);
		stubFor(
				get(urlPathEqualTo("/repos/my-org/widget/environments"))
						.willReturn(okJson("""
								{
								  "environments": [
								    {
								      "name": "prod",
								      "can_admins_bypass": false,
								      "protection_rules": [
								        {"type": "wait_timer", "wait_timer": 10}
								      ],
								      "deployment_branch_policy": {
								        "protected_branches": false,
								        "custom_branch_policies": true
								      }
								    }
								  ]
								}
								"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/my-org/widget/environments/prod/deployment-branch-policies"
						)
				).willReturn(okJson("""
						{"branch_policies": [
						  {"id": 21, "name": "release/*", "type": "branch"},
						  {"id": 22, "name": "v*", "type": "tag"}
						]}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/my-org/widget/environments/prod/secrets"
						)
				).willReturn(okJson("""
						{"secrets": []}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/my-org/widget/environments/prod/variables"
						)
				).willReturn(okJson("""
						{"variables": []}
						"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/my-org/widget/hooks"))
						.willReturn(okJson("""
								[
								  {
								    "id": 11,
								    "name": "web",
								    "active": false,
								    "events": ["push", "release"],
								    "config": {
								      "url": "https://example.com/repo-hook",
								      "content_type": "form",
								      "insecure_ssl": "1"
								    },
								    "updated_at": "2024-01-01T00:00:00Z"
								  }
								]
								"""))
		);
		stubFor(
				get(
						urlPathEqualTo("/repos/my-org/widget/collaborators")
				).willReturn(okJson("""
						[{"login": "carol", "role_name": "maintain"},
						 {"login": "dave", "role_name": "security-reviewer",
						  "permissions": {"pull": true}}]
						"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/my-org/widget/teams")).willReturn(
						okJson(
								"""
										[{"slug": "platform", "permission": "push", "access_source": "direct",
										  "permissions": {"pull": true, "triage": true, "push": true,
										                  "maintain": false, "admin": false}},
										 {"slug": "moderators", "permission": "moderate", "access_source": "direct",
										  "permissions": {"pull": true, "triage": true, "push": false,
										                  "maintain": false, "admin": false}}]
										"""
						)
				)
		);
		stubFor(
				get(
						urlPathEqualTo("/repos/my-org/widget/properties/values")
				).willReturn(okJson("""
						[{"property_name": "owning-team", "value": "platform"}]
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/my-org/widget/actions/permissions/workflow"
						)
				).willReturn(okJson("""
						{
						  "default_workflow_permissions": "write",
						  "can_approve_pull_request_reviews": true
						}
						"""))
		);
		// The odd ones GitHub really lists: its own dynamic workflow, one
		// marked
		// deleted, one paused because of a fork, one so old it has no path, and
		// one whose file is gone though its state does not say so.
		stubFor(
				get(urlPathEqualTo("/repos/my-org/widget/actions/workflows"))
						.willReturn(
								okJson(
										"""
												{"total_count": 7, "workflows": [
												  {"id": 1, "path": ".github/workflows/main.yaml", "state": "active"},
												  {"id": 2, "path": ".github/workflows/legacy.yaml", "state": "disabled_manually"},
												  {"id": 3, "path": "dynamic/dependabot/dependabot-updates", "state": "disabled_manually"},
												  {"id": 4, "path": ".github/workflows/gone.yaml", "state": "deleted"},
												  {"id": 5, "path": ".github/workflows/upstream.yaml", "state": "disabled_fork"},
												  {"id": 6, "path": "", "state": "disabled_manually"},
												  {"id": 7, "path": ".github/workflows/removed.yaml", "state": "disabled_manually"}
												]}
												"""
								)
						)
		);
		stubFor(
				get(urlPathEqualTo("/repos/my-org/widget/rulesets"))
						.willReturn(okJson("[]"))
		);
		// An archived repository, whose export reads its details and nothing
		// else: RepositoryExporter writes settings it never compares, and the
		// account listing omits the merge fields, so ARCHIVED_ONLY still costs
		// this one request.
		stubFor(
				get(urlPathEqualTo("/repos/my-org/legacy")).willReturn(
						okJson(
								"""
										{
										  "id": 2,
										  "name": "legacy",
										  "owner": {"login": "my-org", "type": "Organization"},
										  "description": "Retired, kept for its history",
										  "private": true,
										  "fork": false,
										  "archived": true,
										  "disabled": false,
										  "is_template": false,
										  "visibility": "private",
										  "default_branch": "master",
										  "has_issues": false,
										  "has_projects": false,
										  "has_wiki": false,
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
										"""
						)
				)
		);
		stubFor(
				get(urlPathEqualTo("/repos/my-org/widget/pages")).willReturn(
						okJson(
								"""
										{
										  "url": "https://api.github.com/repos/my-org/widget/pages",
										  "status": "built",
										  "custom_404": false,
										  "build_type": "legacy",
										  "source": {"branch": "gh-pages", "path": "/docs"},
										  "public": true,
										  "cname": "docs.example.com",
										  "https_enforced": false
										}
										"""
						)
				)
		);
	}

	/**
	 * One user-owned repository, at GitHub's defaults except
	 * {@code allowAutoMerge}. {@code /teams} and {@code /properties/values} are
	 * deliberately unstubbed: {@code fetchState} must not send them for a
	 * repository no organization owns, and a stub here would hide it doing so.
	 */
	private static void stubPersonalAccount(String visibility) {
		stubFor(
				get(urlPathEqualTo("/orgs/solo"))
						.willReturn(aResponse().withStatus(404))
		);
		stubFor(get(urlPathEqualTo("/user")).willReturn(okJson("""
				{"login": "solo", "id": 1, "type": "User", "site_admin": false}
				""")));
		stubFor(
				get(urlPathEqualTo("/user/repos")).willReturn(
						okJson(
								"""
										[{"id": 1, "name": "sketch", "archived": false, "visibility": "%s"}]
										"""
										.formatted(visibility)
						)
				)
		);
		stubPersonalRepository(visibility);
		stubFor(GraphQlStub.atDefaults());
	}

	private static void stubPersonalRepository(String visibility) {
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/solo/sketch/actions/oidc/customization/sub"
						)
				).willReturn(okJson("""
						{"use_default": true, "use_immutable_subject": true}
						"""))
		);
		// What GitHub answers an owner without a payment method.
		stubFor(
				get(
						urlPathMatching(
								"/repos/solo/sketch/actions/cache/(retention|storage)-limit"
						)
				).willReturn(
						aResponse().withStatus(402)
								.withBody(
										"{\"message\": \"Please ensure your account has a valid payment method on file to access this service.\"}"
								)
				)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/solo/sketch/interaction-limits/pulls/creation-cap"
						)
				).willReturn(
						okJson(
								"""
										{"enabled": false, "max_open_pull_requests": 1, "include_drafts": false}
										"""
						)
				)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/solo/sketch/interaction-limits/pulls/bypass-list"
						)
				).willReturn(okJson("""
						[]
						"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/solo/sketch/keys"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/solo/sketch/copilot/code-review/settings"
						)
				).willReturn(
						okJson(
								"""
										{"review_effort": {"configured": null, "effective": "balanced"},
										 "available_review_efforts": ["adaptive", "lite", "balanced", "max"],
										 "severity_filter": "no_filter", "custom_instructions_enabled": true,
										 "mcp_enabled": true, "cross_repo_context_enabled": true}
										"""
						)
				)
		);
		// What GitHub answers for the repository of a personal account.
		stubFor(
				get(urlPathEqualTo("/repos/solo/sketch/code-quality/setup"))
						.willReturn(
								aResponse().withStatus(404)
										.withBody(
												"""
														{"message": "Code quality is not available for this repository."}
														"""
										)
						)
		);
		stubFor(
				get(urlPathEqualTo("/repos/solo/sketch/labels"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo("/repos/solo/sketch/autolinks"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo("/repos/solo/sketch/actions/policies"))
						.willReturn(
								okJson("{\"total_count\": 0, \"policies\": []}")
						)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/solo/sketch/actions/permissions/access"
						)
				).willReturn(okJson("""
						{"access_level": "user"}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/solo/sketch/actions/permissions/fork-pr-workflows-private-repos"
						)
				).willReturn(okJson("""
						{"run_workflows_from_fork_pull_requests": true,
						 "send_write_tokens_to_workflows": false,
						 "send_secrets_and_variables": true,
						 "require_approval_for_fork_pr_workflows": true}
						"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/solo/sketch/actions/permissions"))
						.willReturn(
								okJson(
										"""
												{"enabled": true, "allowed_actions": "all", "sha_pinning_required": false}
												"""
								)
						)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/solo/sketch/actions/permissions/fork-pr-contributor-approval"
						)
				).willReturn(okJson("""
						{"approval_policy": "all_external_contributors"}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/solo/sketch/actions/permissions/artifact-and-log-retention"
						)
				).willReturn(okJson("""
						{"days": 30, "maximum_allowed_days": 90}
						"""))
		);
		stubFor(get(urlPathEqualTo("/repos/solo/sketch")).willReturn(okJson("""
				{
				  "id": 1,
				  "name": "sketch",
				  "owner": {"login": "solo", "type": "User"},
				  "private": false,
				  "fork": false,
				  "archived": false,
				  "disabled": false,
				  "is_template": false,
				  "visibility": "%s",
				  "default_branch": "main",
				  "has_issues": true,
				  "has_projects": true,
				  "has_wiki": true,
				  "has_discussions": false,
				  "has_pages": false,
				  "allow_forking": true,
				  "web_commit_signoff_required": false,
				  "allow_squash_merge": true,
				  "allow_merge_commit": true,
				  "allow_rebase_merge": true,
				  "allow_auto_merge": true,
				  "delete_branch_on_merge": false,
				  "allow_update_branch": false,
				  "squash_merge_commit_title": "COMMIT_OR_PR_TITLE",
				  "squash_merge_commit_message": "COMMIT_MESSAGES",
				  "merge_commit_title": "MERGE_MESSAGE",
				  "merge_commit_message": "PR_TITLE"
				}
				""".formatted(visibility))));
		stubFor(
				get(urlPathEqualTo("/repos/solo/sketch/vulnerability-alerts"))
						.willReturn(aResponse().withStatus(204))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/solo/sketch/automated-security-fixes"
						)
				).willReturn(okJson("""
						{"enabled": false}
						"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/solo/sketch/immutable-releases"))
						.willReturn(okJson("""
								{"enabled": false, "enforced_by_owner": false}
								"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/solo/sketch/private-vulnerability-reporting"
						)
				).willReturn(okJson("""
						{"enabled": false}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/solo/sketch/code-scanning/default-setup"
						)
				).willReturn(okJson("""
						{"state": "not-configured"}
						"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/solo/sketch/actions/secrets"))
						.willReturn(okJson("""
								{"secrets": []}
								"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/solo/sketch/dependabot/runner-settings"
						)
				).willReturn(
						okJson(
								"""
										{"runner_type": "labeled", "runner_labels": ["linux"], "runner_group": null}
										"""
						)
				)
		);
		stubFor(
				get(urlPathEqualTo("/repos/solo/sketch/agents/secrets"))
						.willReturn(okJson("""
								{"secrets": []}
								"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/solo/sketch/agents/variables"))
						.willReturn(okJson("""
								{"variables": []}
								"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/solo/sketch/codespaces/secrets"))
						.willReturn(okJson("""
								{"secrets": []}
								"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/solo/sketch/dependabot/secrets"))
						.willReturn(okJson("""
								{"secrets": []}
								"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/solo/sketch/actions/variables"))
						.willReturn(okJson("""
								{"variables": []}
								"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/solo/sketch/environments"))
						.willReturn(okJson("""
								{"environments": []}
								"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/solo/sketch/hooks"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/solo/sketch/actions/permissions/workflow"
						)
				).willReturn(okJson("""
						{
						  "default_workflow_permissions": "write",
						  "can_approve_pull_request_reviews": true
						}
						"""))
		);
	}

}
