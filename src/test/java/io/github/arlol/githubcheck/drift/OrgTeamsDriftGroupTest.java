package io.github.arlol.githubcheck.drift;

import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.findAll;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;

import io.github.arlol.githubcheck.CheckResult;
import io.github.arlol.githubcheck.actual.ActualTeam;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

@ExtendWith(LoopbackWireMock.class)
class OrgTeamsDriftGroupTest {

	private GitHubClient client;

	@BeforeEach
	void setUp(WireMockRuntimeInfo wm) {
		client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
	}

	private static ActualTeam team(
			long id,
			String slug,
			String parent,
			Set<String> members,
			Set<String> maintainers
	) {
		return new ActualTeam(
				id,
				slug,
				slug,
				"",
				"closed",
				"notifications_enabled",
				parent,
				members,
				maintainers
		);
	}

	private OrgTeamsDriftGroup group(
			Map<String, Drifty.Team> desired,
			List<ActualTeam> actual
	) {
		return group(desired, actual, Set.of());
	}

	private OrgTeamsDriftGroup group(
			Map<String, Drifty.Team> desired,
			List<ActualTeam> actual,
			Set<String> owners
	) {
		return new OrgTeamsDriftGroup(
				desired,
				actual,
				owners,
				Set.of(),
				client,
				"my-org"
		);
	}

	@Test
	void noDrift_whenSettingsAndMembersMatch() {
		var group = group(
				Map.of(
						"core",
						Desired.team()
								.withMembers(List.of("alice"))
								.withMaintainers(List.of("bob"))
				),
				List.of(team(1, "core", null, Set.of("alice"), Set.of("bob")))
		);

		assertThat(group.detect()).flatExtracting(DriftFix::items).isEmpty();
		assertThat(group.name()).isEqualTo(Drifty.OrgGroupName.ORG_TEAMS);
	}

	@Test
	void settingsArePatchedWithTheParentResolvedFromTheListing() {
		stubFor(
				patch(urlPathEqualTo("/orgs/my-org/teams/core"))
						.willReturn(aResponse().withStatus(200).withBody("{}"))
		);
		var wanted = Desired.team()
				.withName("Core Team")
				.withDescription("the core")
				.withPrivacy(Drifty.TeamPrivacy.SECRET)
				.withNotificationSetting(
						Drifty.TeamNotificationSetting.NOTIFICATIONS_DISABLED
				)
				.withParent("parents");

		var fixes = group(
				Map.of("core", wanted, "parents", Desired.team()),
				List.of(
						team(1, "core", null, Set.of(), Set.of()),
						team(2, "parents", null, Set.of(), Set.of())
				)
		).detect();

		var settings = fixes.stream()
				.filter(f -> !f.items().isEmpty())
				.toList();
		assertThat(settings).singleElement()
				.extracting(DriftFix::items)
				.asInstanceOf(
						org.assertj.core.api.InstanceOfAssertFactories
								.list(DriftItem.class)
				)
				.extracting(DriftItem::path)
				.containsExactly(
						"org_teams.core.name",
						"org_teams.core.description",
						"org_teams.core.privacy",
						"org_teams.core.notification_setting",
						"org_teams.core.parent"
				);
		assertThat(settings.getFirst().fix().execute().unfixedItems())
				.isEmpty();
		verify(
				patchRequestedFor(urlPathEqualTo("/orgs/my-org/teams/core"))
						.withRequestBody(
								equalToJson(
										"""
												{"name": "Core Team", "description": "the core", "privacy": "secret",
												 "notification_setting": "notifications_disabled", "parent_team_id": 2}
												"""
								)
						)
		);
	}

