package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.actual.ActualOrgSecret;
import io.github.arlol.githubcheck.actual.ActualCustomProperty;
import io.github.arlol.githubcheck.actual.ActualOrgMember;
import io.github.arlol.githubcheck.actual.ActualOrgVariable;
import io.github.arlol.githubcheck.actual.ActualRunnerGroup;
import io.github.arlol.githubcheck.actual.ActualTeam;
import io.github.arlol.githubcheck.actual.ActualWebhook;
import io.github.arlol.githubcheck.actual.RepositoryCondition;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.ImpatientClient;
import io.github.arlol.githubcheck.client.SecretVisibility;
import io.github.arlol.githubcheck.drift.ManagedGroups;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

/**
 * Each test stubs only the endpoints the group it manages is allowed to read. A
 * group whose request escaped its guard in {@code fetchState} would hit an
 * unstubbed path and fail these tests, which is what makes them a guard test as
 * well as a checker test.
 */
@ExtendWith(LoopbackWireMock.class)
class OrganizationCheckerTest {

	private OrganizationChecker checker;
	private OrganizationStateReader reader;

	@BeforeEach
	void setUp(WireMockRuntimeInfo wm) {
		var client = ImpatientClient.at(wm.getHttpBaseUrl());
		checker = new OrganizationChecker(
				client,
				false,
				Map.of(),
				new DriftyState()
		);
		reader = new OrganizationStateReader(client, FetchFailures.STRICT);
	}

	private static Drifty.Organization onlySettings() {
		return Desired.organization()
				.withManaged(
						new Drifty.OrgManaged(
								Drifty.ManageMode.ONLY,
								List.of(Drifty.OrgGroupName.ORG_SETTINGS)
						)
				);
	}

	private static void stubOrg(String description) {
		stubFor(get(urlPathEqualTo("/orgs/my-org")).willReturn(okJson("""
				{
				  "login": "my-org",
				  "description": %s,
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
				  "readers_can_create_discussions": true
				}
				""".formatted(description))));
	}

	@Test
	void matchingSettingsReportOk() {
		stubOrg("null");

		CheckResult.Entry entry = checker
				.check("my-org", onlySettings(), List.of());

		assertThat(entry.status()).isEqualTo(CheckResult.Status.OK);
		assertThat(entry.unmanaged()).containsExactlyInAnyOrder(
				"org_actions_permissions",
				"org_workflow_permissions",
				"org_action_secrets",
				"org_action_variables",
				"org_webhooks",
				"org_custom_properties",
				"org_rulesets",
				"org_code_security_configurations",
				"org_push_protection_patterns",
				"org_teams",
				"org_members",
				"org_runner_groups",
				"org_fork_pull_request_approval",
				"org_actions_policies",
				"org_artifact_and_log_retention",
				"org_private_fork_pull_request_workflows",
				"org_self_hosted_runners",
				"org_ai_scan",
				"org_immutable_releases",
				"org_oidc_subject_claim",
				"org_oidc_custom_properties",
				"org_actions_cache_limits",
				"org_copilot_code_review",
				"org_dependabot_secrets",
				"org_codespaces_secrets",
				"org_agents_secrets",
				"org_agents_variables",
				"org_dependabot_repository_access",
				"org_roles",
				"org_pull_request_limit",
				"org_issue_types",
				"org_issue_fields",
				"org_copilot_cloud_agent",
				"org_copilot_content_exclusion",
				"org_private_registries",
				"org_budgets",
				"org_larger_runners"
		);
	}

