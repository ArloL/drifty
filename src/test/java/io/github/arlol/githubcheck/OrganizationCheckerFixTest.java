package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.extension.ExtendWith;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;

/**
 * The organization twin of {@link RepositoryCheckerFixTest}: what a
 * {@code --fix} run writes to {@code PATCH /orgs/{org}} and how it reports what
 * GitHub refused.
 */
@ExtendWith(LoopbackWireMock.class)
class OrganizationCheckerFixTest {

	private OrganizationChecker fixer;

	@BeforeEach
	void setUp(WireMockRuntimeInfo wm) {
		fixer = new OrganizationChecker(
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				true,
				Map.of(),
				new DriftyState()
		);
	}

	@Test
	void writesTheDriftedSettingsAndReportsThemFixed() {
		stubOrg();
		stubFor(
				patch(urlPathEqualTo("/orgs/my-org"))
						.willReturn(PatchResponse.applyingToOrganization())
		);

		CheckResult.Entry entry = fix(
				onlySettings().withDescription("wanted").withLocation("Berlin")
		);

		assertThat(entry.status()).isEqualTo(CheckResult.Status.OK);
		assertThat(entry.fixReports())
				.extracting(
						CheckResult.FixReport::path,
						CheckResult.FixReport::fixed
				)
				.containsExactlyInAnyOrder(
						tuple("org_settings.description", true),
						tuple("org_settings.location", true)
				);
		verify(
				1,
				patchRequestedFor(urlPathEqualTo("/orgs/my-org"))
						.withRequestBody(equalToJson("""
								{"description": "wanted", "location": "Berlin"}
								"""))
		);
	}

	/**
	 * GitHub applies what it accepts and rejects the rest, so a 422 on a
	 * multi-field PATCH says nothing about which field failed. A second pass
	 * sends each field on its own: the ones GitHub takes are fixed, and only
	 * the one it refuses is reported unfixed, with its own error as the reason.
	 * Reporting the whole request as failed instead — the shape the repository
	 * side once had — told the operator every setting was still drifted after
	 * GitHub had already changed most of them.
	 */
	@Test
	void aPatchRejectingOneFieldFixesTheRestAndNamesIt() {
		stubOrg();
		stubFor(
				patch(urlPathEqualTo("/orgs/my-org")).atPriority(5)
						.willReturn(
								aResponse().withStatus(422)
										.withBody(
												"{\"message\": \"members_can_create_internal_repositories is only available to Enterprise organizations\"}"
										)
						)
		);
		stubFor(
				patch(urlPathEqualTo("/orgs/my-org")).atPriority(1)
						.withRequestBody(equalToJson("""
								{"description": "wanted"}
								"""))
						.willReturn(PatchResponse.applyingToOrganization())
		);

		CheckResult.Entry entry = fix(
				onlySettings().withDescription("wanted")
						.withMembersCanCreateInternalRepositories(true)
		);

		assertThat(entry.status()).isEqualTo(CheckResult.Status.DRIFT);
		assertThat(entry.fixReports())
				.extracting(
						CheckResult.FixReport::path,
						CheckResult.FixReport::fixed
				)
				.containsExactlyInAnyOrder(
						tuple("org_settings.description", true),
						tuple(
								"org_settings.members_can_create_internal_repositories",
								false
						)
				);
		assertThat(entry.fixReports()).filteredOn(report -> !report.fixed())
				.singleElement()
				.extracting(CheckResult.FixReport::reason)
				.asString()
				.contains("422");

		verify(
				patchRequestedFor(urlPathEqualTo("/orgs/my-org"))
						.withRequestBody(
								equalToJson(
										"""
												{"description": "wanted", "members_can_create_internal_repositories": true}
												"""
								)
						)
		);
		verify(
				patchRequestedFor(urlPathEqualTo("/orgs/my-org"))
						.withRequestBody(equalToJson("""
								{"description": "wanted"}
								"""))
		);
		verify(
				patchRequestedFor(
						urlPathEqualTo("/orgs/my-org")
				).withRequestBody(equalToJson("""
						{"members_can_create_internal_repositories": true}
						"""))
		);
		verify(3, patchRequestedFor(urlPathEqualTo("/orgs/my-org")));
	}