	/** A PATCH without a name keeps the one GitHub has. */
	@Test
	void aNameNobodyDeclaredIsNeitherComparedNorSent() {
		stubFor(
				patch(urlPathEqualTo("/orgs/my-org/teams/platform-team"))
						.willReturn(aResponse().withStatus(200).withBody("{}"))
		);
		var current = new ActualTeam(
				1,
				"platform-team",
				"Platform Team",
				"",
				"closed",
				"notifications_enabled",
				null,
				Set.of(),
				Set.of()
		);

		var fixes = group(
				Map.of("platform-team", Desired.team().withDescription("new")),
				List.of(current)
		).detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.extracting(DriftItem::path)
				.containsExactly("org_teams.platform-team.description");
		assertThat(fixes.getFirst().fix().execute().unfixedItems()).isEmpty();
		verify(
				patchRequestedFor(
						urlPathEqualTo("/orgs/my-org/teams/platform-team")
				).withRequestBody(
						equalToJson(
								"""
										{"description": "new", "notification_setting": "notifications_enabled", "parent_team_id": null}
										"""
						)
				)
		);
	}

	private static ActualTeam secret(long id, String slug, String parent) {
		return new ActualTeam(
				id,
				slug,
				slug,
				"",
				"secret",
				"notifications_enabled",
				parent,
				Set.of(),
				Set.of()
		);
	}

	private static void stubCreator(String login) {
		stubFor(
				get(urlPathEqualTo("/user"))
						.willReturn(okJson("{\"login\": \"" + login + "\"}"))
		);
		stubFor(
				put(
						urlPathMatching(
								"/orgs/my-org/teams/.*/memberships/" + login
						)
				).willReturn(aResponse().withStatus(200).withBody("{}"))
		);
	}

	private static List<FixResult.Unfixed> execute(List<DriftFix> fixes) {
		return fixes.stream()
				.filter(fix -> !fix.items().isEmpty())
				.flatMap(fix -> fix.fix().execute().unfixedItems().stream())
				.toList();
	}

	@Test
	void aSecretTeamNobodyDeclaredAPrivacyForStaysSecret() {
		stubFor(
				patch(urlPathEqualTo("/orgs/my-org/teams/core"))
						.willReturn(aResponse().withStatus(200).withBody("{}"))
		);

		var fixes = group(
				Map.of("core", Desired.team().withDescription("new")),
				List.of(secret(1, "core", null))
		).detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.extracting(DriftItem::path)
				.containsExactly("org_teams.core.description");
		assertThat(execute(fixes)).isEmpty();
		verify(
				patchRequestedFor(urlPathEqualTo("/orgs/my-org/teams/core"))
						.withRequestBody(
								equalToJson(
										"""
												{"description": "new", "notification_setting": "notifications_enabled",
												 "parent_team_id": null}
												"""
								)
						)
		);
	}

	/** Being secret as well must not hide what the config has wrong. */
	@Test
	void aParentThatDoesNotExistIsAFailureForASecretTeamToo() {
		var secret = List.of(secret(1, "core", null));

		for (var actual : List.of(secret, withParents(secret))) {
			var unfixed = execute(
					group(
							Map.of(
									"core",
									Desired.team().withParent("parents")
							),
							actual
					).detect()
			);

			assertThat(unfixed)
					.filteredOn(
							u -> u.item().path().equals("org_teams.core.parent")
					)
					.singleElement()
					.extracting(FixResult.Unfixed::outcome)
					.isEqualTo(
							actual.size() == 1 ? CheckResult.Outcome.FAILED
									: CheckResult.Outcome.LEFT_ALONE
					);
		}
		verify(0, anyRequestedFor(anyUrl()));
	}

	/** The config has nothing wrong: the same run creates the parent. */
	@Test
	void aParentStillToBeCreatedLeavesASecretTeamAlone() {
		var fixes = group(
				Map.of(
						"core",
						Desired.team().withParent("parents"),
						"parents",
						Desired.team()
				),
				List.of(secret(1, "core", null))
		).detect();

		assertThat(fixes)
				.filteredOn(
						fix -> fix.items()
								.stream()
								.anyMatch(
										item -> item.path()
												.equals("org_teams.core.parent")
								)
				)
				.flatExtracting(fix -> fix.fix().execute().unfixedItems())
				.singleElement()
				.satisfies(unfixed -> {
					assertThat(unfixed.reason()).contains("core is secret");
					assertThat(unfixed.outcome())
							.isEqualTo(CheckResult.Outcome.LEFT_ALONE);
				});
	}

