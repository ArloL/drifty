package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.github.tomakehurst.wiremock.http.RequestMethod;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.pkl.Drifty.GroupName;
import io.github.arlol.githubcheck.pkl.Drifty.OrgGroupName;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.GraphQlStub;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

/**
 * An answer drifty cannot read costs its group and nothing else: the other
 * groups are compared and, with {@code --fix}, written, and nothing is written
 * that depends on what was not read.
 */
class UnreadableAnswerTest {

	private static final String UNREADABLE = "drifty cannot read GitHub's answer to ";
	private static final String ORG = "/orgs/acme";
	private static final String REPO = "/repos/acme/widget";
	/** An extra hook, which {@code --fix} deletes. */
	private static final String HOOKS = """
			[{"id": 7, "name": "web", "active": true, "events": ["push"],
			  "config": {"url": "https://stray.test/", "content_type": "json", "insecure_ssl": "0"}}]
			""";

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options())
			.build();

	@BeforeEach
	void setUp() {
		wm.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(204)));
		wm.stubFor(
				get(anyUrl()).willReturn(
						aResponse().withStatus(404)
								.withBody("{\"message\": \"Not Found\"}")
				)
		);
		has(ORG, "{\"login\": \"acme\"}");
		has(
				ORG + "/repos",
				"""
						[{"id": 1, "name": "widget", "archived": false, "visibility": "public"}]
						"""
		);
		has(ORG + "/hooks", HOOKS);
		has("/orgs/other", "{\"login\": \"other\"}");
		has("/orgs/other/repos", "[]");
		has("/orgs/other/hooks", "[]");
		has(REPO, details("widget"));
		has(REPO + "/hooks", HOOKS);
	}

	// ─── Organizations ───────────────────────────────────────────────────

	static Stream<Arguments> organizationAnswers() {
		return Stream.of(
				Arguments.of(
						OrgGroupName.ORG_WORKFLOW_PERMISSIONS,
						ORG + "/actions/permissions/workflow",
						"{\"default_workflow_permissions\": \"odd\", \"can_approve_pull_request_reviews\": true}",
						"default_workflow_permissions: "
				),
				Arguments.of(
						OrgGroupName.ORG_WORKFLOW_PERMISSIONS,
						ORG + "/actions/permissions/workflow",
						"null",
						""
				),
				Arguments.of(
						OrgGroupName.ORG_ACTION_VARIABLES,
						ORG + "/actions/variables",
						"{\"variables\": [{\"name\": \"A\", \"value\": \"1\", \"visibility\": \"odd\"}]}",
						"visibility: "
				),
				Arguments.of(
						OrgGroupName.ORG_ACTION_VARIABLES,
						ORG + "/actions/variables",
						"{\"variables\": [null]}",
						""
				),
				// Read as "there are none", --fix would create all of them.
				Arguments.of(
						OrgGroupName.ORG_ACTION_VARIABLES,
						ORG + "/actions/variables",
						"{}",
						"variables: "
				),
				Arguments.of(
						OrgGroupName.ORG_CUSTOM_PROPERTIES,
						ORG + "/properties/schema",
						"{}",
						""
				),
				Arguments.of(
						OrgGroupName.ORG_CUSTOM_PROPERTIES,
						ORG + "/properties/schema",
						"<html>",
						"it is not valid JSON"
				),
				// Without what an entry is told apart by, or its value.
				Arguments.of(
						OrgGroupName.ORG_ACTION_VARIABLES,
						ORG + "/actions/variables",
						"{\"variables\": [{\"value\": \"1\", \"visibility\": \"all\"}]}",
						"name: "
				),
				Arguments.of(
						OrgGroupName.ORG_ACTION_SECRETS,
						ORG + "/actions/secrets",
						"{\"secrets\": [{\"visibility\": \"all\"}]}",
						"name: "
				),
				Arguments.of(
						OrgGroupName.ORG_MEMBERS,
						ORG + "/members",
						"[{\"id\": 1}]",
						"login: "
				),
				Arguments.of(
						OrgGroupName.ORG_TEAMS,
						ORG + "/teams",
						"[{\"id\": 1, \"name\": \"ops\"}]",
						"slug: "
				),
				Arguments.of(
						OrgGroupName.ORG_RUNNER_GROUPS,
						ORG + "/actions/runner-groups",
						"{\"runner_groups\": [{\"id\": 1, \"default\": false, \"visibility\": \"all\"}]}",
						"name: "
				),
				Arguments.of(
						OrgGroupName.ORG_ROLES,
						ORG + "/organization-roles",
						"{\"roles\": [{\"id\": 1}]}",
						"roles[0].name: "
				),
				Arguments.of(
						OrgGroupName.ORG_ISSUE_TYPES,
						ORG + "/issue-types",
						"[{\"id\": 1, \"is_enabled\": true}]",
						"name: "
				),
				Arguments.of(
						OrgGroupName.ORG_ACTIONS_PERMISSIONS,
						ORG + "/actions/permissions",
						"{}",
						"enabled_repositories: "
				),
				Arguments.of(
						OrgGroupName.ORG_IMMUTABLE_RELEASES,
						ORG + "/settings/immutable-releases",
						"{}",
						"enforced_repositories: "
				),
				Arguments.of(
						OrgGroupName.ORG_BUDGETS,
						"/organizations/acme/settings/billing/budgets",
						"{}",
						"budgets: "
				),
				Arguments.of(
						OrgGroupName.ORG_BUDGETS,
						"/organizations/acme/settings/billing/budgets",
						"{\"budgets\": [{\"budget_type\": \"ProductPricing\", \"budget_product_sku\": \"actions\", \"budget_scope\": \"organization\", \"budget_amount\": 5, \"prevent_further_usage\": true}]}",
						"id: "
				),
				Arguments.of(
						OrgGroupName.ORG_BUDGETS,
						"/organizations/acme/settings/billing/budgets",
						"{\"budgets\": [{\"id\": \"b\", \"budget_type\": \"ProductPricing\", \"budget_product_sku\": \"actions\", \"budget_scope\": \"organization\", \"prevent_further_usage\": true}]}",
						"budget_amount: "
				),
				Arguments.of(
						OrgGroupName.ORG_BUDGETS,
						"/organizations/acme/settings/billing/budgets",
						"{\"budgets\": [{\"id\": \"b\", \"budget_type\": \"ProductPricing\", \"budget_product_sku\": \"actions\", \"budget_scope\": \"organization\", \"budget_amount\": 5}]}",
						"prevent_further_usage: "
				),
				Arguments.of(
						OrgGroupName.ORG_LARGER_RUNNERS,
						ORG + "/actions/hosted-runners",
						"{}",
						"runners: "
				),
				Arguments.of(
						OrgGroupName.ORG_LARGER_RUNNERS,
						ORG + "/actions/hosted-runners",
						"{\"runners\": [{\"id\": 1, \"status\": \"Ready\", \"machine_size_details\": {\"id\": \"8-core\"}, \"public_ip_enabled\": false}]}",
						"name: "
				),
				Arguments.of(
						OrgGroupName.ORG_LARGER_RUNNERS,
						ORG + "/actions/hosted-runners",
						"{\"runners\": [{\"id\": 1, \"name\": \"big\", \"status\": \"Ready\", \"public_ip_enabled\": false}]}",
						"machine_size_details: "
				),
				Arguments.of(
						OrgGroupName.ORG_ISSUE_FIELDS,
						ORG + "/issue-fields",
						"[{\"id\": 1, \"name\": \"Owner\", \"data_type\": \"user\"}]",
						"data_type: "
				),
				Arguments.of(
						OrgGroupName.ORG_ISSUE_FIELDS,
						ORG + "/issue-fields",
						"[{\"id\": 1, \"data_type\": \"text\"}]",
						"name: "
				),
				Arguments.of(
						OrgGroupName.ORG_ISSUE_FIELDS,
						ORG + "/issue-fields",
						"[{\"id\": 1, \"name\": \"Size\", \"data_type\": \"single_select\", \"options\": [{\"id\": 2}]}]",
						"options[0].name: "
				),
				Arguments.of(
						OrgGroupName.ORG_AI_SCAN,
						ORG + "/code-scanning/ai-scan",
						"{\"pr_scan\": \"paused\"}",
						"pr_scan: "
				)
		);
	}

	@ParameterizedTest(name = "{0} {2}")
	@MethodSource("organizationAnswers")
	void anOrganizationLosesTheGroupAlone(
			OrgGroupName group,
			String path,
			String answer,
			String field
	) throws Exception {
		has(path, answer);
		var acme = organization(group, OrgGroupName.ORG_WEBHOOKS);
		// Most are read only when declared.
		var desired = acme
				.withActionsVariables(Map.of("A", Desired.orgVariable("2")))
				.withOrganizationRoles(Map.of())
				.withIssueTypes(Map.of())
				.withBudgets(List.of())
				.withLargerRunners(Map.of())
				.withIssueFields(Map.of())
				.withAiScan(new Drifty.AiScan(true, true))
				.withActionsPermissions(
						acme.actionsPermissions.withEnabledRepositories(
								Drifty.ActionsEnabledRepositories.ALL
						)
				)
				.withImmutableReleases(
						acme.immutableReleases.withEnforcedRepositories(
								Drifty.ActionsEnabledRepositories.ALL
						)
				);
		String error = "            " + group + ": ERROR (" + UNREADABLE
				+ "GET " + path + ": " + field;

		String check = report(false, desired);
		assertThat(check).contains(
				"[ERROR]   acme:\n",
				error,
				"            org_webhooks.https://stray.test/: extra (should not exist)",
				"  Would fix: org_webhooks\n",
				"[OK]      other",
				"Orgs OK:        1",
				"Orgs drifted:   0",
				"Orgs errored:   1"
		);
		assertThat(writes()).isEmpty();

		String fix = report(true, desired);
		assertThat(fix)
				.contains(
						"[ERROR]   acme:\n",
						error,
						"            org_webhooks.https://stray.test/: FIXED",
						"[OK]      other"
				)
				.doesNotContain("UNAVAILABLE", "FAILED", "Failed fixes");
		assertThat(writes()).containsExactly("DELETE " + ORG + "/hooks/7");
	}

	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void onePageOfSeveral(boolean fix) throws Exception {
		String path = ORG + "/actions/variables";
		wm.stubFor(
				get(urlPathEqualTo(path)).willReturn(
						okJson(
								"{\"variables\": [{\"name\": \"A\", \"value\": \"1\", \"visibility\": \"all\"}]}"
						).withHeader(
								"Link",
								"<" + wm.baseUrl() + ORG
										+ "/actions/variables2?per_page=30&page=2>; rel=\"next\""
						)
				)
		);
		has(
				ORG + "/actions/variables2",
				"{\"variables\": [{\"name\": \"B\", \"value\": \"1\", \"visibility\": \"odd\"}]}"
		);

		assertThat(
				report(
						fix,
						organization(
								OrgGroupName.ORG_ACTION_VARIABLES,
								OrgGroupName.ORG_WEBHOOKS
						).withActionsVariables(
								Map.of("C", Desired.orgVariable("2"))
						)
				)
		).contains(
				"org_action_variables: ERROR (" + UNREADABLE + "GET " + path,
				"org_webhooks.https://stray.test/"
		);
		assertThat(writes()).hasSize(fix ? 1 : 0);
	}

	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void aListBehindAnEntryOfAnother(boolean fix) throws Exception {
		has(
				ORG + "/actions/secrets",
				"{\"secrets\": [{\"name\": \"A\", \"visibility\": \"selected\"}]}"
		);
		has(
				ORG + "/actions/secrets/A/repositories",
				"{\"repositories\": [\"widget\"]}"
		);

		assertThat(
				report(
						fix,
						organization(
								OrgGroupName.ORG_ACTION_SECRETS,
								OrgGroupName.ORG_WEBHOOKS
						)
				)
		).contains(
				"org_action_secrets: ERROR (" + UNREADABLE + "GET " + ORG
						+ "/actions/secrets/A/repositories: ",
				"org_webhooks.https://stray.test/"
		);
		assertThat(writes()).hasSize(fix ? 1 : 0);
	}

	/** Two groups need the owners, and both lose them. */
	@Test
	void anAnswerTwoGroupsNeed() throws Exception {
		has(ORG + "/teams", "[]");
		has(ORG + "/members", "{}");

		assertThat(
				report(
						true,
						organization(
								OrgGroupName.ORG_TEAMS,
								OrgGroupName.ORG_MEMBERS,
								OrgGroupName.ORG_WEBHOOKS
						).withTeams(Map.of("ops", Desired.team()))
								.withMembers(
										Map.of("alice", Drifty.OrgRole.MEMBER)
								)
				)
		).contains("org_teams: ERROR (", "org_members: ERROR (");
		assertThat(writes()).containsExactly("DELETE " + ORG + "/hooks/7");
	}

	@ParameterizedTest
	@ValueSource(ints = { 401, 403, 500 })
	void anyOtherFailureStillEndsTheOrganization(int status) throws Exception {
		wm.stubFor(
				get(urlPathEqualTo(ORG + "/actions/variables"))
						.willReturn(aResponse().withStatus(status))
		);

		assertThat(
				report(
						true,
						organization(
								OrgGroupName.ORG_ACTION_VARIABLES,
								OrgGroupName.ORG_WEBHOOKS
						)
				)
		).contains("[ERROR]   acme: HTTP " + status, "[OK]      other")
				.doesNotContain("org_webhooks.", "org_action_variables: ERROR");
		assertThat(writes()).isEmpty();
	}

	@ParameterizedTest
	@CsvSource(
			delimiter = '|',
			value = { "/orgs/acme/repos | {}",
					"/orgs/acme/repos | [{\"id\": 1, \"name\": \"widget\"}]",
					"/orgs/acme/repos | [{\"id\": 1, \"archived\": false, \"visibility\": \"public\"}]",
					"/orgs/acme | {\"web_commit_signoff_required\": \"odd\"}" }
	)
	void whatSaysWhatThereIsEndsThatOrganizationAlone(
			String path,
			String answer
	) throws Exception {
		has(path, answer);

		assertThat(report(true, organization(OrgGroupName.ORG_WEBHOOKS)))
				.contains(
						"[ERROR]   acme: " + UNREADABLE + "GET " + path,
						"[OK]      other"
				);
		assertThat(writes()).isEmpty();
	}

	// ─── What one group of an organization decides for another ───────────

	/** They may be in it, and somebody undeclared must not get a role. */
	@ParameterizedTest
	@EnumSource(names = { "ORG_TEAMS", "ORG_MEMBERS" })
	void noTeamGetsARoleWhileItsPeopleAreUnread(OrgGroupName unread)
			throws Exception {
		hasTeams();
		has(ORG + "/organization-roles", """
				{"roles": [{"id": 1, "name": "reader"}]}
				""");
		has(ORG + "/organization-roles/1/teams", "[]");
		has(ORG + "/organization-roles/1/users", "[]");
		if (unread == OrgGroupName.ORG_TEAMS) {
			answerTeams("{\"data\": {}}");
		} else {
			wm.stubFor(
					get(urlPathEqualTo(ORG + "/members"))
							.withQueryParam("role", containing("member"))
							.willReturn(okJson("{}"))
			);
		}
		var desired = organization(
				OrgGroupName.ORG_TEAMS,
				OrgGroupName.ORG_MEMBERS,
				OrgGroupName.ORG_ROLES
		).withTeams(Map.of("ops", Desired.team(), "eng", Desired.team()))
				.withOrganizationRoles(
						Map.of(
								"reader",
								new Drifty.OrganizationRole(
										List.of("ops"),
										List.of()
								)
						)
				);

		String reason = "not given while drifty cannot read " + unread;
		assertThat(report(false, desired))
				.contains(unread + ": ERROR (", "org_roles.reader.teams.ops")
				.doesNotContain("Would fix");
		assertThat(report(true, desired)).contains(
				unread + ": ERROR (",
				"org_roles.reader.teams.ops: FAILED (" + reason
		);
		assertThat(writes()).isEmpty();
	}

	/** The report of a new parent names the undeclared people it reaches. */
	@Test
	void noTeamMovesWhileTheMembersAreUnread() throws Exception {
		hasTeams();
		wm.stubFor(
				get(urlPathEqualTo(ORG + "/members"))
						.withQueryParam("role", containing("member"))
						.willReturn(okJson("{}"))
		);
		wm.stubFor(
				patch(urlPathEqualTo(ORG + "/teams/eng"))
						.willReturn(okJson("{}"))
		);

		assertThat(
				report(
						true,
						organization(
								OrgGroupName.ORG_TEAMS,
								OrgGroupName.ORG_MEMBERS
						).withTeams(
								Map.of(
										"ops",
										Desired.team(),
										"eng",
										Desired.team()
												.withDescription("new")
												.withParent("ops")
								)
						)
				)
		).contains(
				"org_teams.eng.description: FIXED",
				"org_teams.eng.parent: FAILED (not moved while drifty cannot read org_members"
		);
		assertThat(writes()).containsExactly("PATCH " + ORG + "/teams/eng");
		assertThat(wm.getAllServeEvents())
				.filteredOn(
						event -> event.getRequest()
								.getMethod()
								.equals(RequestMethod.PATCH)
				)
				.extracting(event -> event.getRequest().getBodyAsString())
				.noneMatch(body -> body.contains("\"parent_team_id\":1"));
	}

	private static void hasTeams() {
		has(ORG + "/teams", """
				[{"id": 1, "name": "ops", "slug": "ops", "privacy": "closed",
				  "notification_setting": "notifications_enabled"},
				 {"id": 2, "name": "eng", "slug": "eng", "privacy": "closed",
				  "notification_setting": "notifications_enabled"}]
				""");
		has(ORG + "/members", "[]");
		answerTeams(
				"""
						{"data": {"organization": {"team": {
						  "members": {"pageInfo": {"hasNextPage": false}, "edges": []},
						  "childTeams": {"pageInfo": {"hasNextPage": false}, "nodes": []}
						}}}}
						"""
		);
	}

	private static void answerTeams(String answer) {
		wm.stubFor(post(urlPathEqualTo("/graphql")).willReturn(okJson(answer)));
	}

	// ─── Repositories ────────────────────────────────────────────────────

	static Stream<Arguments> repositoryAnswers() {
		return Stream.of(
				Arguments.of(
						GroupName.WORKFLOW_PERMISSIONS,
						REPO + "/actions/permissions/workflow",
						"{\"default_workflow_permissions\": \"odd\"}"
				),
				Arguments.of(
						GroupName.ACTION_VARIABLES,
						REPO + "/actions/variables",
						"{}"
				),
				Arguments.of(
						GroupName.ACTION_SECRETS,
						REPO + "/actions/secrets",
						"{\"secrets\": [\"A\"]}"
				),
				// Without what an entry is told apart by, or its value.
				Arguments.of(
						GroupName.ACTION_SECRETS,
						REPO + "/actions/secrets",
						"{\"secrets\": [{\"name\": null}]}"
				),
				Arguments.of(
						GroupName.LABELS,
						REPO + "/labels",
						"[{\"id\": 1, \"color\": \"ffffff\"}]"
				),
				Arguments.of(
						GroupName.LABELS,
						REPO + "/labels",
						"[{\"id\": 1, \"name\": \"bug\"}]"
				),
				Arguments.of(
						GroupName.AUTOLINKS,
						REPO + "/autolinks",
						"[{\"id\": 1, \"url_template\": \"https://x.test/<num>\", \"is_alphanumeric\": true}]"
				),
				Arguments.of(
						GroupName.AUTOLINKS,
						REPO + "/autolinks",
						"[{\"id\": 1, \"key_prefix\": \"X-\", \"is_alphanumeric\": true}]"
				),
				Arguments.of(
						GroupName.WORKFLOW_STATE,
						REPO + "/actions/workflows",
						"{\"workflows\": [{\"id\": 1, \"name\": \"ci\", \"state\": \"active\"}]}"
				),
				Arguments.of(
						GroupName.ENVIRONMENT_CONFIG,
						REPO + "/environments",
						"{\"environments\": [{\"id\": 1}]}"
				),
				Arguments.of(
						GroupName.ACTIONS_PERMISSIONS,
						REPO + "/actions/permissions",
						"{}"
				),
				Arguments.of(
						GroupName.IMMUTABLE_RELEASES,
						REPO + "/immutable-releases",
						"{}"
				),
				Arguments.of(
						GroupName.CODE_SCANNING_DEFAULT_SETUP,
						REPO + "/code-scanning/default-setup",
						"{}"
				),
				Arguments.of(
						GroupName.AI_SCAN,
						REPO + "/code-scanning/ai-scan",
						"{\"pr_scan\": \"paused\"}"
				),
				Arguments.of(
						GroupName.AI_SCAN,
						REPO + "/code-scanning/ai-scan",
						"{\"repository_scan\": \"enabled\"}"
				)
		);
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("repositoryAnswers")
	void aRepositoryLosesTheGroupAlone(
			GroupName group,
			String path,
			String answer
	) throws Exception {
		has(path, answer);
		var widget = repository(group, GroupName.WEBHOOKS);
		// Most are read only when declared.
		var desired = widget.withActionsVariables(Map.of("A", "2"))
				.withLabels(Map.of("bug", Desired.label()))
				.withAutolinks(Map.of())
				.withActionsPermissions(
						widget.actionsPermissions.withEnabled(true)
				)
				.withImmutableReleases(true)
				.withAiScan(new Drifty.RepositoryAiScan(true, true, null))
				.withCodeScanningDefaultSetup(true);
		String error = "            " + group + ": ERROR (" + UNREADABLE
				+ "GET " + path;

		assertThat(report(false, organization(), desired)).contains(
				"[ERROR]   widget:\n",
				error,
				"            webhooks.https://stray.test/: extra (should not exist)",
				"  Would fix: webhooks\n",
				"[OK]      acme",
				"Drifted:        0",
				"Errored:        1"
		);
		assertThat(writes()).isEmpty();

		assertThat(report(true, organization(), desired))
				.contains(
						"[ERROR]   widget:\n",
						error,
						"            webhooks.https://stray.test/: FIXED"
				)
				.doesNotContain("UNAVAILABLE", "FAILED", "Failed fixes");
		assertThat(writes()).containsExactly("DELETE " + REPO + "/hooks/7");
	}

	@Test
	void unreadableDetailsEndThatRepositoryAlone() throws Exception {
		has(REPO, "{\"id\": 1}");
		has(ORG + "/repos", """
				[{"id": 1, "name": "widget", "archived": false},
				 {"id": 2, "name": "gadget", "archived": false}]
				""");
		has("/repos/acme/gadget", details("gadget"));
		has("/repos/acme/gadget/hooks", "[]");

		assertThat(
				report(
						true,
						organization(),
						repository(GroupName.WEBHOOKS),
						repository(GroupName.WEBHOOKS).withName("gadget")
				)
		).contains(
				"[ERROR]   widget: " + UNREADABLE + "GET " + REPO,
				"[OK]      gadget",
				"[OK]      acme"
		);
		assertThat(writes()).isEmpty();
	}

	/** One replaces the other, so what is extra may be all there is. */
	@ParameterizedTest
	@ValueSource(strings = { "rulesets", "branch_protection" })
	void aRulesetAndAClassicProtectionWaitForEachOther(String unread)
			throws Exception {
		boolean rulesets = "rulesets".equals(unread);
		String ruleset = """
				{"databaseId": 5, "name": "stray", "target": "BRANCH",
				 "enforcement": %s, "source": {"__typename": "Repository"},
				 "conditions": {"refName": {"include": ["~ALL"], "exclude": []}},
				 "bypassActors": {"nodes": []}, "rules": {"nodes": []}}
				"""
				.formatted(rulesets ? "\"ODD\"" : "\"ACTIVE\"");
		String protection = """
				{"pattern": %s, "matchingRefs": {"nodes": [{"name": "main"}]},
				 "requiredStatusChecks": [], "pushAllowances": {"nodes": []},
				 "reviewDismissalAllowances": {"nodes": []},
				 "bypassPullRequestAllowances": {"nodes": []}}
				""".formatted(rulesets ? "\"main\"" : "null");
		wm.stubFor(
				GraphQlStub.answering(
						GraphQlStub.sections(ruleset, protection, null, false)
				)
		);
		has(REPO + "/rulesets/5", """
				{"id": 5, "name": "stray", "target": "branch",
				 "enforcement": "active", "source_type": "Repository",
				 "bypass_actors": [], "rules": []}
				""");
		var desired = repository(
				GroupName.RULESETS,
				GroupName.BRANCH_PROTECTION,
				GroupName.WEBHOOKS
		);
		String held = rulesets ? "branch_protection.main" : "rulesets.stray";

		assertThat(report(false, organization(), desired)).contains(
				unread + ": ERROR (",
				held + ": extra (should not exist)",
				"  Would fix: webhooks\n"
		);
		assertThat(report(true, organization(), desired)).contains(
				unread + ": ERROR (",
				held + ": FAILED (not deleted while",
				"webhooks.https://stray.test/: FIXED"
		);
		assertThat(writes()).containsExactly("DELETE " + REPO + "/hooks/7");
	}

	/** What the config takes from one kind, it may have moved to the other. */
	@ParameterizedTest
	@CsvSource(
			delimiter = '|',
			value = {
					"branch_protection | rulesets.r | POST /repos/acme/widget/rulesets",
					"rulesets | branch_protection.main | PUT /repos/acme/widget/branches/dev/protection" }
	)
	void whatOneKindHasStaysWhileTheOtherIsUnread(
			String unread,
			String held,
			String creates
	) throws Exception {
		boolean rulesets = "rulesets".equals(unread);
		hasProtections(
				ruleset(rulesets ? "\"ODD\"" : "\"ACTIVE\""),
				protection(rulesets ? "\"main\"" : "null")
		);
		acceptsProtections();

		assertThat(report(false, organization(), moved()))
				.contains(unread + ": ERROR (", held + ".");
		assertThat(report(true, organization(), moved())).contains(
				unread + ": ERROR (",
				": FAILED (not changed while these cannot be read or written: "
						+ unread
		);
		assertThat(writes()).containsExactly(creates);
	}

	@Test
	void bothKindsAreCreatedBeforeEitherIsChanged() throws Exception {
		hasProtections(ruleset("\"ACTIVE\""), protection("\"main\""));
		acceptsProtections();
		wm.stubFor(
				put(urlPathEqualTo(REPO + "/branches/main/protection"))
						.willReturn(okJson("{}"))
		);
		wm.stubFor(
				put(urlPathEqualTo(REPO + "/rulesets/5")).willReturn(
						okJson(
								"{\"id\": 5, \"name\": \"r\", \"enforcement\": \"active\"}"
						)
				)
		);

		CheckResult result = run(true, organization(), moved());

		assertThat(result.hasDrift()).isFalse();
		assertThat(printed(result))
				.contains(
						"branch_protection.dev: FIXED",
						"rulesets.new: FIXED",
						"branch_protection.main",
						"rulesets.r"
				)
				.doesNotContain("FAILED");
		// WireMock lists the newest request first.
		assertThat(writes().reversed()).containsExactly(
				"PUT " + REPO + "/branches/dev/protection",
				"POST " + REPO + "/rulesets",
				"PUT " + REPO + "/branches/main/protection",
				"PUT " + REPO + "/rulesets/5"
		);
	}

	/** The same where GitHub refuses the write of the other kind. */
	@Test
	void aRulesetStaysWhileAClassicProtectionCannotBeWritten()
			throws Exception {
		hasProtections(ruleset("\"ACTIVE\""), protection("\"main\""));
		acceptsProtections();
		wm.stubFor(
				put(urlPathEqualTo(REPO + "/branches/dev/protection"))
						.willReturn(aResponse().withStatus(422))
		);

		assertThat(report(true, organization(), moved())).contains(
				"branch_protection.dev",
				": FAILED (not changed while these cannot be read or written: branch_protection.dev"
		);
		assertThat(writes())
				.contains("PUT " + REPO + "/branches/dev/protection")
				.doesNotContain("PUT " + REPO + "/rulesets/5");
	}

	/** The classic one has what neither the config nor REST can hold. */
	@Test
	void aBranchMovedToARulesetKeepsRequiredDeployments() throws Exception {
		wm.stubFor(
				GraphQlStub.answering(
						GraphQlStub.sections(
								null,
								protection("\"main\"").replaceFirst(
										"\\{",
										"{\"requiresDeployments\": true, \"requiredDeploymentEnvironments\": [\"prod\"],"
								),
								null,
								false
						)
				)
		);
		acceptsProtections();

		assertThat(
				report(
						true,
						organization(),
						repository(
								GroupName.RULESETS,
								GroupName.BRANCH_PROTECTION
						).withRulesets(Map.of("new", Desired.ruleset()))
				)
		).contains(
				"rulesets.new: FIXED",
				"branch_protection.main: LEFT ALONE (no config could recreate it: GitHub's REST API lacks its required deployments (prod);"
		);
		assertThat(writes()).containsExactly("POST " + REPO + "/rulesets");
	}

	private static void hasProtections(String ruleset, String protection) {
		restShowsR("\"bypass_actors\": [],", "");
		wm.stubFor(
				GraphQlStub.answering(
						GraphQlStub.sections(ruleset, protection, null, false)
				)
		);
	}

	private static String ruleset(String enforcement) {
		return """
				{"databaseId": 5, "name": "r", "target": "BRANCH",
				 "enforcement": %s, "source": {"__typename": "Repository"},
				 "conditions": {"refName": {"include": ["refs/heads/main", "refs/heads/release"], "exclude": []}},
				 "bypassActors": {"nodes": []},
				 "rules": {"nodes": [{"type": "DELETION", "parameters": null}]}}
				"""
				.formatted(enforcement);
	}

	private static String protection(String pattern) {
		return """
				{"pattern": %s, "matchingRefs": {"nodes": [{"name": "main"}]},
				 "requiresLinearHistory": true, "requiredStatusChecks": [],
				 "pushAllowances": {"nodes": []},
				 "reviewDismissalAllowances": {"nodes": []},
				 "bypassPullRequestAllowances": {"nodes": []}}
				""".formatted(pattern);
	}

	private static void acceptsProtections() {
		wm.stubFor(
				post(urlPathEqualTo(REPO + "/rulesets")).willReturn(
						okJson(
								"{\"id\": 6, \"name\": \"new\", \"enforcement\": \"active\"}"
						).withStatus(201)
				)
		);
		wm.stubFor(
				put(urlPathEqualTo(REPO + "/branches/dev/protection"))
						.willReturn(okJson("{}"))
		);
	}

	/** main moves out of r, and each kind has one GitHub does not have. */
	private static Drifty.Repository moved() {
		var release = Desired.ruleset()
				.withIncludePatterns(List.of("refs/heads/release"));
		return repository(GroupName.RULESETS, GroupName.BRANCH_PROTECTION)
				.withRulesets(Map.of("r", release, "new", release))
				.withBranchProtections(
						Map.of(
								"main",
								Desired.branchProtection(),
								"dev",
								Desired.branchProtection()
						)
				);
	}

	/**
	 * A missing section without an error is unreadable, a refused one is not.
	 */
	@Test
	void aRefusedSectionOfTheQueryStillEndsTheRepository() throws Exception {
		wm.stubFor(GraphQlStub.answering("""
				{"data": {"rs": null},
				 "errors": [{"path": ["rs"], "message": "Not for you"}]}
				"""));

		assertThat(
				report(
						true,
						organization(),
						repository(GroupName.RULESETS, GroupName.WEBHOOKS)
				)
		).contains("[ERROR]   widget: Not for you");
		assertThat(writes()).isEmpty();

		// The error may stand for the whole query, whichever part it names.
		wm.stubFor(GraphQlStub.answering("""
				{"data": null, "errors": [{"message": "rate limit"}]}
				"""));
		assertThat(
				report(
						true,
						organization(),
						repository(GroupName.RULESETS, GroupName.WEBHOOKS)
				)
		).contains("[ERROR]   widget: ", "rate limit")
				.doesNotContain("rulesets: ERROR");
		assertThat(writes()).isEmpty();
	}

	/** The booleans alone would show a custom role as the level below it. */
	@Test
	void aCollaboratorWithoutARoleCostsTheCollaboratorsAlone()
			throws Exception {
		wm.stubFor(GraphQlStub.answering(GraphQlStub.sections(null, null, """
				{"permission": "WRITE", "node": {"login": "alice"}}
				""", false)));
		has(
				REPO,
				details("widget").replace(
						"\"id\": 1,",
						"\"id\": 1, \"owner\": {\"login\": \"acme\", \"type\": \"Organization\"},"
				)
		);
		has(REPO + "/teams", "[]");
		has(REPO + "/collaborators", """
				[{"login": "alice", "permissions": {"push": true}}]
				""");

		assertThat(
				report(
						true,
						organization(),
						repository(GroupName.COLLABORATORS, GroupName.WEBHOOKS)
								.withCollaboratorCustomRoles(
										Map.of("alice", "security")
								)
				)
		).contains(
				"collaborators: ERROR (" + UNREADABLE + "GET " + REPO
						+ "/collaborators: role_name: ",
				"webhooks.https://stray.test/: FIXED"
		);
		assertThat(writes()).containsExactly("DELETE " + REPO + "/hooks/7");
	}

	/** The secrets and variables of an environment hang on the list too. */
	@Test
	void withoutTheListOfEnvironmentsNothingInThemIsWritten() throws Exception {
		has(REPO + "/environments", "{}");
		var desired = repository(
				GroupName.ENVIRONMENT_CONFIG,
				GroupName.ENVIRONMENT_SECRETS,
				GroupName.ENVIRONMENT_VARIABLES,
				GroupName.WEBHOOKS
		).withEnvironments(
				Map.of(
						"prod",
						Desired.environment().withVariables(Map.of("A", "1"))
				)
		);

		assertThat(report(true, organization(), desired)).contains(
				"environment_config: ERROR (",
				"environment_secrets: ERROR (",
				"environment_variables: ERROR (",
				"webhooks.https://stray.test/: FIXED"
		);
		assertThat(writes()).containsExactly("DELETE " + REPO + "/hooks/7");

		assertThat(
				report(
						false,
						organization(),
						desired.withManaged(
								only(GroupName.ENVIRONMENT_VARIABLES)
						)
				)
		).contains("environment_variables: ERROR (")
				.doesNotContain("environment_config:", "environment_secrets:");
	}

	@Test
	void oneEnvironmentsVariablesCostTheVariablesAlone() throws Exception {
		has(
				REPO + "/environments",
				"{\"environments\": [{\"name\": \"old\"}]}"
		);
		has(REPO + "/environments/old/variables", "[]");

		assertThat(
				report(
						false,
						organization(),
						repository(
								GroupName.ENVIRONMENT_CONFIG,
								GroupName.ENVIRONMENT_VARIABLES
						)
				)
		).contains(
				"environment_variables: ERROR (",
				"environment_config.old: extra (should not exist)"
		);
	}

	/** GitHub's own environment belongs to a site there may be. */
	@Test
	void theEnvironmentOfAnUnreadSiteIsNotExtra() throws Exception {
		has(
				REPO,
				details("widget")
						.replace("\"has_pages\": false", "\"has_pages\": true")
		);
		has(REPO + "/pages", "{\"build_type\": \"odd\"}");
		has(
				REPO + "/environments",
				"{\"environments\": [{\"name\": \"github-pages\"}]}"
		);

		assertThat(
				report(
						false,
						organization(),
						repository(
								GroupName.ENVIRONMENT_CONFIG,
								GroupName.PAGES
						)
				)
		).contains("pages: ERROR (").doesNotContain("github-pages");
	}

	// ─── What GraphQL does not show of a ruleset ─────────────────────────

	/** As GitHub showed it over REST on 2026-12-28, and not over GraphQL. */
	private static final String HIDDEN_RULE = """
			{"type": "require_secret_scanning_alert_resolution",
			 "parameters": {"secret_types": ["provider_patterns"]}}
			""";

	private static final String HIDDEN_OWNER = """
			{"actor_id": null, "actor_type": "EnterpriseOwner", "bypass_mode": "always"}
			""";

	/** A repository with the ruleset r, and how REST answers about it. */
	private static void hasRuleset(String bypassActors, String rules) {
		wm.stubFor(
				GraphQlStub.answering(
						GraphQlStub.sections(
								ruleset("\"ACTIVE\""),
								null,
								null,
								false
						)
				)
		);
		restShowsR(
				bypassActors == null ? ""
						: "\"bypass_actors\": [" + bypassActors + "],",
				rules
		);
		wm.stubFor(
				put(urlPathEqualTo(REPO + "/rulesets/5")).willReturn(
						okJson(
								"{\"id\": 5, \"name\": \"r\", \"enforcement\": \"active\"}"
						)
				)
		);
	}

	private static void restShowsR(String bypassActors, String rules) {
		has(
				REPO + "/rulesets/5",
				"""
						{"id": 5, "name": "r", "target": "branch",
						 "enforcement": "active", "source_type": "Repository",
						 "conditions": {"ref_name": {"include": ["refs/heads/main", "refs/heads/release"], "exclude": []}},
						 %s "rules": [{"type": "deletion"}%s]}
						"""
						.formatted(bypassActors, rules)
		);
	}

	private static Drifty.Ruleset declaredR() {
		return Desired.ruleset()
				.withIncludePatterns(
						List.of("refs/heads/main", "refs/heads/release")
				)
				.withDeletion(true);
	}

	private static Drifty.Repository declaring(Drifty.Ruleset r) {
		return repository(GroupName.RULESETS).withRulesets(Map.of("r", r));
	}

	@Test
	void anExtraRulesetWithAHiddenRuleStays() throws Exception {
		hasRuleset("", ", " + HIDDEN_RULE);
		String reason = "(no config could recreate it: drifty does not know its rule require_secret_scanning_alert_resolution; delete it in its settings on GitHub)";

		assertThat(
				report(false, organization(), repository(GroupName.RULESETS))
		).contains(
				"rulesets.r: extra (should not exist), left alone by --fix "
						+ reason
		).doesNotContain("Would fix");
		assertThat(report(true, organization(), repository(GroupName.RULESETS)))
				.contains("rulesets.r: LEFT ALONE " + reason);
		assertThat(writes()).isEmpty();
	}

	@Test
	void aDifferingRulesetWithAHiddenRuleIsNotUpdated() throws Exception {
		hasRuleset("", ", " + HIDDEN_RULE);
		var desired = declaring(declaredR().withNoForcePushes(true));

		assertThat(report(false, organization(), desired)).contains(
				"rulesets.r.no_force_pushes: want=true got=false",
				"rulesets.r.rules extra: [require_secret_scanning_alert_resolution]"
		).doesNotContain("Would fix");
		assertThat(report(true, organization(), desired)).contains(
				"LEFT ALONE (an update replaces every rule, and drifty cannot send back require_secret_scanning_alert_resolution"
		);
		assertThat(writes()).isEmpty();
	}

	@Test
	void anExtraRulesetWithAHiddenBypassActorStays() throws Exception {
		hasRuleset(HIDDEN_OWNER, "");

		assertThat(
				report(true, organization(), repository(GroupName.RULESETS))
		).contains(
				"rulesets.r: LEFT ALONE (no config could recreate it: drifty cannot declare its bypass actor EnterpriseOwner:null:always"
		);
		assertThat(writes()).isEmpty();
	}

	/** GraphQL's list may lack somebody, and REST shows none to compare. */
	@Test
	void anExtraRulesetWhoseBypassListRestWithholdsStays() throws Exception {
		hasRuleset(null, "");

		assertThat(
				report(true, organization(), repository(GroupName.RULESETS))
		).contains(
				"rulesets.r: LEFT ALONE (drifty cannot tell whether a config could recreate it: GitHub withholds the bypass list"
		);
		assertThat(writes()).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	void aRulesetRestDoesNotAnswerForIsLeftAlone(boolean declared)
			throws Exception {
		hasRuleset("", "");
		wm.stubFor(
				get(urlPathEqualTo(REPO + "/rulesets/5"))
						.willReturn(aResponse().withStatus(404))
		);
		var desired = declared ? declaring(declaredR().withNoForcePushes(true))
				: repository(GroupName.RULESETS);
		String reason = "GitHub's GraphQL API leaves out some rules, and reading the ruleset over REST failed: HTTP 404";

		assertThat(report(false, organization(), desired))
				.contains("rulesets.r")
				.doesNotContain("Would fix");
		assertThat(report(true, organization(), desired))
				.contains("LEFT ALONE (", reason);
		assertThat(writes()).isEmpty();
	}

	/** Read as "no rules", it would have --fix delete what GraphQL hides. */
	@ParameterizedTest
	@CsvSource(
			delimiter = '|',
			value = { "'' | GitHub's REST answer lacks the rules of r)",
					", \"rules\": null | GitHub's REST answer lacks the rules of r)",
					", \"rules\": [null] | drifty cannot read GitHub's answer to GET /repos/acme/widget/rulesets/5: a value in it is null)" }
	)
	void aRulesetRestShowsWithoutItsRulesIsLeftAlone(
			String rules,
			String reason
	) throws Exception {
		hasRuleset("", "");
		has(REPO + "/rulesets/5", """
				{"id": 5, "name": "r", "target": "branch",
				 "enforcement": "active", "source_type": "Repository",
				 "bypass_actors": [] %s}
				""".formatted(rules));

		for (var desired : List.of(
				repository(GroupName.RULESETS),
				declaring(declaredR().withNoForcePushes(true))
		)) {
			assertThat(report(true, organization(), desired))
					.contains(
							"LEFT ALONE (",
							"reading the ruleset over REST failed: " + reason
					)
					.doesNotContain("java.lang");
		}
		assertThat(writes()).isEmpty();
	}

	/** GitHub's answer for a ruleset without rules, tried on 2026-12-28. */
	@Test
	void anExtraRulesetRestShowsWithAnEmptyListOfRulesIsDeleted()
			throws Exception {
		wm.stubFor(
				GraphQlStub.answering(
						GraphQlStub.sections(
								ruleset("\"ACTIVE\"").replaceFirst(
										"\"rules\": .*",
										"\"rules\": {\"nodes\": []}}"
								),
								null,
								null,
								false
						)
				)
		);
		has(REPO + "/rulesets/5", """
				{"id": 5, "name": "r", "target": "branch",
				 "enforcement": "active", "source_type": "Repository",
				 "bypass_actors": [], "rules": []}
				""");

		assertThat(
				printed(
						run(
								true,
								organization(),
								repository(GroupName.RULESETS)
						)
				)
		).contains("rulesets.r: FIXED");
		assertThat(writes()).containsExactly("DELETE " + REPO + "/rulesets/5");
	}

	/** The same where GraphQL says itself that its answer is not all. */
	@Test
	void aCutOffRulesetRestShowsWithoutItsRulesFailsTheGroup()
			throws Exception {
		wm.stubFor(
				GraphQlStub.answering(
						GraphQlStub.cutOff(
								"rules",
								GraphQlStub.sections(
										ruleset("\"ACTIVE\""),
										null,
										null,
										false
								)
						)
				)
		);
		has(REPO + "/rulesets/5", """
				{"id": 5, "name": "r", "target": "branch",
				 "enforcement": "active", "source_type": "Repository",
				 "bypass_actors": []}
				""");

		assertThat(
				report(true, organization(), repository(GroupName.RULESETS))
		).contains(
				"rulesets: ERROR (GitHub's REST answer lacks the rules of r)"
		);
		assertThat(writes()).isEmpty();
	}

	/** drifty knows what GraphQL left out, so it counts as read. */
	@Test
	void aKnownRuleGraphQlLeftOutIsCompared() throws Exception {
		hasRuleset("", ", {\"type\": \"non_fast_forward\"}");

		assertThat(
				run(
						true,
						organization(),
						declaring(declaredR().withNoForcePushes(true))
				).hasDrift()
		).isFalse();
		assertThat(writes()).isEmpty();

		assertThat(
				printed(
						run(
								true,
								organization(),
								repository(GroupName.RULESETS)
						)
				)
		).contains("rulesets.r: FIXED");
		assertThat(writes()).containsExactly("DELETE " + REPO + "/rulesets/5");
	}

	/** One request for every ruleset would be too many: SPEC.md says so. */
	@Test
	void aRulesetThatMatchesIsNotReadOverRest() throws Exception {
		hasRuleset("", ", " + HIDDEN_RULE);

		assertThat(run(true, organization(), declaring(declaredR())).hasDrift())
				.isFalse();
		assertThat(writes()).isEmpty();
		wm.verify(0, getRequestedFor(urlPathEqualTo(REPO + "/rulesets/5")));
	}

	/** The first two as GitHub answered on 2026-12-28. */
	@ParameterizedTest
	@CsvSource(
			delimiter = '|',
			value = {
					"'' | {\"type\": \"require_secret_scanning_alert_resolution\", \"parameters\": {\"secret_types\": [\"provider_patterns\"]}} | does not know its rule require_secret_scanning_alert_resolution",
					"{\"actor_id\": null, \"actor_type\": \"EnterpriseOwner\", \"bypass_mode\": \"always\"} | {\"type\": \"deletion\"} | cannot declare its bypass actor EnterpriseOwner:null:always",
					"'' | {\"type\": \"commit_message_pattern\", \"parameters\": {\"operator\": \"contains\", \"pattern\": \"a\"}}, {\"type\": \"commit_message_pattern\", \"parameters\": {\"operator\": \"contains\", \"pattern\": \"b\"}} | has two rules of type commit_message_pattern" }
	)
	void anOrganizationRulesetWithAnUnknownPartStays(
			String bypassActors,
			String rule,
			String reason
	) throws Exception {
		has(
				ORG + "/rulesets",
				"[{\"id\": 8, \"name\": \"hand\", \"source_type\": \"Organization\", \"enforcement\": \"disabled\"}]"
		);
		has(
				ORG + "/rulesets/8",
				"""
						{"id": 8, "name": "hand", "target": "branch",
						 "source_type": "Organization", "source": "acme",
						 "enforcement": "disabled",
						 "conditions": {"ref_name": {"exclude": [], "include": ["~DEFAULT_BRANCH"]},
						                "repository_id": {"repository_ids": [1]}},
						 "rules": [%s], "bypass_actors": [%s]}
						"""
						.formatted(rule, bypassActors)
		);

		assertThat(report(true, organization(OrgGroupName.ORG_RULESETS)))
				.contains("org_rulesets.hand: LEFT ALONE (", reason);
		assertThat(writes()).isEmpty();
	}

	// ─── Export ──────────────────────────────────────────────────────────

	@Test
	void anExportLeavesTheGroupsOutAndKeepsTheRest(@TempDir Path dir)
			throws Exception {
		has(ORG + "/actions/variables", "{\"variables\": [\"A\"]}");
		has(REPO + "/environments", "{}");
		Path out = dir.resolve("export.pkl");

		int exit = ExportRunner.run(
				new GitHubClient(wm.baseUrl(), "t"),
				List.of("acme"),
				out,
				Path.of("config/drifty.pkl").toAbsolutePath().toString()
		);

		assertThat(exit).isZero();
		// A long note is wrapped.
		String text = Files.readString(out).replaceAll("\\s+(// )?", " ");
		assertThat(text).contains(
				" org_action_variables: " + UNREADABLE + "GET " + ORG
						+ "/actions/variables",
				" environment_config: " + UNREADABLE + "GET " + REPO
						+ "/environments",
				"https://stray.test/"
		);
		var exported = PklConfigLoader.load(out).organizations().get("acme");
		assertThat(exported.managed.groups)
				.contains(OrgGroupName.ORG_ACTION_VARIABLES);
		assertThat(exported.repositories.getFirst().managed.groups).contains(
				GroupName.ENVIRONMENT_CONFIG,
				GroupName.ENVIRONMENT_SECRETS,
				GroupName.ENVIRONMENT_VARIABLES
		);
	}

	@Test
	void anExportGoesOnAfterAnUnreadableListing(@TempDir Path dir)
			throws Exception {
		has(ORG + "/repos", "[{\"id\": 1, \"name\": \"widget\"}]");
		Path out = dir.resolve("export.pkl");

		int exit = ExportRunner.run(
				new GitHubClient(wm.baseUrl(), "t"),
				List.of("acme", "other"),
				out,
				Path.of("config/drifty.pkl").toAbsolutePath().toString()
		);

		assertThat(exit).isEqualTo(1);
		assertThat(PklConfigLoader.load(out).organizations())
				.containsOnlyKeys("other");
	}

	// ─── A fault in drifty ───────────────────────────────────────────────

	@Test
	void aFaultEndsItsEntryAlone() throws Exception {
		has(REPO + "/actions/variables", "{\"variables\": []}");
		String fault = "this is a fault in drifty, please report it: java.lang.NullPointerException";

		assertThat(
				report(
						true,
						organization(OrgGroupName.ORG_WEBHOOKS)
								.withWebhooks(null),
						repository(GroupName.WEBHOOKS)
				)
		).contains(
				"[ERROR]   acme: " + fault,
				"webhooks.https://stray.test/: FIXED",
				"[OK]      other"
		);
		assertThat(
				report(
						false,
						organization(OrgGroupName.ORG_WEBHOOKS),
						repository(GroupName.ACTION_VARIABLES)
								.withActionsVariables(null)
				)
		).contains(
				"[ERROR]   widget: " + fault,
				"org_webhooks.https://stray.test/: extra",
				"[OK]      other"
		);
	}

	// ─── Fixtures ────────────────────────────────────────────────────────

	private static void has(String path, String answer) {
		wm.stubFor(get(urlPathEqualTo(path)).willReturn(okJson(answer)));
	}

	private static String details(String name) {
		return """
				{"id": 1, "name": "%s", "private": false, "fork": false,
				 "archived": false, "disabled": false, "is_template": false,
				 "visibility": "public", "default_branch": "main",
				 "has_issues": true, "has_projects": true, "has_wiki": true,
				 "has_discussions": false, "has_pages": false,
				 "allow_forking": true, "web_commit_signoff_required": false,
				 "allow_squash_merge": true, "allow_merge_commit": true,
				 "allow_rebase_merge": true, "allow_auto_merge": false,
				 "delete_branch_on_merge": false, "allow_update_branch": false,
				 "squash_merge_commit_title": "PR_TITLE",
				 "squash_merge_commit_message": "COMMIT_MESSAGES",
				 "merge_commit_title": "MERGE_MESSAGE",
				 "merge_commit_message": "PR_TITLE"}
				""".formatted(name);
	}

	private static Drifty.Organization organization(OrgGroupName... groups) {
		return Desired.organization()
				.withManaged(
						new Drifty.OrgManaged(
								Drifty.ManageMode.ONLY,
								List.of(groups)
						)
				);
	}

	private static Drifty.Managed only(GroupName... groups) {
		return new Drifty.Managed(Drifty.ManageMode.ONLY, List.of(groups));
	}

	private static Drifty.Repository repository(GroupName... groups) {
		return Desired.repository("widget").withManaged(only(groups));
	}

	/** What a run over acme and an organization without fault prints. */
	private static String report(
			boolean fix,
			Drifty.Organization acme,
			Drifty.Repository... repositories
	) throws Exception {
		CheckResult result = run(fix, acme, repositories);
		assertThat(result.hasDrift()).isTrue();
		return printed(result);
	}

	private static CheckResult run(
			boolean fix,
			Drifty.Organization acme,
			Drifty.Repository... repositories
	) throws Exception {
		var client = new GitHubClient(wm.baseUrl(), "t");
		var state = new DriftyState();
		return GitHubCheck
				.check(
						new DriftyConfig(
								Map.of(
										"acme",
										acme.withRepositories(
												List.of(repositories)
										),
										"other",
										organization(OrgGroupName.ORG_WEBHOOKS)
								),
								Map.of()
						),
						client,
						new OrganizationChecker(client, fix, Map.of(), state),
						new RepositoryChecker(client, fix)
				);
	}

	private static String printed(CheckResult result) {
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
		return captured.toString(StandardCharsets.UTF_8)
				.replace(System.lineSeparator(), "\n");
	}

	private static List<String> writes() {
		return wm.getAllServeEvents()
				.stream()
				.map(ServeEvent::getRequest)
				.filter(
						request -> !request.getMethod()
								.equals(RequestMethod.GET)
				)
				.filter(request -> !request.getUrl().equals("/graphql"))
				.map(request -> request.getMethod() + " " + request.getUrl())
				.toList();
	}

}
