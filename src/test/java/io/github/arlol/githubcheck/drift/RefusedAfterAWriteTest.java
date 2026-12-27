package io.github.arlol.githubcheck.drift;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.github.tomakehurst.wiremock.client.MappingBuilder;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.actual.ActualCodeSecurityConfiguration;
import io.github.arlol.githubcheck.actual.ActualGitHubCodeSecurityConfiguration;
import io.github.arlol.githubcheck.actual.ActualPages;
import io.github.arlol.githubcheck.actual.ActualRunnerGroup;
import io.github.arlol.githubcheck.actual.ActualTeam;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

/**
 * GitHub refuses the second request of a fix with a text that names the plan.
 * By then the first one has changed something, so the fix is FAILED, which the
 * summary of failed fixes lists, and not UNAVAILABLE.
 */
@ExtendWith(LoopbackWireMock.class)
class RefusedAfterAWriteTest {

	private static final String ORG = "/orgs/my-org";
	private static final String REPO = "/repos/owner/repo";
	private static final RepoRef REF = new RepoRef("owner", "repo");

	private GitHubClient client;

	@BeforeEach
	void setUp(WireMockRuntimeInfo wm) {
		client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		stubFor(any(anyUrl()).atPriority(10).willReturn(okJson("{}")));
		stubFor(
				put(urlPathEqualTo(REPO + "/pages"))
						.willReturn(aResponse().withStatus(204))
		);
	}

	private static ResponseDefinitionBuilder created(String body) {
		return aResponse().withStatus(201).withBody(body);
	}

	private static void refuse(MappingBuilder request) {
		stubFor(
				request.atPriority(1)
						.willReturn(
								aResponse().withStatus(403)
										.withBody(
												"{\"message\": \"Upgrade to GitHub Team to use this feature\"}"
										)
						)
		);
	}

	private static void assertFailed(DriftGroup<?> group) {
		assertThat(
				DriftFixer.applyFixes(Map.of(group, group.detect())).unfixed()
		).singleElement().satisfies(unfixed -> {
			assertThat(unfixed.reason()).contains("Upgrade to GitHub");
			assertThat(unfixed.unavailable()).isFalse();
		});
	}

	private static ActualTeam team(Set<String> members) {
		return new ActualTeam(
				1,
				"core",
				"core",
				"",
				"closed",
				"notifications_enabled",
				null,
				members,
				Set.of()
		);
	}

	private OrgTeamsDriftGroup teams(
			List<ActualTeam> actual,
			String... members
	) {
		return new OrgTeamsDriftGroup(
				Map.of("core", Desired.team().withMembers(List.of(members))),
				actual,
				Set.of(),
				Set.of(),
				client,
				"my-org"
		);
	}

	private static void createsATeam(String creator) {
		stubFor(
				get(urlPathEqualTo("/user"))
						.willReturn(okJson("{\"login\": \"" + creator + "\"}"))
		);
		stubFor(
				post(urlPathEqualTo(ORG + "/teams")).willReturn(
						created(
								"{\"id\": 1, \"name\": \"core\", \"slug\": \"core\"}"
						)
				)
		);
	}

	/** Beside a creator who stays, and without one. */
	@ParameterizedTest
	@CsvSource({ "alice", "stranger" })
	void aNewTeamWithoutOneOfItsMembers(String creator) {
		createsATeam(creator);
		refuse(put(urlPathEqualTo(ORG + "/teams/core/memberships/bob")));

		assertFailed(teams(List.of(), "alice", "bob"));
	}

	@Test
	void aTeamThatGotOnlySomeOfItsMembers() {
		refuse(put(urlPathEqualTo(ORG + "/teams/core/memberships/bob")));

		assertFailed(teams(List.of(team(Set.of())), "alice", "bob"));
	}

	@Test
	void aRunnerGroupThatIsSelectedWithoutItsList() {
		refuse(
				put(
						urlPathEqualTo(
								ORG + "/actions/runner-groups/2/repositories"
						)
				)
		);

		assertFailed(
				new OrgRunnerGroupsDriftGroup(
						Map.of(
								"gpu",
								Desired.runnerGroup()
										.withVisibility(
												Drifty.RunnerGroupVisibility.SELECTED
										)
										.withSelectedRepositories(
												List.of("one")
										)
						),
						List.of(
								new ActualRunnerGroup(
										2,
										"gpu",
										"all",
										false,
										false,
										false,
										Set.of(),
										List.of()
								)
						),
						List.of(),
						List.of(),
						Map.of("one", 10L),
						client,
						"my-org"
				)
		);
	}