	private static List<ActualTeam> withParents(List<ActualTeam> teams) {
		var all = new ArrayList<>(teams);
		all.add(team(2, "parents", null, Set.of(), Set.of()));
		return all;
	}

	/** GitHub shows a team with a parent or a child to every member. */
	@Test
	void aParentIsNotSetWhereThatWouldShowASecretTeam() {
		stubFor(
				patch(urlPathEqualTo("/orgs/my-org/teams/core"))
						.willReturn(aResponse().withStatus(200).withBody("{}"))
		);

		var fixes = group(
				Map.of(
						"core",
						Desired.team()
								.withDescription("new")
								.withParent("parents")
				),
				List.of(
						secret(1, "core", null),
						team(2, "parents", null, Set.of(), Set.of())
				)
		).detect();

		assertThat(execute(fixes)).filteredOn(
				unfixed -> unfixed.item().path().equals("org_teams.core.parent")
		)
				.singleElement()
				.extracting(FixResult.Unfixed::reason)
				.asString()
				.contains("core is secret", "privacy = \"closed\"");
		verify(
				1,
				patchRequestedFor(urlPathEqualTo("/orgs/my-org/teams/core"))
						.withRequestBody(
								matchingJsonPath(
										"$[?(@.parent_team_id == null)]"
								)
						)
		);
	}

	/** The rest of the PATCH names the parent the team has, or it would go. */
	@Test
	void aParentHeldBackLeavesTheTeamUnderTheOneItHas() {
		stubFor(
				patch(urlPathEqualTo("/orgs/my-org/teams/core"))
						.willReturn(aResponse().withStatus(200).withBody("{}"))
		);

		var fixes = group(
				Map.of(
						"core",
						Desired.team().withDescription("new").withParent("next")
				),
				List.of(
						team(1, "core", "present", Set.of(), Set.of()),
						team(2, "present", null, Set.of(), Set.of()),
						secret(3, "next", null)
				)
		).detect();

		assertThat(execute(fixes)).extracting(unfixed -> unfixed.item().path())
				.contains("org_teams.core.parent")
				.doesNotContain("org_teams.core.description");
		verify(
				patchRequestedFor(urlPathEqualTo("/orgs/my-org/teams/core"))
						.withRequestBody(
								equalToJson(
										"""
												{"description": "new", "notification_setting": "notifications_enabled",
												 "parent_team_id": 2}
												"""
								)
						)
		);
	}

	@Test
	void aTeamIsNotCreatedUnderASecretOneUnlessThatIsDeclaredClosed() {
		stubCreator("bob");
		var child = Desired.team()
				.withParent("Parents")
				.withMaintainers(List.of("bob"));
		var parent = secret(2, "parents", null);

		assertThat(
				execute(group(Map.of("core", child), List.of(parent)).detect())
		).extracting(unfixed -> unfixed.item().path())
				.contains("org_teams.core");
		verify(0, postRequestedFor(urlPathEqualTo("/orgs/my-org/teams")));

		stubFor(
				patch(urlPathEqualTo("/orgs/my-org/teams/parents"))
						.willReturn(aResponse().withStatus(200).withBody("{}"))
		);
		stubFor(
				post(urlPathEqualTo("/orgs/my-org/teams")).willReturn(
						aResponse().withStatus(201)
								.withBody(
										"{\"id\": 9, \"name\": \"core\", \"slug\": \"core\"}"
								)
				)
		);
		var desired = new LinkedHashMap<String, Drifty.Team>();
		desired.put("core", child);
		desired.put(
				"parents",
				Desired.team().withPrivacy(Drifty.TeamPrivacy.CLOSED)
		);

		assertThat(execute(group(desired, List.of(parent)).detect())).isEmpty();
		verify(1, postRequestedFor(urlPathEqualTo("/orgs/my-org/teams")));
	}