	/**
	 * One drifted field is already its own attribution, so a failure needs no
	 * isolation pass — and must not cost a second request.
	 */
	@Test
	void aSingleFieldPatchFailureIsNotRetried() {
		stubOrg();
		stubFor(
				patch(urlPathEqualTo("/orgs/my-org")).willReturn(
						aResponse().withStatus(422)
								.withBody("{\"message\": \"nope\"}")
				)
		);

		CheckResult.Entry entry = fix(onlySettings().withDescription("wanted"));

		assertThat(entry.status()).isEqualTo(CheckResult.Status.DRIFT);
		assertThat(entry.fixReports()).singleElement()
				.extracting(
						CheckResult.FixReport::path,
						CheckResult.FixReport::fixed
				)
				.containsExactly("org_settings.description", false);
		verify(1, patchRequestedFor(urlPathEqualTo("/orgs/my-org")));
	}

	/** The owners reach the teams' comparison, and only they match. */
	@Test
	void anOwnerAmongATeamsMembersIsNoDrift() {
		stubOrg();
		stubFor(get(urlPathEqualTo("/orgs/my-org/teams")).willReturn(okJson("""
				[{"id": 1, "name": "core", "slug": "core", "privacy": "closed",
				  "notification_setting": "notifications_enabled"}]
				""")));
		stubFor(
				post(urlPathEqualTo("/graphql")).willReturn(
						okJson(
								"""
										{"data": {"organization": {"team": {"members": {
										  "pageInfo": {"hasNextPage": false}, "edges": [
										    {"role": "MAINTAINER", "node": {"login": "olga"}},
										    {"role": "MAINTAINER", "node": {"login": "alice"}}
										]}, "childTeams": {"pageInfo": {"hasNextPage": false}, "nodes": []}}}}}
										"""
						)
				)
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/members"))
						.withQueryParam("role", equalTo("admin"))
						.willReturn(okJson("[{\"login\": \"olga\"}]"))
		);
		stubFor(
				put(urlPathEqualTo("/orgs/my-org/teams/core/memberships/alice"))
						.willReturn(okJson("{}"))
		);

		var entry = fix(
				Desired.organization()
						.withManaged(
								new Drifty.OrgManaged(
										Drifty.ManageMode.ONLY,
										List.of(Drifty.OrgGroupName.ORG_TEAMS)
								)
						)
						.withTeams(
								Map.of(
										"core",
										Desired.team()
												.withMembers(
														List.of("olga", "alice")
												)
								)
						)
		);

		assertThat(entry.fixReports())
				.extracting(
						CheckResult.FixReport::path,
						CheckResult.FixReport::fixed
				)
				.containsExactly(tuple("org_teams.core.members.alice", true));
	}

	private static final String ALL_ON = """
			"members_can_create_repositories": true,
			"members_can_create_public_repositories": true,
			"members_can_create_private_repositories": true,
			"members_can_create_pages": true,
			"members_can_create_public_pages": true,
			"members_can_create_private_pages": true
			""";
	private static final String REPOSITORIES_OFF = """
			"members_can_create_repositories": false,
			"members_can_create_public_repositories": false,
			"members_can_create_private_repositories": false,
			"members_can_create_pages": true,
			"members_can_create_public_pages": true,
			"members_can_create_private_pages": true
			""";

	private static final String EVERYTHING_OFF = ALL_ON
			.replace("true", "false");

	private static void stubRights(String rights) {
		stubFor(
				get(urlPathEqualTo("/orgs/my-org"))
						.willReturn(okJson(organization(rights)))
		);
	}

	private static String organization(String rights) {
		return """
				{
				  "login": "my-org",
				  "default_repository_permission": "read",
				  "default_repository_branch": "main",
				  "has_organization_projects": true,
				  "has_repository_projects": true,
				  "members_can_delete_repositories": true,
				  "members_can_change_repo_visibility": true,
				  "members_can_invite_outside_collaborators": true,
				  "members_can_create_teams": true,
				  "members_can_view_dependency_insights": true,
				  %s
				}
				""".formatted(rights);
	}

	private static void stubPatch(String request, String rights) {
		stubFor(
				patch(urlPathEqualTo("/orgs/my-org"))
						.withRequestBody(equalToJson(request))
						.willReturn(okJson(organization(rights)))
		);
	}