	@ParameterizedTest
	@CsvSource({ "PUT, defaults", "POST, attach" })
	void aNewCodeSecurityConfiguration(String method, String step) {
		String path = ORG + "/code-security/configurations";
		stubFor(
				post(urlPathEqualTo(path))
						.willReturn(created("{\"id\": 9, \"name\": \"new\"}"))
		);
		var url = urlPathEqualTo(path + "/9/" + step);
		refuse("PUT".equals(method) ? put(url) : post(url));

		assertFailed(
				new OrgCodeSecurityConfigurationsDriftGroup(
						Map.of(
								"new",
								Desired.codeSecurityConfiguration()
										.withAdvancedSecurity(
												Drifty.AdvancedSecuritySetting.ENABLED
										)
										.withDefaultForNewRepos(
												Drifty.DefaultForNewRepos.PUBLIC
										)
										.withRepositories(List.of("one"))
						),
						List.<ActualCodeSecurityConfiguration>of(),
						Map.of(),
						List.of(),
						Map.of("one", 10L),
						client,
						"my-org"
				)
		);
	}

	/** It has gained one kind of repository and does not give up the other. */
	@Test
	void aDefaultThatIsNotNarrowed() {
		String defaults = ORG + "/code-security/configurations/17/defaults";
		refuse(
				put(urlPathEqualTo(defaults))
						.withRequestBody(containing("private_and_internal"))
		);

		assertFailed(
				new OrgCodeSecurityConfigurationsDriftGroup(
						Map.of(),
						List.of(),
						Map.of(
								"GitHub recommended",
								new Drifty.GitHubCodeSecurityConfiguration(
										Drifty.DefaultForNewRepos.PRIVATE_AND_INTERNAL,
										null
								)
						),
						List.of(
								new ActualGitHubCodeSecurityConfiguration(
										17,
										"GitHub recommended",
										"public",
										Set.of()
								)
						),
						Map.of(),
						client,
						"my-org"
				)
		);
		verify(2, putRequestedFor(urlPathEqualTo(defaults)));
	}

	private PagesDriftGroup pages(Optional<ActualPages> actual) {
		return new PagesDriftGroup(
				Desired.pages().withCname("docs.example.com"),
				actual,
				client,
				REF
		);
	}

	private static void site(String cname) {
		String site = "{\"build_type\": \"workflow\", \"cname\": " + cname
				+ ", \"custom_404\": false, \"public\": true, \"https_enforced\": false}";
		stubFor(get(urlPathEqualTo(REPO + "/pages")).willReturn(okJson(site)));
		stubFor(
				post(urlPathEqualTo(REPO + "/pages")).willReturn(created(site))
		);
	}

	@Test
	void aNewSiteWithoutItsDomain() {
		site("null");
		refuse(put(urlPathEqualTo(REPO + "/pages")));

		assertFailed(pages(Optional.empty()));
	}

	@Test
	void aSiteWithItsNewDomainAndWithoutHttps() {
		site("\"docs.example.com\"");
		refuse(
				put(urlPathEqualTo(REPO + "/pages"))
						.withRequestBody(containing("https_enforced"))
		);

		assertFailed(
				pages(
						Optional.of(
								new ActualPages(
										"workflow",
										Optional.empty(),
										true,
										"",
										null
								)
						)
				)
		);
	}

	@Test
	void aSiteWithItsNewBuildAndWithoutHttps() {
		site("\"docs.example.com\"");
		refuse(
				put(urlPathEqualTo(REPO + "/pages"))
						.withRequestBody(containing("https_enforced"))
		);

		assertFailed(
				new PagesDriftGroup(
						Desired.legacyPages("main", "/docs")
								.withCname("docs.example.com"),
						Optional.of(
								new ActualPages(
										"legacy",
										Optional.of(
												new ActualPages.Source(
														"main",
														"/"
												)
										),
										true,
										"docs.example.com",
										null
								)
						),
						client,
						REF
				)
		);
	}

	@Test
	void aNewLabelThatIsNotArchived() {
		stubFor(
				post(urlPathEqualTo(REPO + "/labels")).willReturn(
						created(
								"{\"id\": 1, \"name\": \"old\", \"color\": \"ededed\"}"
						)
				)
		);
		refuse(patch(urlPathEqualTo(REPO + "/labels/old")));

		assertFailed(
				new LabelsDriftGroup(
						Map.of("old", Desired.label().withArchived(true)),
						List.of(),
						client,
						REF
				)
		);
	}

	@Test
	void aNewBranchProtectionWithoutSignedCommits() {
		refuse(
				post(
						urlPathEqualTo(
								REPO + "/branches/main/protection/required_signatures"
						)
				)
		);

		assertFailed(
				new BranchProtectionDriftGroup(
						Map.of(
								"main",
								Desired.branchProtection()
										.withRequiredSignatures(true)
						),
						Map.of(),
						Map.of(),
						Set.of(),
						client,
						REF
				)
		);
	}

}
