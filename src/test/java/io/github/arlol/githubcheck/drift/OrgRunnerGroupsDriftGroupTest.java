package io.github.arlol.githubcheck.drift;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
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

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.CheckResult;
import io.github.arlol.githubcheck.actual.ActualRunnerGroup;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

@ExtendWith(LoopbackWireMock.class)
class OrgRunnerGroupsDriftGroupTest {

	private static final String BASE = "/orgs/my-org/actions/runner-groups";

	private GitHubClient client;

	@BeforeEach
	void setUp(WireMockRuntimeInfo wm) {
		client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
	}

	private static ActualRunnerGroup group(
			long id,
			String name,
			String visibility,
			boolean isDefault,
			List<String> repositories
	) {
		return new ActualRunnerGroup(
				id,
				name,
				visibility,
				isDefault,
				false,
				false,
				Set.of(),
				repositories,
				false,
				Reading.of(List.of())
		);
	}

	private OrgRunnerGroupsDriftGroup driftGroup(
			Map<String, Drifty.RunnerGroup> desired,
			List<ActualRunnerGroup> actual
	) {
		return new OrgRunnerGroupsDriftGroup(
				desired,
				actual,
				List.of("shared"),
				List.of(),
				Map.of("one", 10L, "two", 11L),
				client,
				"my-org"
		);
	}

	@Test
	void noDrift_whenGroupsMatch_andTheDefaultIsNeverExtra() {
		var group = driftGroup(
				Map.of("gpu", Desired.runnerGroup()),
				List.of(
						group(1, "Default", "all", true, List.of()),
						group(2, "gpu", "all", false, List.of())
				)
		);

		assertThat(group.detect()).flatExtracting(DriftFix::items).isEmpty();
		assertThat(group.name())
				.isEqualTo(Drifty.OrgGroupName.ORG_RUNNER_GROUPS);
	}

	@Test
	void settingsAndSelectionAreSeparateFixes() {
		stubFor(
				patch(urlPathEqualTo(BASE + "/2"))
						.willReturn(aResponse().withStatus(200).withBody("{}"))
		);
		stubFor(
				put(urlPathEqualTo(BASE + "/2/repositories"))
						.willReturn(aResponse().withStatus(204))
		);
		var wanted = Desired.runnerGroup()
				.withVisibility(Drifty.RunnerGroupVisibility.SELECTED)
				.withSelectedRepositories(List.of("one", "two"))
				.withRestrictedToWorkflows(true)
				.withSelectedWorkflows(
						List.of(
								"my-org/one/.github/workflows/ci.yml@refs/heads/main"
						)
				);

		var fixes = driftGroup(
				Map.of("gpu", wanted),
				List.of(group(2, "gpu", "all", false, List.of()))
		).detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.extracting(DriftItem::path)
				.containsExactlyInAnyOrder(
						"org_runner_groups.gpu.visibility",
						"org_runner_groups.gpu.restricted_to_workflows",
						"org_runner_groups.gpu.selected_workflows",
						"org_runner_groups.gpu.selected_repositories"
				);
		for (var fix : fixes) {
			assertThat(fix.fix().execute().unfixedItems()).isEmpty();
		}
		verify(
				patchRequestedFor(urlPathEqualTo(BASE + "/2")).withRequestBody(
						equalToJson(
								"""
										{"name": "gpu", "visibility": "selected",
										 "allows_public_repositories": false, "restricted_to_workflows": true,
										 "selected_workflows": ["my-org/one/.github/workflows/ci.yml@refs/heads/main"]}
										"""
						)
				)
		);
		verify(
				putRequestedFor(
						urlPathEqualTo(BASE + "/2/repositories")
				).withRequestBody(
						equalToJson("{\"selected_repository_ids\": [10, 11]}")
				)
		);
	}

	/**
	 * Naming "selected" empties the group's list, even where it is "selected"
	 * already.
	 */
	@Test
	void visibilityIsSentOnlyWhenItChanges() {
		stubFor(
				patch(urlPathEqualTo(BASE + "/2"))
						.willReturn(aResponse().withStatus(200).withBody("{}"))
		);
		var wanted = Desired.runnerGroup()
				.withVisibility(Drifty.RunnerGroupVisibility.SELECTED)
				.withSelectedRepositories(List.of("one"))
				.withAllowsPublicRepositories(true);

		var fixes = driftGroup(
				Map.of("gpu", wanted),
				List.of(group(2, "gpu", "selected", false, List.of("one")))
		).detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.extracting(DriftItem::path)
				.containsExactly(
						"org_runner_groups.gpu.allows_public_repositories"
				);
		assertThat(fixes.getFirst().fix().execute().unfixedItems()).isEmpty();
		verify(
				patchRequestedFor(urlPathEqualTo(BASE + "/2")).withRequestBody(
						equalToJson(
								"""
										{"name": "gpu", "allows_public_repositories": true,
										 "restricted_to_workflows": false, "selected_workflows": []}
										"""
						)
				)
		);
	}