	/** What a config leaves open is not even asked for. */
	@Test
	void thePolicyIsReadOnlyWhereItIsDeclared() {
		String policy = "/orgs/my-org/actions/permissions";
		stubOrg("null");
		stubFor(get(urlPathEqualTo(policy)).willReturn(okJson("""
				{"enabled_repositories": "selected",
				 "allowed_actions": "selected",
				 "sha_pinning_required": true}
				""")));
		stubFor(
				get(urlPathEqualTo(policy + "/repositories"))
						.willReturn(okJson("""
								{"total_count": 1, "repositories": [
								  {"id": 1, "name": "one", "archived": false}
								]}
								"""))
		);

		assertThat(checkPolicy(Desired.actionsPermissions())).isEmpty();
		verify(0, getRequestedFor(urlPathMatching(policy + ".*")));

		assertThat(
				checkPolicy(
						Desired.actionsPermissions()
								.withShaPinningRequired(false)
				)
		).containsExactly(
				"org_actions_permissions.sha_pinning_required: want=false got=true"
		);
		verify(1, getRequestedFor(urlPathMatching(policy + ".*")));

		assertThat(
				checkPolicy(
						Desired.actionsPermissions()
								.withSelectedRepositories(List.of("one"))
				)
		).isEmpty();
		verify(1, getRequestedFor(urlPathEqualTo(policy + "/repositories")));
		verify(3, getRequestedFor(urlPathMatching(policy + ".*")));
	}

	private List<String> checkPolicy(Drifty.ActionsPermissions policy) {
		var entry = checker.check(
				"my-org",
				Desired.organization()
						.withActionsPermissions(policy)
						.withManaged(
								new Drifty.OrgManaged(
										Drifty.ManageMode.ONLY,
										List.of(
												Drifty.OrgGroupName.ORG_ACTIONS_PERMISSIONS
										)
								)
						),
				List.of()
		);
		assertThat(entry.error()).isNull();
		return entry.diffs();
	}

	@Test
	void driftedDescriptionIsReported() {
		stubOrg("\"stale\"");

		CheckResult.Entry entry = checker.check(
				"my-org",
				onlySettings().withDescription("wanted"),
				List.of()
		);

		assertThat(entry.status()).isEqualTo(CheckResult.Status.DRIFT);
		assertThat(entry.diffs()).singleElement()
				.asString()
				.startsWith("org_settings.description:");
		assertThat(entry.fixPreview()).containsExactly("org_settings");
	}

