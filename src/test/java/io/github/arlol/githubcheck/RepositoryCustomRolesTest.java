package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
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
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.drift.ManagedGroups;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.GraphQlStub;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;

/** Custom repository roles of an organization, for people and for teams. */
class RepositoryCustomRolesTest {

	private static final String REPOSITORY = "/repos/acme/widget";
	private static final String LISTING = REPOSITORY + "/collaborators";
	private static final String ALICE = LISTING + "/alice";
	private static final String ROLE = ALICE + "/permission";
	private static final String TEAMS = REPOSITORY + "/teams";
	private static final String CORE = "/orgs/acme/teams/core/repos/acme/widget";
	private static final String DEFINITIONS = "/orgs/acme/custom-repository-roles";

	private static final String READ = "\"permissions\": {\"pull\": true}";
	private static final String WRITE = "\"permissions\": {\"pull\": true, \"triage\": true, \"push\": true}";

	private static final Drifty.Repository SECURITY = Desired
			.repository("widget")
			.withCollaboratorCustomRoles(Map.of("alice", "security"));

	private static final Drifty.Repository ALICE_AND_BOB = SECURITY
			.withCollaborators(
					Map.of("bob", Drifty.CollaboratorPermission.PULL)
			);

	private static final Drifty.Repository TEAM_SECURITY = Desired
			.repository("widget")
			.withTeamCustomRoles(Map.of("core", "security"));

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options())
			.build();

	@BeforeEach
	void setUp() {
		wm.stubFor(any(anyUrl()).willReturn(ok()));
		wm.stubFor(get(urlPathEqualTo("/orgs/acme/repos")).willReturn(okJson("""
				[{"name": "widget", "archived": false, "visibility": "public"}]
				""")));
		ownedBy("Organization");
		answers(DEFINITIONS, """
				{"total_count": 2, "custom_roles": [
				  {"id": 1, "name": "security", "base_role": "read"},
				  {"id": 2, "name": "Release", "base_role": "write"}]}
				""");
		answers(TEAMS, "[]");
		alice("write", WRITE);
		wm.stubFor(
				put(urlPathEqualTo(ALICE))
						.willReturn(aResponse().withStatus(204))
		);
		wm.stubFor(
				put(urlPathEqualTo(CORE))
						.willReturn(aResponse().withStatus(204))
		);
	}

	private static void answers(String path, String body) {
		wm.stubFor(get(urlPathEqualTo(path)).willReturn(okJson(body)));
	}

	private static void ownedBy(String type) {
		answers(
				REPOSITORY,
				PatchResponse.REPOSITORY.replaceFirst(
						"\\{",
						"{\"owner\": {\"login\": \"acme\", \"type\": \"" + type
								+ "\"},"
				)
		);
	}

	/** alice's highest role. GraphQL answers the level under it. */
	private static void alice(String roleName, String permissions) {
		wm.stubFor(
				GraphQlStub.answering(
						GraphQlStub.sections(
								null,
								null,
								"{\"permission\": \""
										+ (permissions.contains("push")
												? "WRITE"
												: "READ")
										+ "\", \"node\": {\"login\": \"alice\"}}",
								true
						)
				)
		);
		answers(
				LISTING,
				"[{\"login\": \"alice\", \"role_name\": \"" + roleName + "\", "
						+ permissions + "}]"
		);
		answers(ROLE, "{\"role_name\": \"" + roleName + "\"}");
	}

	/** core as the listing has it, and as GitHub names its role. */
	private static void core(String listed, String roleName) {
		answers(
				TEAMS,
				"[{\"slug\": \"core\", \"access_source\": \"direct\", \"permission\": \""
						+ listed + "\", " + WRITE + "}]"
		);
		answers(CORE, "{\"role_name\": \"" + roleName + "\"}");
	}

	private static CheckResult.Entry run(boolean fix, Drifty.Repository desired)
			throws Exception {
		var client = new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token"
		);
		List<CheckResult.Entry> entries = new RepositoryChecker(
				client,
				fix
		).check(
				"acme",
				client.listOrgRepos("acme").orElseThrow(),
				List.of(
						desired.withManaged(
								new Drifty.Managed(
										Drifty.ManageMode.ONLY,
										List.of(Drifty.GroupName.COLLABORATORS)
								)
						)
				)
		);
		assertThat(entries).singleElement();
		assertThat(entries.getFirst().error()).isNull();
		return entries.getFirst();
	}

	private static List<@Nullable String> failures(Drifty.Repository desired)
			throws Exception {
		return run(true, desired).fixReports()
				.stream()
				.filter(report -> !report.fixed())
				.<@Nullable String>map(CheckResult.FixReport::message)
				.toList();
	}

	private static void sent(String path, String role) {
		wm.verify(1, putRequestedFor(anyUrl()));
		wm.verify(
				1,
				putRequestedFor(urlPathEqualTo(path)).withRequestBody(
						equalToJson("{\"permission\": \"" + role + "\"}")
				)
		);
	}

	private static void nothingSent() {
		wm.verify(0, putRequestedFor(anyUrl()));
	}

	@Test
	void aDeclaredRoleGitHubNamesIsNoDrift() throws Exception {
		alice("security", READ);
		core("push", "security");

		assertThat(
				run(
						false,
						SECURITY.withTeamCustomRoles(Map.of("core", "security"))
				).diffs()
		).isEmpty();
		wm.verify(
				getRequestedFor(urlPathEqualTo(CORE)).withHeader(
						"Accept",
						equalTo("application/vnd.github.v3.repository+json")
				)
		);
		wm.verify(0, getRequestedFor(urlPathEqualTo(DEFINITIONS)));
	}

	@Test
	void whoeverHasAnotherRoleIsReported() throws Exception {
		core("push", "write");

		var checked = run(
				false,
				SECURITY.withTeamCustomRoles(Map.of("core", "security"))
		);
		assertThat(checked.diffs()).containsExactly(
				"collaborators.alice: want=role \"security\" got=push (the highest role from any source)",
				"collaborators.teams.core: want=role \"security\" got=push"
		);
		assertThat(checked.fixPreview()).containsExactly("collaborators");
	}

	/** GitHub documents nothing on case, so the name is compared exactly. */
	@Test
	void aRoleInAnotherCaseIsReported() throws Exception {
		alice("Security", READ);

		assertThat(run(false, SECURITY).diffs()).containsExactly(
				"collaborators.alice: want=role \"security\" got=role \"Security\" (the highest role from any source)"
		);
	}

	@Test
	void theFixWritesTheRoleAndConverges() throws Exception {
		answers(ROLE, "{\"role_name\": \"security\"}");

		assertThat(run(true, SECURITY).status())
				.isEqualTo(CheckResult.Status.OK);
		sent(ALICE, "security");

		alice("security", READ);
		assertThat(run(false, SECURITY).diffs()).isEmpty();
	}

	@Test
	void oneCustomRoleReplacesAnother() throws Exception {
		alice("Release", WRITE);
		answers(ROLE, "{\"role_name\": \"security\"}");

		assertThat(failures(SECURITY)).isEmpty();
		sent(ALICE, "security");
	}

	@Test
	void theFixWritesATeamsRoleAndConverges() throws Exception {
		answers(CORE, "{\"role_name\": \"security\"}");

		assertThat(run(false, TEAM_SECURITY).diffs())
				.contains("collaborators.teams.core: missing");
		assertThat(
				failures(
						TEAM_SECURITY.withCollaborators(
								Map.of(
										"alice",
										Drifty.CollaboratorPermission.PUSH
								)
						)
				)
		).isEmpty();
		sent(CORE, "security");

		core("push", "security");
		assertThat(run(false, TEAM_SECURITY).diffs()).containsExactly(
				"collaborators.alice: extra (should not exist)"
		);
	}

	/**
	 * The config may hold only the level an earlier export saw, so a custom
	 * role stays until somebody changes it on GitHub.
	 */
	@Test
	void theWayBackToAStandardRoleIsLeftToGitHub() throws Exception {
		alice("security", READ);
		core("security", "security");
		var standard = Desired.repository("widget")
				.withCollaborators(
						Map.of("alice", Drifty.CollaboratorPermission.PUSH)
				)
				.withTeamPermissions(
						Map.of("core", Drifty.CollaboratorPermission.PULL)
				);

		assertThat(failures(standard)).satisfiesExactlyInAnyOrder(
				reason -> assertThat(reason).contains(
						"role \"security\"",
						"collaboratorCustomRoles"
				),
				reason -> assertThat(reason).contains("teamCustomRoles")
		);
		// Another custom role in the config does not change that.
		assertThat(failures(standard.withTeamCustomRoles(Map.of("x", "nope"))))
				.hasSize(3);
		nothingSent();

		alice("read", READ);
		core("pull", "read");
		run(true, standard.withTeamPermissions(Map.of()));
		sent(ALICE, "push");
	}

	@Test
	void aRoleSomethingHigherHidesIsNeverCalledFixed() throws Exception {
		for (int run = 0; run < 2; run++) {
			assertThat(failures(SECURITY)).singleElement()
					.asString()
					.contains(
							"still answers push, the highest one",
							"a team, the organization's base permission",
							"being an organization owner"
					);
		}
		wm.resetRequests();
		core("push", "maintain");
		assertThat(
				failures(
						TEAM_SECURITY.withCollaborators(
								Map.of(
										"alice",
										Drifty.CollaboratorPermission.PUSH
								)
						)
				)
		).singleElement()
				.asString()
				.contains("still answers maintain", "a parent team");
		sent(CORE, "security");
	}

	@Test
	void aRoleTheOrganizationDoesNotHaveIsNotSent() throws Exception {
		var unknown = Desired.repository("widget")
				.withCollaboratorCustomRoles(Map.of("alice", "release"))
				.withTeamCustomRoles(Map.of("core", "wirte"));

		assertThat(failures(unknown)).containsExactlyInAnyOrder(
				"collaborators.alice: FAILED (acme has no custom repository role \"release\"; GitHub lists \"Release\", \"security\")",
				"collaborators.teams.core: FAILED (acme has no custom repository role \"wirte\"; GitHub lists \"Release\", \"security\")"
		);
		answers(DEFINITIONS, "{\"total_count\": 0, \"custom_roles\": []}");
		assertThat(failures(SECURITY)).singleElement()
				.asString()
				.contains("GitHub lists none");
		nothingSent();
	}

	@Test
	void withoutTheListOfRolesNothingIsSent() throws Exception {
		wm.stubFor(
				get(urlPathEqualTo(DEFINITIONS)).willReturn(
						aResponse().withStatus(
								403
						).withBody("{\"message\": \"Resource not accessible\"}")
				)
		);
		assertThat(failures(SECURITY)).singleElement()
				.asString()
				.contains("HTTP 403", "Resource not accessible");
		answers(DEFINITIONS, "{}");
		assertThat(failures(SECURITY)).hasSize(1);
		nothingSent();
	}

	@Test
	void aRefusalCarriesGitHubsReason() throws Exception {
		for (String path : List.of(ALICE, CORE)) {
			wm.stubFor(
					put(urlPathEqualTo(path)).willReturn(
							aResponse().withStatus(
									422
							).withBody("{\"message\": \"Cannot assign role\"}")
					)
			);
		}

		assertThat(
				failures(
						SECURITY.withTeamCustomRoles(Map.of("core", "security"))
				)
		).hasSize(2)
				.allSatisfy(
						reason -> assertThat(reason)
								.contains("HTTP 422", "Cannot assign role")
				);
	}

	/** The query's list stands in, and its bob is no missing collaborator. */
	@Test
	void aRefusedListOfRolesInvitesNobody() throws Exception {
		stubAliceAndBob(false);
		refuseTheListing();

		var entry = run(true, ALICE_AND_BOB);

		assertThat(entry.fixReports()).singleElement()
				.extracting(CheckResult.FixReport::message)
				.asString()
				.contains("alice", "UNAVAILABLE", "Not for this token");
		nothingSent();
	}

	/** There is no other list then, and none is not an empty one. */
	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void aRefusedListOfManyCollaboratorsEndsTheCheck(boolean fix)
			throws Exception {
		stubAliceAndBob(true);
		refuseTheListing();
		var client = new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token"
		);

		var entry = new RepositoryChecker(client, fix).check(
				"acme",
				client.listOrgRepos("acme").orElseThrow(),
				List.of(
						ALICE_AND_BOB.withCollaboratorCustomRoles(Map.of())
								.withManaged(
										new Drifty.Managed(
												Drifty.ManageMode.ONLY,
												List.of(
														Drifty.GroupName.COLLABORATORS
												)
										)
								)
				)
		).getFirst();

		assertThat(entry.status()).isEqualTo(CheckResult.Status.ERROR);
		assertThat(entry.error()).contains("HTTP 403", "Not for this token");
		assertThat(entry.diffs()).isEmpty();
		nothingSent();
	}

	private static void refuseTheListing() {
		wm.stubFor(
				get(urlPathEqualTo(LISTING)).willReturn(
						aResponse().withStatus(403)
								.withBody(
										"{\"message\": \"Not for this token\"}"
								)
				)
		);
	}

	private static void stubAliceAndBob(boolean cutOff) {
		String body = GraphQlStub.sections(null, null, """
				{"permission": "READ", "node": {"login": "alice"}},
				{"permission": "READ", "node": {"login": "bob"}}
				""", true);
		wm.stubFor(
				GraphQlStub.answering(
						cutOff ? GraphQlStub.cutOff("collaborators", body)
								: body
				)
		);
	}

	/** An invitation gives no role before it is accepted. */
	@Test
	void anInvitationIsNotReadBack() throws Exception {
		wm.stubFor(
				put(urlPathEqualTo(LISTING + "/bob"))
						.willReturn(aResponse().withStatus(201))
		);

		assertThat(
				failures(
						Desired.repository("widget")
								.withCollaborators(
										Map.of(
												"alice",
												Drifty.CollaboratorPermission.PUSH
										)
								)
								.withCollaboratorCustomRoles(
										Map.of("bob", "security")
								)
				)
		).isEmpty();
		sent(LISTING + "/bob", "security");
		wm.verify(
				0,
				getRequestedFor(urlPathEqualTo(LISTING + "/bob/permission"))
		);
	}

	@Test
	void noneAfterTheWriteIsAnInvitationNotYetAccepted() throws Exception {
		answers(ROLE, "{\"role_name\": \"none\"}");

		assertThat(failures(SECURITY)).singleElement()
				.asString()
				.contains("invitation has not been accepted yet")
				.doesNotContain("highest");
	}

	/** A name in place of the slug is a team GitHub does not know. */
	@Test
	void aTeamWrittenByItsNameIsMissing() throws Exception {
		wm.stubFor(
				get(
						urlPathEqualTo(
								"/orgs/acme/teams/Platform%20Team/repos/acme/widget"
						)
				).willReturn(aResponse().withStatus(404))
		);

		assertThat(
				run(
						false,
						Desired.repository("widget")
								.withTeamCustomRoles(
										Map.of("Platform Team", "security")
								)
				).diffs()
		).contains("collaborators.teams.Platform Team: missing");
	}

	/** GitHub's answer says so, not an illegal character in the path. */
	@Test
	void givingATeamWrittenByItsNameAccessFails() throws Exception {
		String path = "/orgs/acme/teams/Platform%20Team/repos/acme/widget";
		wm.stubFor(
				put(urlPathEqualTo(path))
						.willReturn(aResponse().withStatus(404))
		);

		assertThat(
				failures(
						Desired.repository("widget")
								.withTeamPermissions(
										Map.of(
												"Platform Team",
												Drifty.CollaboratorPermission.PUSH
										)
								)
				)
		).contains(
				"collaborators.teams.Platform Team: FAILED (HTTP 404 granting team Platform Team access to acme/widget: )"
		);
		wm.verify(1, putRequestedFor(urlPathEqualTo(path)));
	}

	/** An export reads an archived repository as one; a check never does. */
	@Test
	void anArchivedRepositoryIsNotAskedForItsCollaborators() throws Exception {
		wm.stubFor(get(urlPathEqualTo("/orgs/acme/repos")).willReturn(okJson("""
				[{"name": "widget", "archived": true, "visibility": "public"}]
				""")));

		var client = new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token"
		);
		new RepositoryStateReader(client, FetchFailures.STRICT).fetchState(
				new RepoRef("acme", "widget"),
				client.listOrgRepos("acme").orElseThrow().getFirst(),
				ManagedGroups.of(
						new Drifty.Managed(
								Drifty.ManageMode.ONLY,
								List.of(Drifty.GroupName.COLLABORATORS)
						)
				)
		);

		wm.verify(0, getRequestedFor(urlPathEqualTo(LISTING)));
	}

	@Test
	void aPersonalRepositoryHasNoCustomRoles() throws Exception {
		ownedBy("User");
		var desired = SECURITY.withTeamCustomRoles(Map.of("core", "security"));

		var checked = run(false, desired);
		assertThat(checked.diffs()).containsExactly(
				"collaborators.alice: want=role \"security\" got=push",
				"collaborators.teams.core: want=role \"security\" got=null"
		);
		assertThat(checked.fixPreview()).isEmpty();
		assertThat(failures(desired)).satisfiesExactly(
				reason -> assertThat(reason).contains("an organization owns"),
				reason -> assertThat(reason).contains("personal account")
		);
		assertThat(run(true, desired).fixReports())
				.extracting(CheckResult.FixReport::outcome)
				.containsOnly(CheckResult.Outcome.FAILED);
		nothingSent();
		for (String path : List.of(LISTING, CORE, DEFINITIONS)) {
			wm.verify(0, getRequestedFor(urlPathEqualTo(path)));
		}
	}

	/** Neither a check nor a fix without a custom role asks for any. */
	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	void aConfigWithoutOneSendsNothingMore(boolean fix) throws Exception {
		core("push", "write");
		run(
				fix,
				Desired.repository("widget")
						.withCollaborators(
								Map.of(
										"alice",
										Drifty.CollaboratorPermission.ADMIN
								)
						)
						.withTeamPermissions(
								Map.of(
										"core",
										Drifty.CollaboratorPermission.ADMIN
								)
						)
		);

		for (String path : List.of(LISTING, CORE, DEFINITIONS)) {
			wm.verify(0, getRequestedFor(urlPathEqualTo(path)));
		}
	}

	@Test
	void eachDeclaredTeamAndTheCollaboratorsCostOneRequest() throws Exception {
		run(false, SECURITY.withTeamCustomRoles(Map.of("core", "security")));

		wm.verify(1, getRequestedFor(urlPathEqualTo(LISTING)));
		wm.verify(1, getRequestedFor(urlPathEqualTo(CORE)));
		wm.verify(0, getRequestedFor(urlPathEqualTo(ROLE)));
	}

}