	/** GitHub answers 204 to a list under another visibility and drops it. */
	@Test
	void theSelectionIsNotSentAfterARefusedSwitchToSelected() {
		stubFor(
				patch(urlPathEqualTo(BASE + "/2"))
						.willReturn(aResponse().withStatus(422))
		);
		stubFor(
				put(urlPathEqualTo(BASE + "/2/repositories"))
						.willReturn(aResponse().withStatus(204))
		);
		var group = driftGroup(
				Map.of(
						"gpu",
						Desired.runnerGroup()
								.withVisibility(
										Drifty.RunnerGroupVisibility.SELECTED
								)
								.withSelectedRepositories(List.of("one"))
				),
				List.of(group(2, "gpu", "all", false, List.of()))
		);

		var outcome = DriftFixer.applyFixes(Map.of(group, group.detect()));

		assertThat(outcome.unfixed()).hasSize(2);
		verify(0, putRequestedFor(urlPathEqualTo(BASE + "/2/repositories")));
	}

	/** The empty list would take the group away from its repositories. */
	@Test
	void theSelectionIsNotEmptiedWhenTheConfigWantsNone() {
		stubFor(
				patch(urlPathEqualTo(BASE + "/2"))
						.willReturn(aResponse().withStatus(422))
		);
		stubFor(
				put(urlPathEqualTo(BASE + "/2/repositories"))
						.willReturn(aResponse().withStatus(204))
		);
		for (var visibility : List.of(
				Drifty.RunnerGroupVisibility.ALL,
				Drifty.RunnerGroupVisibility.PRIVATE
		)) {
			var group = driftGroup(
					Map.of(
							"gpu",
							Desired.runnerGroup().withVisibility(visibility)
					),
					List.of(group(2, "gpu", "selected", false, List.of("one")))
			);

			var outcome = DriftFixer.applyFixes(Map.of(group, group.detect()));

			assertThat(outcome.unfixed()).hasSize(1);
		}
		verify(0, putRequestedFor(urlPathEqualTo(BASE + "/2/repositories")));
	}

	@Test
	void missingGroup_isPostedWithItsRepositoryIds() {
		stubFor(
				post(urlPathEqualTo(BASE)).willReturn(
						aResponse().withStatus(201)
								.withBody("{\"id\": 3, \"name\": \"gpu\"}")
				)
		);
		var wanted = Desired.runnerGroup()
				.withVisibility(Drifty.RunnerGroupVisibility.SELECTED)
				.withSelectedRepositories(List.of("one"));

		var fixes = driftGroup(Map.of("gpu", wanted), List.of()).detect();

		assertThat(fixes.getFirst().fix().execute().unfixedItems()).isEmpty();
		verify(
				postRequestedFor(urlPathEqualTo(BASE)).withRequestBody(
						equalToJson(
								"""
										{"name": "gpu", "visibility": "selected", "selected_repository_ids": [10],
										 "allows_public_repositories": false, "restricted_to_workflows": false,
										 "selected_workflows": []}
										"""
						)
				)
		);
	}

	@Test
	void unknownRepository_isReportedUnfixed() {
		var wanted = Desired.runnerGroup()
				.withVisibility(Drifty.RunnerGroupVisibility.SELECTED)
				.withSelectedRepositories(List.of("nope"));

		var fixes = driftGroup(Map.of("gpu", wanted), List.of()).detect();

		assertThat(fixes.getFirst().fix().execute().unfixedItems())
				.singleElement()
				.extracting(FixResult.Unfixed::reason)
				.asString()
				.contains("no repository nope");
	}

	@Test
	void extraGroup_isDeleted() {
		stubFor(
				get(urlPathEqualTo(BASE + "/5/hosted-runners"))
						.willReturn(okJson("{\"runners\": []}"))
		);
		stubFor(
				delete(urlPathEqualTo(BASE + "/5"))
						.willReturn(aResponse().withStatus(204))
		);

		var fixes = driftGroup(
				Map.of(),
				List.of(group(5, "stray", "all", false, List.of()))
		).detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.singleElement()
				.isInstanceOf(DriftItem.SectionExtra.class);
		assertThat(fixes.getFirst().fix().execute().unfixedItems()).isEmpty();
		verify(deleteRequestedFor(urlPathEqualTo(BASE + "/5")));
	}

	/** Nobody looked for runners in it, so nobody can say it has none. */
	@Test
	void anExtraGroupWhoseRunnersWereNotReadStays() {
		var unread = new ActualRunnerGroup(
				5,
				"stray",
				"all",
				false,
				false,
				false,
				Set.of(),
				List.of()
		);

		assertThat(driftGroup(Map.of(), List.of(unread)).detect())
				.singleElement()
				.satisfies(fix -> assertThat(fix.actionable()).isFalse());
	}

