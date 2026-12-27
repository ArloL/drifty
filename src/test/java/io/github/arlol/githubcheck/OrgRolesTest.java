package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.github.tomakehurst.wiremock.client.MappingBuilder;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.stubbing.Scenario;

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
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme/members"))
						.willReturn(okJson("[]"))
		);
		wm.stubFor(
				get(urlPathEqualTo("/user"))
						.willReturn(okJson("{\"login\": \"creator\"}"))
		);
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
								"LEFT ALONE (drifty does not take away a role it did not give)"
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
		assertThat(messages(run(true, declared))).hasSize(2)
				.allMatch(message -> message.contains(": FAILED ("));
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

		assertThat(messages(run(true, declared))).hasSize(5)
				.allMatch(
						message -> message.contains(
								message.contains(".users.") ? ": LEFT ALONE ("
										: ": FAILED ("
						)
				);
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

	private static final String HELD = "not given while it or a team below it has undeclared members: ";

	/**
	 * The strongest right after an owner's is not for people drifty objects to.
	 */
	@Test
	void aTeamWithUndeclaredPeopleGetsNoRole() {
		members("security", List.of("Alice", "mallory"), List.of("rob"));
		members("ops", List.of("bob"), List.of("alice"));
		var teams = Map.of(
				"Security",
				Desired.team().withMembers(List.of("alice")),
				// Whoever is declared as the one and is the other is declared.
				"ops",
				Desired.team().withMaintainers(List.of("bob", "alice"))
		);
		var declared = Map.of(
				"security_manager",
				role(List.of("ops", "security"), List.of("octocat"))
		);

		var check = run(false, teams, declared);
		assertThat(rolesOnly(check.diffs())).containsExactly(
				"org_roles.security_manager.teams.ops: missing",
				"org_roles.security_manager.teams.security: " + HELD
						+ "mallory (security), rob (security)",
				"org_roles.security_manager.users.octocat: missing"
		);
		assertThat(check.fixPreview()).contains("org_roles");
		assertThat(
				run(
						false,
						teams,
						Map.of("security_manager", role(List.of("security")))
				).fixPreview()
		).doesNotContain("org_roles");

		assertThat(
				rolesOnly(messages(run(true, teams, declared)))
		).containsExactlyInAnyOrder(
				"org_roles.security_manager.teams.ops: FIXED",
				"org_roles.security_manager.users.octocat: FIXED",
				"org_roles.security_manager.teams.security: LEFT ALONE (" + HELD
						+ "mallory (security), rob (security))"
		);
		assertThat(GITHUB.writes()).hasSize(2)
				.noneMatch(write -> write.contains("teams/security"));

		// The next run, once they are gone.
		members("security", List.of("alice"), List.of());
		assertThat(
				rolesOnly(
						messages(
								run(
										true,
										teams,
										Map.of(
												"security_manager",
												role(List.of("security"))
										)
								)
						)
				)
		).containsExactly("org_roles.security_manager.teams.security: FIXED");
	}

	@Test
	void aTeamDriftyDoesNotCompareGetsItsRole() {
		members("security", List.of("mallory"), List.of());
		members("ops", List.of(), List.of());
		var declared = Map.of("security_manager", role(List.of("security")));
		String fixed = "org_roles.security_manager.teams.security: FIXED";

		assertThat(
				rolesOnly(
						messages(
								run(
										true,
										Map.of("ops", Desired.team()),
										declared
								)
						)
				)
		).containsExactly(fixed);
		// Declared, but `managed` leaves the teams out.
		assertThat(
				messages(
						run(
								true,
								Map.of("security", Desired.team()),
								declared,
								Drifty.OrgGroupName.ORG_ROLES
						)
				)
		).containsExactly(fixed);
	}

	private static final Map<String, Drifty.OrganizationRole> FOR_SECURITY = Map
			.of("security_manager", role(List.of("security")));

	/** They would get the role too, and the same run reports them. */
	@Test
	void anUndeclaredPersonOfAChildTeamKeepsTheParentFromItsRole() {
		nested();
		members("security", List.of(), List.of(), "alice", "mallory");
		members("ops", List.of(), List.of(), "alice", "mallory");
		members("night", List.of("alice", "mallory"), List.of());
		var night = Desired.team()
				.withName("Night")
				.withParent("ops")
				.withMembers(List.of("Alice"));

		for (var teams : List.of(
				Map.of("Night", night),
				Map.of("security", Desired.team(), "night", night)
		)) {
			assertThat(rolesOnly(run(false, teams, FOR_SECURITY).diffs()))
					.containsExactly(
							"org_roles.security_manager.teams.security: " + HELD
									+ "mallory (night)"
					);
			assertThat(
					rolesOnly(messages(run(true, teams, FOR_SECURITY)))
			).containsExactly(
					"org_roles.security_manager.teams.security: LEFT ALONE ("
							+ HELD + "mallory (night))"
			);
		}
		assertThat(GITHUB.writes()).isEmpty();
	}

	/** Or the role would wait for good for people no run mentions. */
	@Test
	void thePeopleOfATeamWithoutAnEntryDoNotKeepTheRoleBack() {
		nested();
		members("security", List.of("bob"), List.of("rob"), "alice", "carol");
		members("ops", List.of("alice"), List.of(), "carol");
		members("night", List.of("carol"), List.of());

		for (var teams : List.of(
				// Only the team in the middle has one.
				Map.of(
						"ops",
						Desired.team()
								.withParent("security")
								.withMembers(List.of("alice"))
				),
				// Only the team with the role has one.
				Map.of(
						"security",
						Desired.team()
								.withMembers(List.of("bob"))
								.withMaintainers(List.of("rob"))
				)
		)) {
			assertThat(rolesOnly(run(false, teams, FOR_SECURITY).diffs()))
					.containsExactly(
							"org_roles.security_manager.teams.security: missing"
					);
			assertThat(rolesOnly(messages(run(true, teams, FOR_SECURITY))))
					.containsExactly(
							"org_roles.security_manager.teams.security: FIXED"
					);
		}
	}

	/**
	 * Its people are declared for another place, and would get the role by a
	 * move that did not happen.
	 */
	@Test
	void aTeamTheConfigPlacesElsewhereDeclaresNobodyForTheTeamAbove() {
		nested();
		members("security", List.of("alice"), List.of(), "bob", "carol");
		members("ops", List.of("bob"), List.of(), "carol");
		members("night", List.of("carol"), List.of());
		var security = Desired.team().withMembers(List.of("alice"));
		var ops = Desired.team().withMembers(List.of("bob"));
		var night = Desired.team()
				.withParent("ops")
				.withMembers(List.of("carol"));
		String misplaced = "ops, which the config does not put under security";
		String held = HELD + "bob (" + misplaced + "), carol (night, below "
				+ misplaced + ")";

		// GitHub refuses the move.
		wm.stubFor(
				patch(urlPathEqualTo("/orgs/acme/teams/ops")).willReturn(
						aResponse().withStatus(422)
								.withBody("{\"message\": \"no\"}")
				)
		);
		var teams = Map.of("security", security, "ops", ops, "night", night);
		assertThat(rolesOnly(run(false, teams, FOR_SECURITY).diffs()))
				.containsExactly(
						"org_roles.security_manager.teams.security: " + held
				);
		assertThat(rolesOnly(messages(run(true, teams, FOR_SECURITY))))
				.containsExactly(
						"org_roles.security_manager.teams.security: FAILED ("
								+ held + ")"
				);
		assertThat(GITHUB.writes()).isEmpty();

		// Once it has moved, they are no longer in the team with the role.
		wm.stubFor(
				patch(urlPathEqualTo("/orgs/acme/teams/ops")).inScenario("move")
						.willSetStateTo("moved")
						.willReturn(okJson("{}"))
		);
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme/teams")).inScenario("move")
						.whenScenarioStateIs("moved")
						.willReturn(
								okJson(
										"""
												[{"id": 1, "name": "Security", "slug": "security"},
												 {"id": 2, "name": "Ops", "slug": "ops"},
												 {"id": 3, "name": "Night", "slug": "night",
												  "parent": {"id": 2, "slug": "ops"}}]
												"""
								)
						)
		);
		assertThat(rolesOnly(messages(run(true, teams, FOR_SECURITY))))
				.containsExactly(
						"org_roles.security_manager.teams.security: FIXED"
				);
	}

	/** Here drifty only reports the move, as it would show a secret team. */
	@Test
	void aMoveThatIsOnlyReportedKeepsTheRoleBack() {
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme/teams")).willReturn(
						okJson(
								"""
										[{"id": 1, "name": "Security", "slug": "security", "privacy": "closed"},
										 {"id": 2, "name": "Ops", "slug": "ops", "privacy": "closed",
										  "parent": {"id": 1, "slug": "security"}},
										 {"id": 3, "name": "Eng", "slug": "eng", "privacy": "secret"}]
										"""
						)
				)
		);
		members("security", List.of(), List.of(), "bob");
		members("ops", List.of("bob"), List.of());
		members("eng", List.of(), List.of());

		assertThat(
				rolesOnly(
						messages(
								run(
										true,
										Map.of(
												"security",
												Desired.team(),
												"ops",
												Desired.team()
														.withParent("eng")
														.withMembers(
																List.of("bob")
														),
												"eng",
												Desired.team()
										),
										FOR_SECURITY
								)
						)
				)
		).containsExactly(
				"org_roles.security_manager.teams.security: FAILED (" + HELD
						+ "bob (ops, which the config does not put under security))"
		);
	}

	/** The same run reports them, under {@code members}. */
	@Test
	void somebodyMembersDoesNotNameKeepsTheRoleBackWithoutAnEntry() {
		nested();
		members("security", List.of("alice", "mallory"), List.of(), "rob");
		members("ops", List.of("rob"), List.of());
		members("night", List.of(), List.of("root"));
		organizationMembers();
		Map<String, Drifty.OrgRole> declared = Map.of(
				"Alice",
				Drifty.OrgRole.MEMBER,
				"root",
				Drifty.OrgRole.ADMIN
		);
		var both = List.of(
				Drifty.OrgGroupName.ORG_TEAMS,
				Drifty.OrgGroupName.ORG_MEMBERS,
				Drifty.OrgGroupName.ORG_ROLES
		);
		String path = "org_roles.security_manager.teams.security: ";
		String held = HELD
				+ "mallory (security, missing from members), rob (ops, missing from members)";

		for (var teams : List.of(
				Map.<String, Drifty.Team>of(),
				// Its entry names them, but nobody has decided on members.
				Map.of(
						"security",
						Desired.team().withMembers(List.of("alice", "mallory"))
				)
		)) {
			assertThat(rolesOnly(run(false, teams, declared, both).diffs()))
					.containsExactly(path + held);
			assertThat(rolesOnly(messages(run(true, teams, declared, both))))
					.containsExactly(path + "LEFT ALONE (" + held + ")");
		}
		assertThat(GITHUB.writes()).isEmpty();

		// Managed without an entry: everybody is reported there.
		String everybody = HELD
				+ "alice (security, missing from members), mallory (security, missing from members), rob (ops, missing from members), root (night, missing from members)";
		assertThat(rolesOnly(run(false, Map.of(), Map.of(), both).diffs()))
				.containsExactly(path + everybody);
		assertThat(rolesOnly(messages(run(true, Map.of(), Map.of(), both))))
				.containsExactly(path + "LEFT ALONE (" + everybody + ")");
		// Not managed: nobody is reported there.
		assertThat(
				rolesOnly(
						run(
								false,
								Map.of(),
								declared,
								List.of(
										Drifty.OrgGroupName.ORG_TEAMS,
										Drifty.OrgGroupName.ORG_ROLES
								)
						).diffs()
				)
		).containsExactly(path + "missing");
		// The check has not read the teams here, but the fix does.
		assertThat(
				rolesOnly(
						messages(
								run(
										true,
										Map.of(),
										declared,
										List.of(
												Drifty.OrgGroupName.ORG_MEMBERS,
												Drifty.OrgGroupName.ORG_ROLES
										)
								)
						)
				)
		).containsExactly(path + "FAILED (" + held + ")");
	}

	/** Nothing holds it back, so the report has to say it. */
	@Test
	void aNewParentIsReportedWithTheUndeclaredPeopleItReaches() {
		wm.stubFor(get(urlPathEqualTo("/orgs/acme/teams")).willReturn(okJson("""
				[{"id": 1, "name": "Security", "slug": "security"},
				 {"id": 2, "name": "Ops", "slug": "ops"},
				 {"id": 3, "name": "Night", "slug": "night",
				  "parent": {"id": 2, "slug": "ops"}}]
				""")));
		members("security", List.of(), List.of());
		members("ops", List.of("alice"), List.of("mallory"), "carol", "rob");
		members("night", List.of("carol", "rob"), List.of());
		var ops = Desired.team()
				.withDescription("new")
				.withParent("security")
				.withMembers(List.of("alice"));
		var night = Desired.team()
				.withParent("ops")
				.withMembers(List.of("carol"));

		assertThat(
				messages(
						run(true, Map.of("ops", ops, "night", night), Map.of())
				)
		).contains(
				"org_teams.ops.description: FIXED",
				"org_teams.ops.parent: FIXED (undeclared members who now have what security has, its organization roles included: mallory (ops), rob (night))"
		);
		assertThat(
				messages(
						run(
								true,
								Map.of(
										"ops",
										ops.withMembers(
												List.of("alice", "mallory")
										)
								),
								Map.of()
						)
				)
		).contains("org_teams.ops.parent: FIXED");
	}

	/** With or without an entry for their team, and even if it names them. */
	@Test
	void aNewParentIsReportedWithWhomMembersDoesNotName() {
		wm.stubFor(get(urlPathEqualTo("/orgs/acme/teams")).willReturn(okJson("""
				[{"id": 1, "name": "Security", "slug": "security"},
				 {"id": 2, "name": "Ops", "slug": "ops"},
				 {"id": 3, "name": "Night", "slug": "night",
				  "parent": {"id": 2, "slug": "ops"}}]
				""")));
		members("security", List.of(), List.of());
		members("ops", List.of("alice", "mallory"), List.of(), "rob");
		members("night", List.of("rob"), List.of("root"));
		organizationMembers();
		var teams = Map.of(
				"ops",
				Desired.team()
						.withParent("security")
						.withMembers(List.of("mallory"))
		);
		var declared = Map.of(
				"Alice",
				Drifty.OrgRole.MEMBER,
				"root",
				Drifty.OrgRole.ADMIN
		);
		String fixed = "org_teams.ops.parent: FIXED (undeclared members who now have what security has, its organization roles included: alice (ops)";

		assertThat(
				messages(
						run(
								true,
								teams,
								declared,
								List.of(
										Drifty.OrgGroupName.ORG_TEAMS,
										Drifty.OrgGroupName.ORG_MEMBERS
								)
						)
				)
		).contains(
				fixed + ", mallory (ops, missing from members), rob (night, missing from members))"
		);
		assertThat(
				messages(
						run(
								true,
								teams,
								declared,
								List.of(Drifty.OrgGroupName.ORG_TEAMS)
						)
				)
		).contains(fixed + ")");
	}

	private static void organizationMembers() {
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme/members"))
						.withQueryParam("role", equalTo("member"))
						.willReturn(
								okJson(
										"""
												[{"login": "alice"}, {"login": "mallory"}, {"login": "rob"}]
												"""
								)
						)
		);
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme/members"))
						.withQueryParam("role", equalTo("admin"))
						.willReturn(okJson("[{\"login\": \"root\"}]"))
		);
	}

	@Test
	void whoeverIsDeclaredInATeamBelowDoesNotKeepTheRoleBack() {
		nested();
		members("security", List.of("bob"), List.of(), "alice", "carol");
		members("ops", List.of("carol"), List.of(), "alice");
		members("night", List.of(), List.of("alice"));
		var teams = Map.of(
				"security",
				Desired.team().withMembers(List.of("bob")),
				"ops",
				Desired.team()
						.withParent("Security")
						.withMembers(List.of("carol")),
				"night",
				Desired.team()
						.withParent("ops")
						.withMaintainers(List.of("alice"))
		);

		assertThat(rolesOnly(run(false, teams, FOR_SECURITY).diffs()))
				.containsExactly(
						"org_roles.security_manager.teams.security: missing"
				);
		assertThat(rolesOnly(messages(run(true, teams, FOR_SECURITY))))
				.containsExactly(
						"org_roles.security_manager.teams.security: FIXED"
				);
	}

	/** Of the team below alone: the one above names them for its own role. */
	@Test
	void whoeverIsDeclaredOnlyInATeamAboveKeepsTheRoleBack() {
		nested();
		members("security", List.of("alice"), List.of());
		members("ops", List.of("alice"), List.of());
		members("night", List.of(), List.of());

		assertThat(
				rolesOnly(
						messages(
								run(
										true,
										Map.of(
												"security",
												Desired.team()
														.withMembers(
																List.of("alice")
														),
												"ops",
												Desired.team()
														.withParent("security")
										),
										Map.of(
												"security_manager",
												role(List.of("ops", "security"))
										)
								)
						)
				)
		).containsExactlyInAnyOrder(
				"org_roles.security_manager.teams.ops: LEFT ALONE (" + HELD
						+ "alice (ops))",
				"org_roles.security_manager.teams.security: FIXED"
		);
	}

	@Test
	void anyEntryUpToTheTeamWithTheRoleNamesSomebodyForIt() {
		wm.stubFor(get(urlPathEqualTo("/orgs/acme/teams")).willReturn(okJson("""
				[{"id": 1, "name": "Security", "slug": "security"},
				 {"id": 2, "name": "Ops", "slug": "ops",
				  "parent": {"id": 1, "slug": "security"}},
				 {"id": 3, "name": "Night", "slug": "night",
				  "parent": {"id": 2, "slug": "ops"}},
				 {"id": 4, "name": "Day", "slug": "day",
				  "parent": {"id": 1, "slug": "security"}}]
				""")));
		members("security", List.of(), List.of(), "alice", "bob", "carol");
		members("ops", List.of(), List.of(), "alice", "bob", "carol");
		members("night", List.of("alice", "bob"), List.of("carol"));
		members("day", List.of(), List.of());
		var security = Desired.team().withMembers(List.of("alice"));
		var ops = Desired.team().withMembers(List.of("bob"));
		var night = Desired.team().withParent("ops");
		// Beside their team and not above it, so it names carol for nobody.
		var day = Desired.team()
				.withParent("security")
				.withMembers(List.of("carol"));

		assertThat(
				rolesOnly(
						run(
								false,
								Map.of(
										"security",
										security,
										"ops",
										ops.withParent("security"),
										"night",
										night,
										"day",
										day
								),
								FOR_SECURITY
						).diffs()
				)
		).containsExactly(
				"org_roles.security_manager.teams.security: " + HELD
						+ "carol (night)"
		);
		// The entry of ops, placed elsewhere, does not count, but the one of
		// the team with the role does.
		String misplaced = " (night, below ops, which the config does not put under security)";
		assertThat(
				rolesOnly(
						run(
								false,
								Map.of(
										"security",
										security,
										"ops",
										ops,
										"night",
										night
								),
								FOR_SECURITY
						).diffs()
				)
		).containsExactly(
				"org_roles.security_manager.teams.security: " + HELD + "bob"
						+ misplaced + ", carol" + misplaced
		);
	}

	@Test
	void aTeamPutUnderAnotherInTheSameRunCounts() {
		members("ops", List.of("mallory"), List.of());
		wm.stubFor(
				people("security").inScenario("move")
						.whenScenarioStateIs(Scenario.STARTED)
						.willReturn(okJson(team(List.of(), List.of())))
		);
		wm.stubFor(
				people("security").inScenario("move")
						.whenScenarioStateIs("moved")
						.willReturn(
								okJson(team(List.of(), List.of(), "mallory"))
						)
		);
		wm.stubFor(
				patch(urlPathEqualTo("/orgs/acme/teams/ops")).inScenario("move")
						.willSetStateTo("moved")
						.willReturn(okJson("{}"))
		);
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme/teams")).inScenario("move")
						.whenScenarioStateIs("moved")
						.willReturn(
								okJson(
										"""
												[{"id": 1, "name": "Security", "slug": "security"},
												 {"id": 2, "name": "Ops", "slug": "ops",
												  "parent": {"id": 1, "slug": "security"}}]
												"""
								)
						)
		);
		var teams = Map.of("ops", Desired.team().withParent("security"));

		assertThat(rolesOnly(run(false, teams, FOR_SECURITY).diffs()))
				.containsExactly(
						"org_roles.security_manager.teams.security: missing"
				);
		assertThat(rolesOnly(messages(run(true, teams, FOR_SECURITY))))
				.containsExactly(
						"org_roles.security_manager.teams.security: FAILED ("
								+ HELD + "mallory (ops))"
				);
		assertThat(GITHUB.writes()).isEmpty();
	}

	/** A failed look at the team is no permission. */
	@Test
	void aTeamWhosePeopleCannotBeReadGetsNoRole() {
		members("ops", List.of(), List.of());
		wm.stubFor(
				people("security").inScenario("read")
						.whenScenarioStateIs(Scenario.STARTED)
						.willSetStateTo("compared")
						.willReturn(okJson(team(List.of(), List.of())))
		);
		wm.stubFor(
				people("security").inScenario("read")
						.whenScenarioStateIs("compared")
						.willReturn(aResponse().withStatus(403).withBody("{}"))
		);

		assertThat(
				rolesOnly(
						messages(
								run(
										true,
										Map.of("security", Desired.team()),
										Map.of(
												"security_manager",
												role(List.of("security"))
										)
								)
						)
				)
		).singleElement()
				.asString()
				.startsWith(
						"org_roles.security_manager.teams.security: FAILED (HTTP 403"
				);
		assertThat(GITHUB.writes()).isEmpty();
	}

	@Test
	void aTeamGetsItsRoleInTheRunThatCreatesIt() {
		createsSecurity();
		members("security", List.of("alice"), List.of("creator"));

		assertThat(
				messages(
						run(
								true,
								Map.of(
										"security",
										Desired.team()
												.withMembers(List.of("alice"))
												.withMaintainers(
														List.of("creator")
												)
								),
								Map.of(
										"security_manager",
										role(List.of("security"))
								)
						)
				)
		).containsExactly(
				"org_teams.security: FIXED",
				"org_roles.security_manager.teams.security: FIXED"
		);
	}

	@Test
	void anUndeclaredCreatorWhoIsTakenOutAgainDoesNotKeepTheRoleBack() {
		createsSecurity();
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme/members"))
						.willReturn(okJson("[{\"login\": \"creator\"}]"))
		);
		wm.stubFor(
				people("security").inScenario("creator")
						.whenScenarioStateIs(Scenario.STARTED)
						.willReturn(okJson(team(List.of(), List.of("creator"))))
		);
		wm.stubFor(
				delete(
						urlPathEqualTo(
								"/orgs/acme/teams/security/memberships/creator"
						)
				).inScenario("creator")
						.willSetStateTo("out")
						.willReturn(aResponse().withStatus(204))
		);
		wm.stubFor(
				people("security").inScenario("creator")
						.whenScenarioStateIs("out")
						.willReturn(okJson(team(List.of(), List.of())))
		);

		assertThat(
				messages(
						run(
								true,
								Map.of("security", Desired.team()),
								FOR_SECURITY
						)
				)
		).containsExactly(
				"org_teams.security: FIXED",
				"org_roles.security_manager.teams.security: FIXED"
		);
	}

	/** Who is no owner of the organization stays in the team they create. */
	@Test
	void aTeamsUndeclaredCreatorKeepsItFromItsRole() {
		createsSecurity();
		members("security", List.of(), List.of("creator"));

		assertThat(
				messages(
						run(
								true,
								Map.of("security", Desired.team()),
								Map.of(
										"security_manager",
										role(List.of("security"))
								)
						)
				)
		).hasSize(2)
				.anyMatch(line -> line.startsWith("org_teams.security: FAILED"))
				.contains(
						"org_roles.security_manager.teams.security: FAILED ("
								+ HELD + "creator (security))"
				);
		assertThat(GITHUB.writes()).isEmpty();
	}

	/** No team at first, and {@code security} once it has been created. */
	private static void createsSecurity() {
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme/teams")).inScenario("create")
						.whenScenarioStateIs(Scenario.STARTED)
						.willReturn(okJson("[]"))
		);
		wm.stubFor(
				post(urlPathEqualTo("/orgs/acme/teams")).inScenario("create")
						.willSetStateTo("created")
						.willReturn(
								aResponse().withStatus(201)
										.withBody(
												"{\"id\": 1, \"name\": \"security\", \"slug\": \"security\"}"
										)
						)
		);
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme/teams")).inScenario("create")
						.whenScenarioStateIs("created")
						.willReturn(
								okJson(
										"[{\"id\": 1, \"name\": \"security\", \"slug\": \"security\"}]"
								)
						)
		);
	}

	private static void members(
			String slug,
			List<String> members,
			List<String> maintainers,
			String... ofChildTeams
	) {
		wm.stubFor(
				people(slug).willReturn(
						okJson(team(members, maintainers, ofChildTeams))
				)
		);
	}

	/** {@code security}, over {@code ops}, over {@code night}. */
	private static void nested() {
		wm.stubFor(get(urlPathEqualTo("/orgs/acme/teams")).willReturn(okJson("""
				[{"id": 1, "name": "Security", "slug": "security"},
				 {"id": 2, "name": "Ops", "slug": "ops",
				  "parent": {"id": 1, "slug": "security"}},
				 {"id": 3, "name": "Night", "slug": "night",
				  "parent": {"id": 2, "slug": "ops"}}]
				""")));
	}

	/** What asks for the people of a team. */
	private static MappingBuilder people(String slug) {
		return post(urlPathEqualTo("/graphql")).withRequestBody(
				matchingJsonPath("$.variables.team", equalTo(slug))
		);
	}

	private static String team(
			List<String> members,
			List<String> maintainers,
			String... ofChildTeams
	) {
		String direct = Stream
				.concat(
						members.stream().map(login -> edge("MEMBER", login)),
						maintainers.stream()
								.map(login -> edge("MAINTAINER", login))
				)
				.collect(Collectors.joining(","));
		return """
				{"data": {"organization": {"team": {
				 "members": {"pageInfo": {"hasNextPage": false}, "edges": [%s]},
				 "childTeams": {"pageInfo": {"hasNextPage": false}, "nodes": [%s]}
				}}}}
				"""
				.formatted(
						direct,
						Stream.of(ofChildTeams)
								.map(login -> "{\"login\": \"" + login + "\"}")
								.collect(Collectors.joining(","))
				);
	}

	private static String edge(String role, String login) {
		return """
				{"role": "%s", "node": {"login": "%s"}}"""
				.formatted(role, login);
	}

	private static List<String> rolesOnly(List<String> lines) {
		return lines.stream()
				.filter(line -> line.startsWith("org_roles"))
				.toList();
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
	void whatAnOrganizationKeepsIsNoneOfItsFailedFixes() {
		GITHUB.has(MANAGER + "/users?per_page=100", """
				[{"login": "mallory", "assignment": "direct"}]
				""");
		wm.stubFor(
				put(
						urlPathEqualTo(
								"/orgs/acme/organization-roles/users/stranger/138"
						)
				).willReturn(aResponse().withStatus(422).withBody("{}"))
		);

		var entry = run(
				true,
				Map.of("security_manager", role(List.of(), List.of("stranger")))
		);
		var result = new CheckResult(List.of(entry), List.of());

		assertThat(messages(entry)).hasSize(2)
				.contains(
						"org_roles.security_manager.users.mallory: LEFT ALONE (drifty does not take away a role it did not give)"
				);
		assertThat(result.fixFailures()).singleElement()
				.asString()
				.startsWith(
						"acme: org_roles.security_manager.users.stranger: FAILED (HTTP 422"
				);
		assertThat(result.hasDrift()).isTrue();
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
		return run(fix, Map.of(), roles, Drifty.OrgGroupName.ORG_ROLES);
	}

	private static CheckResult.Entry run(
			boolean fix,
			Map<String, Drifty.Team> teams,
			Map<String, Drifty.OrganizationRole> roles
	) {
		return run(
				fix,
				teams,
				roles,
				Drifty.OrgGroupName.ORG_TEAMS,
				Drifty.OrgGroupName.ORG_ROLES
		);
	}

	private static CheckResult.Entry run(
			boolean fix,
			Map<String, Drifty.Team> teams,
			@Nullable Map<String, Drifty.OrganizationRole> roles,
			Drifty.OrgGroupName... managed
	) {
		return run(
				fix,
				Desired.organization()
						.withTeams(teams)
						.withOrganizationRoles(roles),
				List.of(managed)
		);
	}

	private static CheckResult.Entry run(
			boolean fix,
			Map<String, Drifty.Team> teams,
			Map<String, Drifty.OrgRole> members,
			List<Drifty.OrgGroupName> managed
	) {
		return run(
				fix,
				Desired.organization()
						.withTeams(teams)
						.withMembers(members)
						.withOrganizationRoles(FOR_SECURITY),
				managed
		);
	}

	private static CheckResult.Entry run(
			boolean fix,
			Drifty.Organization desired,
			List<Drifty.OrgGroupName> managed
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
				desired.withManaged(
						new Drifty.OrgManaged(Drifty.ManageMode.ONLY, managed)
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