	/** The child waits for its parent, whichever the config names first. */
	@Test
	void aDeclaredParentIsCreatedFirstAndClosed() {
		stubCreator("bob");
		stubFor(
				post(urlPathEqualTo("/orgs/my-org/teams"))
						.withRequestBody(
								equalToJson(
										"""
												{"name": "parents", "description": "", "privacy": "closed",
												 "notification_setting": "notifications_enabled"}
												"""
								)
						)
						.willReturn(
								aResponse().withStatus(201)
										.withBody(
												"{\"id\": 7, \"name\": \"parents\", \"slug\": \"parents\"}"
										)
						)
		);
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/teams/Parents")).willReturn(
						okJson(
								"{\"id\": 7, \"name\": \"parents\", \"slug\": \"parents\"}"
						)
				)
		);
		stubFor(
				post(urlPathEqualTo("/orgs/my-org/teams"))
						.withRequestBody(
								equalToJson(
										"""
												{"name": "core", "description": "",
												 "notification_setting": "notifications_enabled", "parent_team_id": 7}
												"""
								)
						)
						.willReturn(
								aResponse().withStatus(201)
										.withBody(
												"{\"id\": 9, \"name\": \"core\", \"slug\": \"core\"}"
										)
						)
		);
		var desired = new LinkedHashMap<String, Drifty.Team>();
		var team = Desired.team().withMaintainers(List.of("bob"));
		desired.put("core", team.withParent("Parents"));
		desired.put("parents", team);

		var fixes = group(desired, List.of()).detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.containsExactly(
						new DriftItem.SectionMissing("org_teams.parents"),
						new DriftItem.SectionMissing("org_teams.core")
				);
		assertThat(execute(fixes)).isEmpty();
	}

	@Test
	void teamsThatAreEachOthersParentAreStillCompared() {
		var fixes = group(
				Map.of(
						"a",
						Desired.team().withParent("b"),
						"b",
						Desired.team().withParent("a")
				),
				List.of()
		).detect();

		assertThat(fixes).hasSize(2);
	}

	@Test
	void missingMembersArePutPerRole_andExtrasAreReported() {
		stubFor(
				put(urlPathEqualTo("/orgs/my-org/teams/core/memberships/carol"))
						.willReturn(aResponse().withStatus(200).withBody("{}"))
		);
		var wanted = Desired.team()
				.withMembers(List.of("alice", "carol"))
				.withMaintainers(List.of("bob"));

		var fixes = group(
				Map.of("core", wanted),
				List.of(
						team(
								1,
								"core",
								null,
								Set.of("alice", "dave"),
								Set.of("bob")
						)
				)
		).detect();

		var active = fixes.stream().filter(f -> !f.items().isEmpty()).toList();
		assertThat(active).flatExtracting(DriftFix::items)
				.extracting(DriftItem::path)
				.containsExactlyInAnyOrder(
						"org_teams.core.members",
						"org_teams.core.members.dave"
				);
		var unfixed = active.stream()
				.flatMap(f -> f.fix().execute().unfixedItems().stream())
				.toList();
		assertThat(unfixed).singleElement()
				.extracting(u -> u.item().path())
				.isEqualTo("org_teams.core.members.dave");
		verify(
				putRequestedFor(
						urlPathEqualTo(
								"/orgs/my-org/teams/core/memberships/carol"
						)
				).withRequestBody(equalToJson("{\"role\": \"member\"}"))
		);
	}

	/** GitHub calls an owner a maintainer, whatever role --fix sends. */
	@Test
	void anOwnerMatchesWhicheverListNamesThem() {
		var fixes = group(
				Map.of(
						"core",
						Desired.team()
								.withMembers(List.of("Olga"))
								.withMaintainers(List.of("oscar"))
				),
				List.of(team(1, "core", null, Set.of("oscar"), Set.of("olga"))),
				Set.of("olga", "oscar")
		).detect();

		assertThat(fixes).flatExtracting(DriftFix::items).isEmpty();
	}

	@Test
	void anOwnerWhoIsNotOnTheTeamIsMissing_andOneNobodyDeclaredIsExtra() {
		var fixes = group(
				Map.of("core", Desired.team().withMembers(List.of("olga"))),
				List.of(team(1, "core", null, Set.of(), Set.of("oscar"))),
				Set.of("olga", "oscar")
		).detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.containsExactly(
						new DriftItem.SetDrift(
								"org_teams.core.members",
								Set.of("olga"),
								Set.of()
						),
						new DriftItem.SectionExtra(
								"org_teams.core.maintainers.oscar"
						)
				);
	}

	/** An export of an older drifty names such people in the parent team. */
	@Test
	void aDeclaredMemberOfAChildTeamAloneIsReportedAndNotAdded() {
		var parent = new ActualTeam(
				1,
				"parent",
				"parent",
				"",
				"closed",
				"notifications_enabled",
				null,
				Set.of(),
				Set.of(),
				Set.of("carol", "dave")
		);
		stubFor(
				put(
						urlPathEqualTo(
								"/orgs/my-org/teams/parent/memberships/alice"
						)
				).willReturn(aResponse().withStatus(200).withBody("{}"))
		);

		var fixes = group(
				Map.of(
						"parent",
						Desired.team()
								.withMembers(List.of("alice", "Carol"))
								.withMaintainers(List.of("dave"))
				),
				List.of(parent)
		).detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.filteredOn(DriftItem.OutOfReach.class::isInstance)
				.allSatisfy(
						item -> assertThat(item.message()).contains(
								"only through a child team",
								"Take them out of this team's entry, because once they leave the child team, --fix adds them",
								"add them to this team on GitHub"
						)
				)
				.extracting(DriftItem::path)
				.containsExactlyInAnyOrder(
						"org_teams.parent.members.Carol",
						"org_teams.parent.maintainers.dave"
				);
		assertThat(execute(fixes)).hasSize(2)
				.extracting(FixResult.Unfixed::outcome)
				.containsOnly(CheckResult.Outcome.FAILED);
		verify(1, putRequestedFor(anyUrl()));
	}

	/** One PUT settles it, so nothing is left to report as extra. */
	@Test
	void theOtherRoleOfSomebodyWhoIsNoOwnerIsChanged() {
		stubFor(
				put(urlPathEqualTo("/orgs/my-org/teams/core/memberships/alice"))
						.willReturn(aResponse().withStatus(200).withBody("{}"))
		);
		stubFor(
				put(urlPathEqualTo("/orgs/my-org/teams/core/memberships/bob"))
						.willReturn(aResponse().withStatus(200).withBody("{}"))
		);

		var fixes = group(
				Map.of(
						"core",
						Desired.team()
								.withMembers(List.of("alice"))
								.withMaintainers(List.of("bob"))
				),
				List.of(team(1, "core", null, Set.of("bob"), Set.of("alice"))),
				Set.of("olga")
		).detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.containsExactly(
						new DriftItem.FieldMismatch(
								"org_teams.core.maintainers.bob",
								"maintainer",
								"member"
						),
						new DriftItem.FieldMismatch(
								"org_teams.core.members.alice",
								"member",
								"maintainer"
						)
				);
		assertThat(fixes.stream().filter(fix -> !fix.items().isEmpty()))
				.flatExtracting(fix -> fix.fix().execute().unfixedItems())
				.isEmpty();
		verify(
				putRequestedFor(
						urlPathEqualTo(
								"/orgs/my-org/teams/core/memberships/alice"
						)
				).withRequestBody(equalToJson("{\"role\": \"member\"}"))
		);
		verify(
				putRequestedFor(
						urlPathEqualTo(
								"/orgs/my-org/teams/core/memberships/bob"
						)
				).withRequestBody(equalToJson("{\"role\": \"maintainer\"}"))
		);
	}

	private static void stubCreation(int userStatus) {
		stubFor(
				get(
						urlPathEqualTo("/user")
				).willReturn(aResponse().withStatus(userStatus).withBody("""
						{"login": "creator",
						 "message": "Resource not accessible by integration"}
						"""))
		);
		stubFor(
				post(urlPathEqualTo("/orgs/my-org/teams")).willReturn(
						aResponse().withStatus(201)
								.withBody(
										"{\"id\": 9, \"name\": \"core\", \"slug\": \"core\"}"
								)
				)
		);
		stubFor(
				put(urlPathMatching("/orgs/my-org/teams/core/memberships/.*"))
						.willReturn(
								aResponse().withFixedDelay(5)
										.withStatus(200)
										.withBody("{}")
						)
		);
	}

	private static final String CREATOR = "/orgs/my-org/teams/core/memberships/creator";

	private List<FixResult.Unfixed> create(
			Drifty.Team wanted,
			Set<String> owners
	) {
		return execute(
				group(Map.of("core", wanted), List.of(), owners).detect()
		);
	}

	/** GitHub makes whoever creates a team its maintainer. */
	@Test
	void whoeverCreatesATeamLeavesItAgainUnlessDeclared() {
		stubCreation(200);
		stubFor(
				delete(urlPathEqualTo(CREATOR))
						.willReturn(aResponse().withStatus(204))
		);

		assertThat(
				create(
						Desired.team().withMembers(List.of("alice")),
						Set.of("Creator")
				)
		).isEmpty();
		verify(1, deleteRequestedFor(urlPathEqualTo(CREATOR)));
		verify(
				1,
				putRequestedFor(
						urlPathEqualTo(
								"/orgs/my-org/teams/core/memberships/alice"
						)
				)
		);
	}

	@Test
	void aDeclaredCreatorStays() {
		stubCreation(200);

		assertThat(
				create(
						Desired.team().withMembers(List.of("Creator")),
						Set.of("creator")
				)
		).isEmpty();
		verify(0, deleteRequestedFor(anyUrl()));
	}

	/** Whoever is no owner may add nobody after giving up the role. */
	@Test
	void theCreatorsOwnRoleIsWrittenLast() {
		stubCreation(200);

		assertThat(
				create(
						Desired.team()
								.withMembers(List.of("Creator", "alice"))
								.withMaintainers(List.of("bob")),
						Set.of()
				)
		).isEmpty();
		assertThat(memberships()).last().isEqualTo("Creator");
		assertThat(memberships())
				.containsExactlyInAnyOrder("alice", "bob", "Creator");
	}

	/** The same in a team that exists: whoever is demoted comes last. */
	@Test
	void maintainersBecomeMembersAfterEverythingElse() {
		stubCreation(200);

		execute(
				group(
						Map.of(
								"core",
								Desired.team()
										.withMembers(
												List.of("creator", "alice")
										)
										.withMaintainers(List.of("bob", "carl"))
						),
						List.of(
								team(
										1,
										"core",
										null,
										Set.of("bob"),
										Set.of("creator")
								)
						)
				).detect()
		);

		assertThat(memberships()).hasSize(4).last().isEqualTo("creator");
	}

	/** Of several, the token's user is last, and a refusal stops no other. */
	@Test
	void theTokensUserIsDemotedAfterTheOthers() {
		stubCreation(200);
		stubFor(
				put(urlPathEqualTo("/orgs/my-org/teams/core/memberships/alice"))
						.willReturn(aResponse().withStatus(422))
		);

		var unfixed = execute(
				group(
						Map.of(
								"core",
								Desired.team()
										.withMembers(
												List.of(
														"Creator",
														"alice",
														"bob"
												)
										)
						),
						List.of(
								team(
										1,
										"core",
										null,
										Set.of(),
										Set.of("creator", "alice", "bob")
								)
						)
				).detect()
		);

		assertThat(memberships()).hasSize(3).last().isEqualTo("Creator");
		assertThat(unfixed).singleElement()
				.extracting(it -> it.item().path())
				.isEqualTo("org_teams.core.members.alice");
	}

	/** Who got a role, in order; the stub's delay keeps the times apart. */
	private static List<String> memberships() {
		return findAll(putRequestedFor(anyUrl())).stream()
				.sorted(Comparator.comparing(LoggedRequest::getLoggedDate))
				.map(request -> request.getUrl().replaceAll(".*/", ""))
				.toList();
	}

	/** Without the role, drifty could not change or even see the team. */
	@Test
	void aCreatorWhoIsNoOwnerStaysAndIsReported() {
		stubCreation(200);

		assertThat(create(Desired.team(), Set.of("olga"))).singleElement()
				.extracting(FixResult.Unfixed::reason)
				.asString()
				.contains("The team was created", "creator");
		verify(0, deleteRequestedFor(anyUrl()));
	}

	@Test
	void aCreatorGitHubKeepsIsReported_andTheMembersAreAddedAllTheSame() {
		stubCreation(200);
		stubFor(
				delete(urlPathEqualTo(CREATOR))
						.willReturn(aResponse().withStatus(403))
		);

		assertThat(
				create(
						Desired.team().withMembers(List.of("alice")),
						Set.of("creator")
				)
		).singleElement()
				.extracting(FixResult.Unfixed::reason)
				.asString()
				.contains("The team was created", "creator", "HTTP 403");
		verify(
				1,
				putRequestedFor(
						urlPathEqualTo(
								"/orgs/my-org/teams/core/memberships/alice"
						)
				)
		);
	}

	@Test
	void aRefusedMemberIsReportedBesideACreatorWhoStays() {
		stubCreation(200);
		stubFor(
				put(urlPathEqualTo("/orgs/my-org/teams/core/memberships/alice"))
						.willReturn(aResponse().withStatus(422))
		);

		assertThat(
				create(Desired.team().withMembers(List.of("alice")), Set.of())
		).singleElement()
				.extracting(FixResult.Unfixed::reason)
				.asString()
				.contains("creator", "HTTP 422", "alice");
	}

	/** An app's token has no user, so nobody became a member. */
	@Test
	void anAppsTokenCreatesATeamWithoutAMaintainer() {
		stubCreation(403);

		assertThat(create(Desired.team(), Set.of("creator"))).isEmpty();
		verify(1, postRequestedFor(urlPathEqualTo("/orgs/my-org/teams")));
		verify(0, deleteRequestedFor(anyUrl()));
	}

	/** Nobody could be taken out again, so nothing is begun. */
	@Test
	void aTeamIsNotCreatedWhileItsCreatorIsUnknown() {
		stubCreation(500);

		var fix = group(Map.of("core", Desired.team()), List.of()).detect()
				.getFirst()
				.fix();

		assertThatThrownBy(fix::execute).isInstanceOf(GitHubApiException.class);
		verify(0, postRequestedFor(anyUrl()));
	}

	@Test
	void missingTeam_isCreatedWithItsNameThenGivenItsMembers() {
		stubCreator("bob");
		stubFor(
				post(urlPathEqualTo("/orgs/my-org/teams")).willReturn(
						aResponse().withStatus(201)
								.withBody(
										"{\"id\": 9, \"name\": \"platform\", \"slug\": \"platform\"}"
								)
				)
		);
		stubFor(
				put(
						urlPathEqualTo(
								"/orgs/my-org/teams/platform/memberships/bob"
						)
				).willReturn(aResponse().withStatus(200).withBody("{}"))
		);

		var fixes = group(
				Map.of(
						"platform",
						Desired.team().withMaintainers(List.of("bob"))
				),
				List.of()
		).detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.singleElement()
				.isInstanceOf(DriftItem.SectionMissing.class);
		assertThat(fixes.getFirst().fix().execute().unfixedItems()).isEmpty();
		verify(
				postRequestedFor(urlPathEqualTo("/orgs/my-org/teams"))
						.withRequestBody(
								equalToJson(
										"""
												{"name": "platform", "description": "", "notification_setting": "notifications_enabled"}
												"""
								)
						)
		);
		verify(
				putRequestedFor(
						urlPathEqualTo(
								"/orgs/my-org/teams/platform/memberships/bob"
						)
				).withRequestBody(equalToJson("{\"role\": \"maintainer\"}"))
		);
	}

	@Test
	void missingTeam_withAParent_sendsTheResolvedParentId() {
		stubCreator("bob");
		stubFor(
				post(urlPathEqualTo("/orgs/my-org/teams")).willReturn(
						aResponse().withStatus(201)
								.withBody(
										"{\"id\": 9, \"name\": \"platform\", \"slug\": \"platform\"}"
								)
				)
		);

		var fixes = group(
				Map.of(
						"platform",
						Desired.team()
								.withParent("parents")
								.withMaintainers(List.of("bob")),
						"parents",
						Desired.team()
				),
				List.of(team(2, "parents", null, Set.of(), Set.of()))
		).detect();

		var missing = fixes.stream()
				.filter(
						f -> f.items()
								.stream()
								.anyMatch(
										i -> i instanceof DriftItem.SectionMissing
								)
				)
				.toList();
		assertThat(missing).singleElement()
				.extracting(f -> f.fix().execute().unfixedItems())
				.asInstanceOf(
						org.assertj.core.api.InstanceOfAssertFactories
								.list(FixResult.Unfixed.class)
				)
				.isEmpty();
		verify(
				postRequestedFor(urlPathEqualTo("/orgs/my-org/teams"))
						.withRequestBody(
								equalToJson(
										"""
												{"name": "platform", "description": "", "notification_setting": "notifications_enabled", "parent_team_id": 2}
												"""
								)
						)
		);
	}

	@Test
	void droppingTheParent_patchesAnExplicitNull() {
		stubFor(
				patch(urlPathEqualTo("/orgs/my-org/teams/core"))
						.willReturn(aResponse().withStatus(200).withBody("{}"))
		);

		var fixes = group(
				Map.of("core", Desired.team()),
				List.of(team(1, "core", "parents", Set.of(), Set.of()))
		).detect();

		assertThat(fixes.getFirst().fix().execute().unfixedItems()).isEmpty();
		verify(
				patchRequestedFor(urlPathEqualTo("/orgs/my-org/teams/core"))
						.withRequestBody(
								equalToJson(
										"""
												{"description": "", "notification_setting": "notifications_enabled", "parent_team_id": null}
												"""
								)
						)
		);
	}

	@Test
	void extraTeam_isReportedAndNeverDeleted() {
		var fixes = group(
				Map.of(),
				List.of(team(1, "stray", null, Set.of(), Set.of()))
		).detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.singleElement()
				.isInstanceOf(DriftItem.SectionExtra.class);
		assertThat(fixes.getFirst().fix().execute().unfixedItems())
				.singleElement()
				.extracting(FixResult.Unfixed::reason)
				.asString()
				.contains("does not delete teams");
	}

	@Test
	void anotherCaseIsTheSameTeamAndMember() {
		var fixes = group(
				Map.of(
						"Core",
						Desired.team()
								.withName("core")
								.withParent("Parents")
								.withMembers(List.of("Alice"))
								.withMaintainers(List.of("Bob"))
				),
				List.of(
						team(
								1,
								"core",
								"parents",
								Set.of("alice", "malice"),
								Set.of("bob", "rob")
						),
						team(2, "parents", null, Set.of(), Set.of())
				)
		).detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.containsExactly(
						new DriftItem.SectionExtra(
								"org_teams.Core.members.malice"
						),
						new DriftItem.SectionExtra(
								"org_teams.Core.maintainers.rob"
						),
						new DriftItem.SectionExtra("org_teams.parents")
				);
	}

	/** Found in the listing, so no request asks for its id. */
	@Test
	void aParentInAnotherCaseIsResolvedFromTheListing() {
		stubFor(
				patch(urlPathEqualTo("/orgs/my-org/teams/core"))
						.willReturn(aResponse().withStatus(200).withBody("{}"))
		);
		var fixes = group(
				Map.of("core", Desired.team().withParent("Parents")),
				List.of(
						team(1, "core", null, Set.of(), Set.of()),
						team(2, "parents", null, Set.of(), Set.of())
				)
		).detect();

		assertThat(fixes.getFirst().fix().execute().unfixedItems()).isEmpty();
	}

}