	private static List<String> outcome(CheckResult.Entry entry) {
		return entry.fixReports()
				.stream()
				.map(
						report -> report.path()
								.substring("org_settings.members_can_".length())
								+ " " + report.fixed()
				)
				.toList();
	}

	/** As GitHub answered it on 2026-12-26. */
	@Test
	void takingARightAwayReportsTheKindsThatGoWithIt() {
		stubRights(ALL_ON);
		stubPatch(
				"{\"members_can_create_repositories\": false}",
				REPOSITORIES_OFF
		);

		CheckResult.Entry entry = fix(
				onlySettings().withMembersCanCreateRepositories(false)
						.withMembersCanCreatePrivateRepositories(false)
		);

		assertThat(outcome(entry)).containsExactlyInAnyOrder(
				"create_repositories true",
				"create_public_repositories true",
				"create_private_repositories true"
		);
		verify(1, patchRequestedFor(urlPathEqualTo("/orgs/my-org")));
	}

	@Test
	void aRightThatWouldBringKindsNobodyDeclaredIsNotGiven() {
		stubRights(REPOSITORIES_OFF);

		CheckResult.Entry entry = fix(
				onlySettings().withMembersCanCreateRepositories(true)
		);

		assertThat(entry.fixReports()).singleElement()
				.extracting(CheckResult.FixReport::reason)
				.asString()
				.contains(
						"members_can_create_public_repositories",
						"members_can_create_private_repositories"
				);
		assertThat(entry.fixReports())
				.extracting(CheckResult.FixReport::outcome)
				.containsOnly(CheckResult.Outcome.LEFT_ALONE);
		verify(0, patchRequestedFor(urlPathEqualTo("/orgs/my-org")));
	}

	/** Here somebody has to correct the config. */
	@Test
	void aRightWithoutAnyOfItsKindsIsAFailure() {
		stubRights(EVERYTHING_OFF);

		CheckResult.Entry entry = fix(
				onlySettings().withMembersCanCreateRepositories(true)
						.withMembersCanCreatePublicRepositories(false)
						.withMembersCanCreatePrivateRepositories(false)
		);

		assertThat(entry.fixReports()).filteredOn(report -> !report.fixed())
				.singleElement()
				.satisfies(report -> {
					assertThat(report.outcome())
							.isEqualTo(CheckResult.Outcome.FAILED);
					assertThat(report.reason()).contains("it would switch on");
				});
		verify(0, patchRequestedFor(urlPathEqualTo("/orgs/my-org")));
	}

	@Test
	void aRightGoesOutWithTheKindsThatAreToStayOff() {
		stubRights(REPOSITORIES_OFF);
		stubFor(
				patch(urlPathEqualTo("/orgs/my-org")).willReturn(
						PatchResponse.applying(organization(REPOSITORIES_OFF))
				)
		);

		CheckResult.Entry entry = fix(
				onlySettings().withMembersCanCreateRepositories(true)
						.withMembersCanCreatePublicRepositories(true)
		);

		assertThat(outcome(entry)).containsExactlyInAnyOrder(
				"create_repositories true",
				"create_public_repositories true"
		);
		verify(
				patchRequestedFor(
						urlPathEqualTo("/orgs/my-org")
				).withRequestBody(equalToJson("""
						{"members_can_create_repositories": true,
						 "members_can_create_public_repositories": true,
						 "members_can_create_private_repositories": false}
						"""))
		);
	}

	@Test
	void aKindGitHubSwitchesOnAllTheSameIsReported() {
		stubRights(REPOSITORIES_OFF);
		stubFor(
				patch(urlPathEqualTo("/orgs/my-org"))
						.willReturn(okJson(organization(ALL_ON)))
		);

		CheckResult.Entry entry = fix(
				onlySettings().withMembersCanCreateRepositories(true)
						.withMembersCanCreatePublicRepositories(true)
		);

		assertThat(entry.fixReports()).filteredOn(report -> !report.fixed())
				.singleElement()
				.satisfies(report -> {
					assertThat(report.path()).isEqualTo(
							"org_settings.members_can_create_repositories"
					);
					assertThat(report.reason()).contains(
							"members_can_create_private_repositories"
					);
				});
	}