	/**
	 * The repositories of the private secret are never asked for: that request
	 * is not stubbed, so a fetch that sent it would fail here.
	 */
	@Test
	void secretRepositoriesAreReadOnlyForSelectedSecrets() {
		stubOrg("null");
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/actions/secrets")).willReturn(
						okJson(
								"""
										{
										  "total_count": 2,
										  "secrets": [
										    {"name": "PAT", "updated_at": "t1", "visibility": "private"},
										    {"name": "SHARED", "updated_at": "t2", "visibility": "selected"}
										  ]
										}
										"""
						)
				)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/actions/secrets/SHARED/repositories"
						)
				).willReturn(okJson("""
						{
						  "total_count": 1,
						  "repositories": [
						    {"id": 1, "name": "one"}
						  ]
						}
						"""))
		);

		OrganizationState state = reader.fetchState(
				"my-org",
				ManagedGroups.of(
						new Drifty.OrgManaged(
								Drifty.ManageMode.ONLY,
								List.of(Drifty.OrgGroupName.ORG_ACTION_SECRETS)
						)
				)
		);

		assertThat(state.actionSecrets()).containsExactly(
				new ActualOrgSecret(
						"PAT",
						"t1",
						SecretVisibility.PRIVATE,
						List.of()
				),
				new ActualOrgSecret(
						"SHARED",
						"t2",
						SecretVisibility.SELECTED,
						List.of("one")
				)
		);
	}

	/**
	 * {@code Would fix:} is what an operator reads to decide whether to run
	 * {@code --fix}, so it must name the groups that drifted and no others.
	 * Three of the four groups here match GitHub exactly, and all four return a
	 * fix object whether or not they found drift — keying the preview on that
	 * object rather than on its items previewed
	 * {@code org_settings, org_actions_permissions, org_workflow_permissions}
	 * for this organization.
	 */
	@Test
	void fixPreviewNamesOnlyTheGroupThatDrifted() {
		stubOrg("null");
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/actions/permissions"))
						.willReturn(okJson("""
								{
								  "enabled_repositories": "all",
								  "allowed_actions": "all"
								}
								"""))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/actions/permissions/workflow"))
						.willReturn(okJson("""
								{
								  "default_workflow_permissions": "write",
								  "can_approve_pull_request_reviews": false
								}
								"""))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/actions/secrets"))
						.willReturn(okJson("{\"secrets\": []}"))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/actions/variables"))
						.willReturn(okJson("{\"variables\": []}"))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/hooks"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/properties/schema"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/rulesets"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/code-security/configurations"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/teams"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/members"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/actions/runner-groups"))
						.willReturn(okJson("{\"runner_groups\": []}"))
		);

		CheckResult.Entry entry = checker
				.check("my-org", Desired.organization(), List.of());

		assertThat(entry.status()).isEqualTo(CheckResult.Status.DRIFT);
		assertThat(entry.diffs()).singleElement()
				.asString()
				.startsWith(
						"org_workflow_permissions.default_workflow_permissions:"
				);
		assertThat(entry.fixPreview())
				.containsExactly("org_workflow_permissions");
	}

	/**
	 * {@link FetchFailures#checking()} rethrows what GitHub refuses, so a 403
	 * on any group still ends the whole entry as an error rather than a
	 * comparison against half the state. Every other managed group is stubbed
	 * with a valid response — the same set
	 * {@link #fixPreviewNamesOnlyTheGroupThatDrifted} uses for this
	 * organization — so the run actually reaches the teams read instead of
	 * failing on an earlier, unstubbed one.
	 */
	@Test
	void aForbiddenGroupStillFailsTheWholeEntryInCheckMode() {
		stubOrg("null");
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/actions/permissions"))
						.willReturn(okJson("""
								{
								  "enabled_repositories": "all",
								  "allowed_actions": "all"
								}
								"""))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/actions/permissions/workflow"))
						.willReturn(okJson("""
								{
								  "default_workflow_permissions": "read",
								  "can_approve_pull_request_reviews": true
								}
								"""))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/actions/secrets"))
						.willReturn(okJson("{\"secrets\": []}"))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/actions/variables"))
						.willReturn(okJson("{\"variables\": []}"))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/hooks"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/properties/schema"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/rulesets"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/code-security/configurations"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/teams"))
						.willReturn(aResponse().withStatus(403))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/members"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/actions/runner-groups"))
						.willReturn(okJson("{\"runner_groups\": []}"))
		);

		CheckResult.Entry entry = checker
				.check("my-org", Desired.organization(), List.of());

		assertThat(entry.status()).isEqualTo(CheckResult.Status.ERROR);
		assertThat(entry.error()).contains("teams");
	}

	@Test
	void unknownOrganizationIsMissing() {
		stubFor(
				get(urlPathEqualTo("/orgs/my-org"))
						.willReturn(aResponse().withStatus(404))
		);

		CheckResult.Entry entry = checker
				.check("my-org", onlySettings(), List.of());

		assertThat(entry.status()).isEqualTo(CheckResult.Status.MISSING);
	}

	/**
	 * Variables are read only when their group is managed, and the repositories
	 * of a variable only under {@code selected} visibility.
	 */
	@Test
	void variablesAreReadOnlyWhenManaged() {
		stubOrg("null");
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/actions/variables"))
						.willReturn(
								okJson(
										"""
												{
												  "total_count": 2,
												  "variables": [
												    {"name": "REGION", "value": "eu", "visibility": "all"},
												    {"name": "SHARED", "value": "x", "visibility": "selected"}
												  ]
												}
												"""
								)
						)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/actions/variables/SHARED/repositories"
						)
				).willReturn(
						okJson(
								"""
										{"total_count": 1, "repositories": [{"id": 1, "name": "one"}]}
										"""
						)
				)
		);

		OrganizationState state = reader.fetchState(
				"my-org",
				ManagedGroups.of(
						new Drifty.OrgManaged(
								Drifty.ManageMode.ONLY,
								List.of(
										Drifty.OrgGroupName.ORG_ACTION_VARIABLES
								)
						)
				)
		);

		assertThat(state.actionVariables()).containsExactly(
				new ActualOrgVariable(
						"REGION",
						"eu",
						SecretVisibility.ALL,
						List.of()
				),
				new ActualOrgVariable(
						"SHARED",
						"x",
						SecretVisibility.SELECTED,
						List.of("one")
				)
		);

		OrganizationState settingsOnly = reader
				.fetchState("my-org", ManagedGroups.of(onlySettings().managed));
		assertThat(settingsOnly.actionVariables()).isEmpty();
		verify(
				1,
				getRequestedFor(
						urlPathEqualTo("/orgs/my-org/actions/variables")
				)
		);
	}

	/**
	 * Webhooks are read only when their group is managed; the listing is what
	 * an organization someone else administers answers with a 403.
	 */
	@Test
	void webhooksAreReadOnlyWhenManaged() {
		stubOrg("null");
		stubFor(get(urlPathEqualTo("/orgs/my-org/hooks")).willReturn(okJson("""
				[
				  {
				    "id": 7,
				    "name": "web",
				    "active": true,
				    "events": ["push", "pull_request"],
				    "config": {
				      "url": "https://example.com/hook",
				      "content_type": "json",
				      "insecure_ssl": "0",
				      "secret": "********"
				    },
				    "updated_at": "2024-01-01T00:00:00Z"
				  }
				]
				""")));

		OrganizationState state = reader.fetchState(
				"my-org",
				ManagedGroups.of(
						new Drifty.OrgManaged(
								Drifty.ManageMode.ONLY,
								List.of(Drifty.OrgGroupName.ORG_WEBHOOKS)
						)
				)
		);

		assertThat(state.webhooks()).containsExactly(
				new ActualWebhook(
						7,
						"https://example.com/hook",
						"json",
						false,
						true,
						Set.of("push", "pull_request"),
						true,
						"2024-01-01T00:00:00Z"
				)
		);

		OrganizationState settingsOnly = reader
				.fetchState("my-org", ManagedGroups.of(onlySettings().managed));
		assertThat(settingsOnly.webhooks()).isEmpty();
		verify(1, getRequestedFor(urlPathEqualTo("/orgs/my-org/hooks")));
	}

	/**
	 * Definitions are read only when their group is managed, and the
	 * enterprise-owned ones are dropped: the organization cannot change them.
	 */
	@Test
	void customPropertiesAreReadOnlyWhenManagedAndEnterpriseOnesDropped() {
		stubOrg("null");
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/properties/schema"))
						.willReturn(
								okJson(
										"""
												[
												  {"property_name": "tier", "source_type": "organization", "value_type": "single_select",
												   "required": true, "default_value": "gold", "description": null,
												   "allowed_values": ["gold", "silver"], "values_editable_by": "org_actors"},
												  {"property_name": "owner", "source_type": "enterprise", "value_type": "string",
												   "required": false, "default_value": null, "values_editable_by": "org_actors"}
												]
												"""
								)
						)
		);

		OrganizationState state = reader.fetchState(
				"my-org",
				ManagedGroups.of(
						new Drifty.OrgManaged(
								Drifty.ManageMode.ONLY,
								List.of(
										Drifty.OrgGroupName.ORG_CUSTOM_PROPERTIES
								)
						)
				)
		);

		assertThat(state.customProperties()).containsExactly(
				new ActualCustomProperty(
						"tier",
						"single_select",
						true,
						"gold",
						List.of(),
						"",
						List.of("gold", "silver"),
						"org_actors",
						null,
						null
				)
		);

		OrganizationState settingsOnly = reader
				.fetchState("my-org", ManagedGroups.of(onlySettings().managed));
		assertThat(settingsOnly.customProperties()).isEmpty();
		verify(
				1,
				getRequestedFor(
						urlPathEqualTo("/orgs/my-org/properties/schema")
				)
		);
	}

	/**
	 * Rulesets are read only when their group is managed, one detail request
	 * per listed ruleset, and enterprise rulesets are dropped without one.
	 */
	@Test
	void rulesetsAreReadOnlyWhenManagedAndEnterpriseOnesDropped() {
		stubOrg("null");
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/rulesets")).willReturn(
						okJson(
								"""
										[
										  {"id": 1, "name": "main", "source_type": "Organization", "enforcement": "active"},
										  {"id": 2, "name": "corp", "source_type": "Enterprise", "enforcement": "active"}
										]
										"""
						)
				)
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/rulesets/1")).willReturn(
						okJson(
								"""
										{"id": 1, "name": "main", "target": "branch", "enforcement": "active",
										 "source_type": "Organization",
										 "conditions": {"ref_name": {"include": ["~DEFAULT_BRANCH"], "exclude": []},
										                "repository_name": {"include": ["~ALL"], "exclude": [], "protected": true}},
										 "rules": [{"type": "non_fast_forward"}]}
										"""
						)
				)
		);

		OrganizationState state = reader.fetchState(
				"my-org",
				ManagedGroups.of(
						new Drifty.OrgManaged(
								Drifty.ManageMode.ONLY,
								List.of(Drifty.OrgGroupName.ORG_RULESETS)
						)
				)
		);

		assertThat(state.rulesets()).singleElement().satisfies(ruleset -> {
			assertThat(ruleset.name()).isEqualTo("main");
			assertThat(ruleset.noForcePushes()).isTrue();
			assertThat(ruleset.repositories()).isEqualTo(
					new RepositoryCondition(
							new RepositoryCondition.ByName(
									Set.of("~ALL"),
									Set.of(),
									true
							),
							null,
							null
					)
			);
		});
		verify(0, getRequestedFor(urlPathEqualTo("/orgs/my-org/rulesets/2")));

		OrganizationState settingsOnly = reader
				.fetchState("my-org", ManagedGroups.of(onlySettings().managed));
		assertThat(settingsOnly.rulesets()).isEmpty();
		verify(1, getRequestedFor(urlPathEqualTo("/orgs/my-org/rulesets")));
	}

	private static Drifty.Organization onlyRulesets() {
		return Desired.organization()
				.withManaged(
						new Drifty.OrgManaged(
								Drifty.ManageMode.ONLY,
								List.of(Drifty.OrgGroupName.ORG_RULESETS)
						)
				);
	}

	private static void stubRefusedRulesets(String message) {
		stubOrg("null");
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/rulesets"))
						.willReturn(aResponse().withStatus(403).withBody("""
								{"message": "%s", "status": "403"}
								""".formatted(message)))
		);
	}

	@Test
	void aPlanWithoutRulesetsIsNoDriftWhereNoneIsDeclared() {
		stubRefusedRulesets("Upgrade to GitHub Team to enable this feature.");

		CheckResult.Entry entry = checker
				.check("my-org", onlyRulesets(), List.of());

		assertThat(entry.status()).isEqualTo(CheckResult.Status.OK);
	}

	@Test
	void aDeclaredRulesetIsUnavailableOnAPlanWithoutRulesets() {
		stubRefusedRulesets("Upgrade to GitHub Team to enable this feature.");

		CheckResult.Entry entry = checker.check(
				"my-org",
				onlyRulesets()
						.withRulesets(Map.of("main", Desired.orgRuleset())),
				List.of()
		);

		assertThat(entry.status()).isEqualTo(CheckResult.Status.DRIFT);
		assertThat(entry.diffs()).containsExactly(
				"org_rulesets.main: want=true unavailable: Upgrade to GitHub Team to enable this feature."
		);
		assertThat(entry.fixPreview()).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(
			strings = { "Resource not accessible by personal access token",
					"You have exceeded a secondary rate limit" }
	)
	void anotherRefusalOfTheRulesetsIsAnError(String message) {
		stubRefusedRulesets(message);

		CheckResult.Entry entry = checker
				.check("my-org", onlyRulesets(), List.of());

		assertThat(entry.status()).isEqualTo(CheckResult.Status.ERROR);
		assertThat(entry.error()).contains(message);
	}

	/**
	 * Configurations are read only when their group is managed; of GitHub's
	 * global ones only what is declared is asked for, the defaults listing is
	 * read once, and the attached repositories once per organization
	 * configuration.
	 */
	@Test
	void codeSecurityConfigurationsAreReadOnlyWhenManaged() {
		stubOrg("null");
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/code-security/configurations"))
						.willReturn(
								okJson(
										"""
												[
												  {"id": 1, "target_type": "global", "name": "GitHub recommended"},
												  {"id": 2, "target_type": "organization", "name": "baseline",
												   "description": null, "secret_scanning": "enabled", "enforcement": "enforced"}
												]
												"""
								)
						)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/code-security/configurations/defaults"
						)
				).willReturn(
						okJson(
								"""
										[{"default_for_new_repos": "all", "configuration": {"id": 2, "target_type": "organization", "name": "baseline"}}]
										"""
						)
				)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/code-security/configurations/2/repositories"
						)
				).willReturn(
						okJson(
								"""
										[
										  {"status": "attached", "repository": {"id": 10, "name": "one"}},
										  {"status": "detached", "repository": {"id": 11, "name": "two"}}
										]
										"""
						)
				)
		);

		OrganizationState state = reader.fetchState(
				"my-org",
				ManagedGroups.of(
						new Drifty.OrgManaged(
								Drifty.ManageMode.ONLY,
								List.of(
										Drifty.OrgGroupName.ORG_CODE_SECURITY_CONFIGURATIONS
								)
						)
				),
				List.of(),
				OrgOptInReads.declaredBy(Desired.organization())
		);

		assertThat(state.codeSecurityConfigurations()).singleElement()
				.satisfies(configuration -> {
					assertThat(configuration.id()).isEqualTo(2);
					assertThat(configuration.description()).isEmpty();
					assertThat(configuration.settings())
							.containsEntry("secret_scanning", "enabled")
							.containsEntry("dependency_graph", "not_set");
					assertThat(configuration.defaultForNewRepos())
							.isEqualTo("all");
					assertThat(configuration.repositories())
							.containsExactly("one");
				});
		verify(
				0,
				getRequestedFor(
						urlPathEqualTo(
								"/orgs/my-org/code-security/configurations/1/repositories"
						)
				)
		);

		OrganizationState settingsOnly = reader
				.fetchState("my-org", ManagedGroups.of(onlySettings().managed));
		assertThat(settingsOnly.codeSecurityConfigurations()).isEmpty();
		verify(
				1,
				getRequestedFor(
						urlPathEqualTo(
								"/orgs/my-org/code-security/configurations"
						)
				)
		);
	}

	/**
	 * Teams cost one listing plus one request for the members of each; members
	 * two listings, one per role. Neither is sent unless its group is managed.
	 */
	@Test
	void teamsAndMembersAreReadOnlyWhenManaged() {
		stubOrg("null");
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/teams")).willReturn(
						okJson(
								"""
										[
										  {"id": 1, "name": "Core", "slug": "core", "description": null, "privacy": "closed",
										   "notification_setting": "notifications_enabled", "parent": null},
										  {"id": 2, "name": "Corp", "slug": "corp", "privacy": "closed",
										   "notification_setting": "notifications_enabled", "type": "enterprise"}
										]
										"""
						)
				)
		);
		stubFor(
				post(urlPathEqualTo("/graphql")).withRequestBody(
						matchingJsonPath("$.variables.team", equalTo("core"))
				)
						.willReturn(
								okJson(
										"""
												{"data": {"organization": {"team": {"members": {
												  "pageInfo": {"hasNextPage": false}, "edges": [
												    {"role": "MEMBER", "node": {"login": "alice"}},
												    {"role": "MAINTAINER", "node": {"login": "bob"}}
												]}, "childTeams": {"pageInfo": {"hasNextPage": false}, "nodes": [{"login": "alice"}, {"login": "carol"}]}}}}}
												"""
								)
						)
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/members"))
						.withQueryParam("role", equalTo("admin"))
						.willReturn(okJson("[{\"login\": \"bob\"}]"))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/members"))
						.withQueryParam("role", equalTo("member"))
						.willReturn(okJson("[{\"login\": \"alice\"}]"))
		);

		OrganizationState state = reader.fetchState(
				"my-org",
				ManagedGroups.of(
						new Drifty.OrgManaged(
								Drifty.ManageMode.ONLY,
								List.of(
										Drifty.OrgGroupName.ORG_TEAMS,
										Drifty.OrgGroupName.ORG_MEMBERS
								)
						)
				)
		);

		assertThat(state.teams()).containsExactly(
				new ActualTeam(
						1,
						"core",
						"Core",
						"",
						"closed",
						"notifications_enabled",
						null,
						Set.of("alice"),
						Set.of("bob"),
						Set.of("carol")
				)
		);
		assertThat(state.owners()).containsExactly("bob");
		assertThat(state.members()).containsExactly(
				new ActualOrgMember("bob", "admin"),
				new ActualOrgMember("alice", "member")
		);
		verify(1, postRequestedFor(urlPathEqualTo("/graphql")));

		OrganizationState settingsOnly = reader
				.fetchState("my-org", ManagedGroups.of(onlySettings().managed));
		assertThat(settingsOnly.teams()).isEmpty();
		assertThat(settingsOnly.members()).isEmpty();
		verify(1, getRequestedFor(urlPathEqualTo("/orgs/my-org/teams")));
		verify(2, getRequestedFor(urlPathEqualTo("/orgs/my-org/members")));
	}

	/**
	 * A runner group's repositories cost one request each and only exist under
	 * {@code selected}; the Actions policy's repository selection the same way.
	 * Neither listing is sent unless its group is managed.
	 */
	@Test
	void runnerGroupsAndActionsRepositoriesAreReadOnlyWhenSelected() {
		stubOrg("null");
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/actions/runner-groups"))
						.willReturn(
								okJson(
										"""
												{"total_count": 2, "runner_groups": [
												  {"id": 1, "name": "Default", "visibility": "all", "default": true,
												   "allows_public_repositories": true, "restricted_to_workflows": false, "selected_workflows": []},
												  {"id": 2, "name": "gpu", "visibility": "selected", "default": false,
												   "allows_public_repositories": false, "restricted_to_workflows": true,
												   "selected_workflows": ["my-org/one/.github/workflows/ci.yml@refs/heads/main"]}
												]}
												"""
								)
						)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/actions/runner-groups/2/repositories"
						)
				).willReturn(
						okJson(
								"""
										{"total_count": 1, "repositories": [{"id": 10, "name": "one"}]}
										"""
						)
				)
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/actions/permissions"))
						.willReturn(
								okJson(
										"""
												{"enabled_repositories": "selected", "allowed_actions": "all"}
												"""
								)
						)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/actions/permissions/repositories"
						)
				).willReturn(
						okJson(
								"""
										{"total_count": 1, "repositories": [{"id": 10, "name": "one", "archived": false}]}
										"""
						)
				)
		);

		OrganizationState state = reader.fetchState(
				"my-org",
				ManagedGroups.of(
						new Drifty.OrgManaged(
								Drifty.ManageMode.ONLY,
								List.of(
										Drifty.OrgGroupName.ORG_RUNNER_GROUPS,
										Drifty.OrgGroupName.ORG_ACTIONS_PERMISSIONS
								)
						)
				)
		);

		assertThat(state.runnerGroups()).containsExactly(
				new ActualRunnerGroup(
						1,
						"Default",
						"all",
						true,
						true,
						false,
						Set.of(),
						List.of()
				),
				new ActualRunnerGroup(
						2,
						"gpu",
						"selected",
						false,
						false,
						true,
						Set.of(
								"my-org/one/.github/workflows/ci.yml@refs/heads/main"
						),
						List.of("one")
				)
		);
		assertThat(state.actionsPermissions().selectedRepositories())
				.containsExactly("one");
		verify(
				0,
				getRequestedFor(
						urlPathEqualTo(
								"/orgs/my-org/actions/runner-groups/1/repositories"
						)
				)
		);

		OrganizationState settingsOnly = reader
				.fetchState("my-org", ManagedGroups.of(onlySettings().managed));
		assertThat(settingsOnly.runnerGroups()).isEmpty();
		verify(
				1,
				getRequestedFor(
						urlPathEqualTo("/orgs/my-org/actions/runner-groups")
				)
		);
	}

	/** The enterprise's to change; matched, it would be renamed or deleted. */
	@Test
	void runnerGroupsOfTheEnterpriseAreLeftOut() {
		stubOrg("null");
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/actions/runner-groups"))
						.willReturn(
								okJson(
										"""
												{"total_count": 2, "runner_groups": [
												  {"id": 3, "name": "GPU", "visibility": "selected", "default": false, "inherited": true},
												  {"id": 4, "name": "own", "visibility": "all", "default": false, "inherited": false}
												]}
												"""
								)
						)
		);

		OrganizationState state = reader.fetchState(
				"my-org",
				ManagedGroups.of(
						new Drifty.OrgManaged(
								Drifty.ManageMode.ONLY,
								List.of(Drifty.OrgGroupName.ORG_RUNNER_GROUPS)
						)
				)
		);

		assertThat(state.runnerGroups()).extracting(ActualRunnerGroup::name)
				.containsExactly("own");
		verify(
				0,
				getRequestedFor(
						urlPathEqualTo(
								"/orgs/my-org/actions/runner-groups/3/repositories"
						)
				)
		);
	}

	/** Older exports wrote them, and a create would add a second one. */
	@Test
	void aDeclaredRunnerGroupOfTheEnterpriseIsReportedAndNothingIsSent(
			WireMockRuntimeInfo wm
	) {
		stubOrg("null");
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/actions/runner-groups"))
						.willReturn(
								okJson(
										"""
												{"total_count": 1, "runner_groups": [
												  {"id": 3, "name": "GPU", "visibility": "all", "default": false, "inherited": true}
												]}
												"""
								)
						)
		);
		var desired = onlySettings()
				.withRunnerGroups(Map.of("gpu", Desired.runnerGroup()))
				.withManaged(
						new Drifty.OrgManaged(
								Drifty.ManageMode.ONLY,
								List.of(Drifty.OrgGroupName.ORG_RUNNER_GROUPS)
						)
				);
		String reason = "belongs to the enterprise, which alone can change it: remove it from the config";

		var checked = checker.check("my-org", desired, List.of());
		assertThat(checked.diffs())
				.containsExactly("org_runner_groups.gpu: " + reason);
		assertThat(checked.fixPreview()).isEmpty();

		var fixed = new OrganizationChecker(
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				true,
				Map.of(),
				new DriftyState()
		).check("my-org", desired, List.of());
		assertThat(fixed.fixReports())
				.extracting(CheckResult.FixReport::message)
				.containsExactly(
						"org_runner_groups.gpu: LEFT ALONE (" + reason + ")"
				);
		verify(0, postRequestedFor(anyUrl()));
		verify(0, patchRequestedFor(anyUrl()));
	}

}