	/** GitHub's answer of 2026-12-29. The other group still goes. */
	@Test
	void aRunnerThatJoinedSinceTheReadFailsOnlyItsGroup() {
		stubFor(
				get(urlPathMatching(BASE + "/[56]/hosted-runners"))
						.willReturn(okJson("{\"runners\": []}"))
		);
		stubFor(
				delete(urlPathEqualTo(BASE + "/5")).willReturn(
						aResponse().withStatus(422)
								.withBody(
										"{\"message\": \"This group cannot be deleted because it contains runners.\"}"
								)
				)
		);
		stubFor(
				delete(urlPathEqualTo(BASE + "/6"))
						.willReturn(aResponse().withStatus(204))
		);
		var group = driftGroup(
				Map.of(),
				List.of(
						group(5, "joined", "all", false, List.of()),
						group(6, "stray", "all", false, List.of())
				)
		);

		var reports = DriftFixer.fixReports(
				DriftFixer.applyFixes(Map.of(group, group.detect()))
		);

		assertThat(reports).extracting(CheckResult.FixReport::message)
				.satisfiesExactlyInAnyOrder(
						joined -> assertThat(joined)
								.startsWith(
										"org_runner_groups.joined: FAILED ("
								)
								.contains(
										"HTTP 422",
										"This group cannot be deleted because it contains runners."
								),
						stray -> assertThat(stray)
								.isEqualTo("org_runner_groups.stray: FIXED")
				);
	}

	@Test
	void aLongListOfRunnersIsCutShort() {
		var many = new ActualRunnerGroup(
				5,
				"stray",
				"all",
				false,
				false,
				false,
				Set.of(),
				List.of(),
				false,
				Reading.of(List.of("a", "b", "c", "d", "e", "f", "g"))
		);

		assertThat(driftGroup(Map.of(), List.of(many)).detect())
				.flatExtracting(DriftFix::items)
				.singleElement()
				.extracting(DriftItem::message)
				.asString()
				.endsWith("first: a, b, c, d, e and 2 more)");
	}

	@Test
	void aSelectedRepositoryInAnotherCaseIsTheSame() {
		stubFor(
				put(urlPathEqualTo(BASE + "/2/repositories"))
						.willReturn(aResponse().withStatus(204))
		);
		var wanted = Desired.runnerGroup()
				.withVisibility(Drifty.RunnerGroupVisibility.SELECTED)
				.withSelectedRepositories(List.of("One"));

		var fixes = driftGroup(
				Map.of("gpu", wanted),
				List.of(
						group(
								2,
								"gpu",
								"selected",
								false,
								List.of("one", "two")
						)
				)
		).detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.containsExactly(
						new DriftItem.SetDrift(
								"org_runner_groups.gpu.selected_repositories",
								Set.of(),
								Set.of("two")
						)
				);
		assertThat(fixes.getLast().fix().execute().unfixedItems()).isEmpty();
	}

	@Test
	void anExtraGroupStaysWhenACreateFailed() {
		stubFor(
				post(urlPathEqualTo(BASE))
						.willReturn(aResponse().withStatus(422))
		);
		var group = driftGroup(
				Map.of("new", Desired.runnerGroup()),
				List.of(group(2, "old", "all", false, List.of()))
		);

		var outcome = DriftFixer.applyFixes(Map.of(group, group.detect()));

		assertThat(outcome.unfixed()).hasSize(2);
		verify(0, deleteRequestedFor(urlPathEqualTo(BASE + "/2")));
	}

	@Test
	void anOwnGroupNamedLikeAnInheritedOneIsComparedAsItsOwn() {
		stubFor(
				patch(urlPathEqualTo(BASE + "/2"))
						.willReturn(aResponse().withStatus(200).withBody("{}"))
		);

		var fixes = driftGroup(
				Map.of("shared", Desired.runnerGroup()),
				List.of(group(2, "shared", "private", false, List.of()))
		).detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.extracting(DriftItem::path)
				.containsExactly("org_runner_groups.shared.visibility");
		assertThat(fixes.getFirst().fix().execute().unfixedItems()).isEmpty();
		verify(patchRequestedFor(urlPathEqualTo(BASE + "/2")));
	}

	@Test
	void aGroupInAnotherCaseIsRenamedUnlessItIsTheDefault() {
		stubFor(
				patch(urlPathEqualTo(BASE + "/2"))
						.willReturn(aResponse().withStatus(200).withBody("{}"))
		);
		var group = driftGroup(
				Map.of(
						"gpu",
						Desired.runnerGroup(),
						"default",
						Desired.runnerGroup()
				),
				List.of(
						group(1, "Default", "all", true, List.of()),
						group(2, "GPU", "all", false, List.of())
				)
		);

		assertThat(group.detect()).flatExtracting(DriftFix::items)
				.extracting(DriftItem::message)
				.containsExactlyInAnyOrder(
						"org_runner_groups.default: missing",
						"org_runner_groups.gpu.name: want=gpu got=GPU"
				);
	}

}