	@Test
	void aRightIsNotTakenAwayFromAKindTheConfigGives() {
		stubRights(ALL_ON);

		CheckResult.Entry entry = fix(
				onlySettings().withMembersCanCreatePages(false)
						.withMembersCanCreatePrivatePages(true)
		);

		assertThat(entry.fixReports()).singleElement()
				.extracting(CheckResult.FixReport::reason)
				.asString()
				.contains("members_can_create_private_pages");
		assertThat(entry.fixReports())
				.extracting(CheckResult.FixReport::outcome)
				.containsOnly(CheckResult.Outcome.FAILED);
		verify(0, patchRequestedFor(urlPathEqualTo("/orgs/my-org")));
	}

	/**
	 * GitHub answers 200 and ignores the kind (tried on 2026-12-26), so every
	 * run would send it again.
	 */
	@ParameterizedTest
	@CsvSource(nullValues = "unset", value = { "unset", "false" })
	void aKindOfPagesNeedsTheWholeRight(Boolean whole) {
		stubRights(EVERYTHING_OFF);
		Drifty.Organization kinds = onlySettings()
				.withMembersCanCreatePages(whole)
				.withMembersCanCreatePublicPages(true)
				.withMembersCanCreatePrivatePages(true);

		CheckResult.Entry entry = fix(kinds);

		assertThat(outcome(entry)).containsExactlyInAnyOrder(
				"create_public_pages false",
				"create_private_pages false"
		);
		assertThat(entry.fixReports()).allSatisfy(
				report -> assertThat(report.reason())
						.contains("declare membersCanCreatePages = true")
		);
		assertThat(entry.fixReports())
				.extracting(CheckResult.FixReport::outcome)
				.containsOnly(CheckResult.Outcome.FAILED);
		verify(0, patchRequestedFor(urlPathEqualTo("/orgs/my-org")));

		stubPatch("""
				{"members_can_create_pages": true,
				 "members_can_create_public_pages": true,
				 "members_can_create_private_pages": true}
				""", REPOSITORIES_OFF);
		assertThat(fix(kinds.withMembersCanCreatePages(true)).fixReports())
				.hasSize(3)
				.allMatch(CheckResult.FixReport::fixed);
	}

	/** Public repositories switch the whole right on by themselves. */
	@Test
	void publicRepositoriesNeedNoWholeRight() {
		stubRights(EVERYTHING_OFF);
		stubPatch("{\"members_can_create_public_repositories\": true}", ALL_ON);

		assertThat(
				outcome(
						fix(
								onlySettings()
										.withMembersCanCreatePublicRepositories(
												true
										)
						)
				)
		).containsExactly("create_public_repositories true");
	}

	/** GitHub refuses public without private, so the retry has to pair them. */
	@Test
	void publicRepositoriesGoOffTogetherWithPrivateOnes() {
		stubRights(ALL_ON);
		String pair = """
				{"members_can_create_public_repositories": false,
				 "members_can_create_private_repositories": false}
				""";
		stubFor(
				patch(urlPathEqualTo("/orgs/my-org")).atPriority(10)
						.willReturn(aResponse().withStatus(422))
		);
		stubPatch(pair, REPOSITORIES_OFF);
		stubPatch(
				"{\"members_can_create_private_repositories\": false}",
				REPOSITORIES_OFF
		);

		CheckResult.Entry entry = fix(
				onlySettings().withMembersCanCreatePublicRepositories(false)
						.withMembersCanCreatePrivateRepositories(false)
						.withMembersCanCreateInternalRepositories(true)
		);

		assertThat(outcome(entry)).containsExactlyInAnyOrder(
				"create_public_repositories true",
				"create_private_repositories true",
				"create_internal_repositories false"
		);
	}

	private CheckResult.Entry fix(Drifty.Organization desired) {
		return fixer.check("my-org", desired, List.of());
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

	/** GitHub's defaults, so only what a test asks for drifts. */
	private static void stubOrg() {
		stubFor(get(urlPathEqualTo("/orgs/my-org")).willReturn(okJson("""
				{
				  "login": "my-org",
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
				""")));
	}

}
