package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.SettingsServer;

/** Who has a role in an organization, through the checker. */
class OrgRolesTest {

	private static final String ROLES = "/organization-roles";
	private static final String MANAGER = "/organization-roles/138";
	private static final String READER = "/organization-roles/8132";

	private static final SettingsServer GITHUB = new SettingsServer();

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(GITHUB))
			.build();

	/** GitHub's answers, cut from those of 2026-12-26. */
	@BeforeEach
	void setUp() {
		GITHUB.reset();
		serve(ROLES, """
				{"total_count": 2, "roles": [
				 {"id": 8132, "name": "all_repo_read", "source": "Predefined"},
				 {"id": 138, "name": "security_manager", "source": "Predefined"}
				]}
				""");
		for (String role : List.of(MANAGER, READER)) {
			serve(role + "/teams?per_page=100", "[]");
			serve(role + "/users?per_page=100", "[]");
		}
		for (String holder : List
				.of("teams/security", "teams/ops", "users/octocat")) {
			serve("/organization-roles/" + holder + "/138", "null");
			serve("/organization-roles/" + holder + "/8132", "null");
		}
		wm.stubFor(any(anyUrl()).willReturn(ok()));
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme"))
						.willReturn(okJson("{\"login\": \"acme\"}"))
		);
		wm.stubFor(get(urlPathEqualTo("/orgs/acme/teams")).willReturn(okJson("""
				[{"id": 1, "name": "Security", "slug": "security"},
				 {"id": 2, "name": "Ops", "slug": "ops"}]
				""")));
	}

	private static void serve(String path, String value) {
		GITHUB.serve(path, value, 204, (old, _) -> old);
	}

	@Test
	void undeclaredSendsNothing() {
		assertThat(run(true, null).status()).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
	}

	@Test
	void whatIsDeclaredIsGiven() {
		var declared = Map.of(
				"security_manager",
				role(List.of("security"), List.of("octocat")),
				"all_repo_read",
				role(List.of("ops"))
		);

		var check = run(false, declared);
		assertThat(check.diffs()).containsExactly(
				"org_roles.all_repo_read.teams.ops: missing",
				"org_roles.security_manager.teams.security: missing",
				"org_roles.security_manager.users.octocat: missing"
		);
		assertThat(check.fixPreview()).containsExactly("org_roles");
		assertThat(GITHUB.writes()).isEmpty();

		assertThat(run(true, declared).fixReports()).hasSize(3)
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.writes().stream().map(String::strip)).containsExactly(
				"PUT /organization-roles/teams/ops/8132",
				"PUT /organization-roles/teams/security/138",
				"PUT /organization-roles/users/octocat/138"
		);
	}

	/**
	 * GitHub lists a team's members among the role's users. Somebody with both
	 * is {@code mixed}, which is what a fix of {@code indirect} leads to.
	 */
	@Test
	void aRoleThroughATeamIsNotOnesOwn() {
		GITHUB.has(MANAGER + "/teams?per_page=100", """
				[{"slug": "Security", "assignment": "direct"},
				 {"slug": "child", "assignment": "indirect"}]
				""");
		GITHUB.has(MANAGER + "/users?per_page=100", """
				[{"login": "hubot", "assignment": "indirect",
				  "inherited_from": [{"slug": "security"}]},
				 {"login": "Octocat", "assignment": "mixed"}]
				""");

		assertThat(
				run(
						true,
						Map.of(
								"security_manager",
								role(List.of("security"), List.of("octocat"))
						)
				).status()
		).isEqualTo(CheckResult.Status.OK);
		assertThat(
				run(
						false,
						Map.of(
								"security_manager",
								role(List.of("security"), List.of("hubot"))
						)
				).diffs()
		).containsExactly(
				"org_roles.security_manager.users.hubot: missing",
				"org_roles.security_manager.users.Octocat: extra (should not exist)"
		);
	}

	@Test
	void whoeverHasARoleBesidesIsReportedAndKeepsIt() {
		GITHUB.has(MANAGER + "/teams?per_page=100", """
				[{"slug": "ops", "assignment": "direct"}]
				""");
		GITHUB.has(READER + "/users?per_page=100", """
				[{"login": "stray", "assignment": "direct"}]
				""");
		var declared = Map.of("security_manager", role(List.of()));

		var check = run(false, declared);
		assertThat(check.diffs()).containsExactly(
				"org_roles.all_repo_read.users.stray: extra (should not exist)",
				"org_roles.security_manager.teams.ops: extra (should not exist)"
		);
		assertThat(check.fixPreview()).isEmpty();
		assertThat(run(false, Map.of()).diffs()).hasSize(2);

		assertThat(messages(run(true, declared))).hasSize(2)
				.allMatch(
						message -> message.endsWith(
								"FAILED (drifty does not take away a role it did not give)"
						)
				);
		assertThat(GITHUB.writes()).isEmpty();
	}

	@Test
	void anUnknownRoleKeepsEverythingFromBeingSent() {
		var declared = Map.of(
				"Security_Manager",
				role(List.of("security")),
				"all_repo_read",
				role(List.of("ops"))
		);

		var check = run(false, declared);
		assertThat(check.diffs()).containsExactly(
				"org_roles.Security_Manager: no such organization role, only all_repo_read, security_manager",
				"org_roles.all_repo_read.teams.ops: missing"
		);
		assertThat(check.fixPreview()).isEmpty();
		assertThat(run(true, declared).fixReports()).hasSize(2)
				.noneMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.writes()).isEmpty();
	}

	/** Whether GitHub allows it, nobody has tried. */
	@Test
	void aNameTwoRolesHaveKeepsEverythingFromBeingSent() {
		GITHUB.has(
				ROLES,
				"""
						{"total_count": 3, "roles": [
						 {"id": 8132, "name": "security_manager", "source": "Organization"},
						 {"id": 138, "name": "security_manager", "source": "Predefined"},
						 {"id": 9, "name": "all_repo_read", "source": "Predefined"}
						]}
						"""
		);
		serve("/organization-roles/9/teams?per_page=100", "[]");
		serve("/organization-roles/9/users?per_page=100", "[]");
		GITHUB.has(MANAGER + "/users?per_page=100", """
				[{"login": "mallory", "assignment": "direct"}]
				""");
		GITHUB.has(READER + "/users?per_page=100", """
				[{"login": "mallory", "assignment": "direct"},
				 {"login": "octocat", "assignment": "direct"}]
				""");
		var declared = Map.of(
				"security_manager",
				role(List.of("security"), List.of("octocat")),
				"all_repo_read",
				role(List.of("ops"))
		);
		var holders = List.of(
				"org_roles.security_manager (138).users.mallory: extra (should not exist)",
				"org_roles.security_manager (8132).users.mallory: extra (should not exist)",
				"org_roles.security_manager (8132).users.octocat: extra (should not exist)"
		);

		var check = run(false, declared);
		assertThat(check.diffs()).startsWith(
				"org_roles.security_manager: GitHub has 2 organization roles of this name, with the ids 138, 8132",
				"org_roles.all_repo_read.teams.ops: missing"
		).endsWith(holders.toArray(String[]::new)).hasSize(5);
		assertThat(check.fixPreview()).isEmpty();
		assertThat(run(false, Map.of()).diffs())
				.containsExactlyElementsOf(holders);

		assertThat(run(true, declared).fixReports()).hasSize(5)
				.noneMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.writes()).isEmpty();
	}

	@Test
	void anUnknownTeamKeepsEverythingFromBeingSent() {
		assertThat(
				messages(
						run(
								true,
								Map.of(
										"all_repo_read",
										role(
												List.of("OPS"),
												List.of("octocat")
										),
										"security_manager",
										role(List.of("securty"))
								)
						)
				)
		).hasSize(3)
				.allMatch(
						message -> message.contains(
								"names a team acme does not have: securty)"
						)
				);
		assertThat(GITHUB.writes()).isEmpty();
	}

	/** Somebody who is no member of the organization, say. */
	@Test
	void aRefusedGrantDoesNotCostTheOthers() {
		wm.stubFor(
				put(
						urlPathEqualTo(
								"/orgs/acme/organization-roles/users/stranger/138"
						)
				).willReturn(
						aResponse().withStatus(422)
								.withBody(
										"{\"message\": \"Validation Failed\"}"
								)
				)
		);

		assertThat(
				messages(
						run(
								true,
								Map.of(
										"security_manager",
										role(
												List.of("security"),
												List.of("stranger")
										)
								)
						)
				)
		).containsExactlyInAnyOrder(
				"org_roles.security_manager.teams.security: FIXED",
				"org_roles.security_manager.users.stranger: FAILED (HTTP 422 updating /organization-roles/users/stranger/138 on acme: {\"message\": \"Validation Failed\"})"
		);
	}

	@Test
	void aRefusedReadIsReportedAndNothingSent() {
		var declared = Map.of("security_manager", role(List.of("security")));
		for (String path : List.of(ROLES, MANAGER + "/teams?per_page=100")) {
			GITHUB.fail(path, 403, "{\"message\": \"Not yours\"}");

			assertThat(run(false, declared).diffs()).singleElement()
					.asString()
					.startsWith(
							"org_roles: want=[security_manager] unavailable: HTTP 403 GET /organization-roles"
					)
					.endsWith("on acme: Not yours");
			assertThat(run(true, declared).fixReports()).hasSize(1);
		}
		assertThat(GITHUB.writes()).isEmpty();
	}

	private static Drifty.OrganizationRole role(List<String> teams) {
		return role(teams, List.of());
	}

	private static Drifty.OrganizationRole role(
			List<String> teams,
			List<String> users
	) {
		return new Drifty.OrganizationRole(teams, users);
	}

	private static CheckResult.Entry run(
			boolean fix,
			@Nullable Map<String, Drifty.OrganizationRole> roles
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
						.withOrganizationRoles(roles)
						.withManaged(
								new Drifty.OrgManaged(
										Drifty.ManageMode.ONLY,
										List.of(Drifty.OrgGroupName.ORG_ROLES)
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
