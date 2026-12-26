package io.github.arlol.githubcheck.drift;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.getAllServeEvents;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.actual.ActualRunnerGroup;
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
				repositories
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
	void switchingToASelectionWritesBoth() {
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

	/**
	 * Until the selection is written, the one GitHub remembers applies. It must
	 * not get what its repositories could not use before.
	 */
	@Test
	void switchingToAnEmptySelectionWritesItBeforeAnythingIsLoosened() {
		stubFor(
				patch(urlPathEqualTo(BASE + "/2"))
						.willReturn(aResponse().withStatus(200).withBody("{}"))
		);
		stubFor(
				put(urlPathEqualTo(BASE + "/2/repositories"))
						.willReturn(aResponse().withStatus(204))
		);
		var current = new ActualRunnerGroup(
				2,
				"gpu",
				"private",
				false,
				true,
				true,
				Set.of("my-org/one/.github/workflows/ci.yml@main"),
				List.of()
		);

		var fixes = driftGroup(
				Map.of(
						"gpu",
						Desired.runnerGroup()
								.withVisibility(
										Drifty.RunnerGroupVisibility.SELECTED
								)
								.withAllowsPublicRepositories(true)
				),
				List.of(current)
		).detect();

		assertThat(fixes).singleElement()
				.satisfies(
						fix -> assertThat(fix.fix().execute().unfixedItems())
								.isEmpty()
				);
		assertThat(fixes.getFirst().items()).extracting(DriftItem::message)
				.contains(
						"org_runner_groups.gpu.selected_repositories: want=[] got=null"
				);
		assertThat(
				getAllServeEvents().reversed()
						.stream()
						.map(event -> event.getRequest().getBodyAsString())
		).containsExactly(
				"{\"name\":\"gpu\",\"visibility\":\"selected\",\"allows_public_repositories\":false,\"restricted_to_workflows\":true,\"selected_workflows\":[\"my-org/one/.github/workflows/ci.yml@main\"]}",
				"{\"selected_repository_ids\":[]}",
				"{\"name\":\"gpu\",\"visibility\":\"selected\",\"allows_public_repositories\":true,\"restricted_to_workflows\":false,\"selected_workflows\":[]}"
		);
	}

	@Test
	void anUnknownRepositoryStopsTheSwitchToTheSelection() {
		var fixes = driftGroup(
				Map.of(
						"gpu",
						Desired.runnerGroup()
								.withVisibility(
										Drifty.RunnerGroupVisibility.SELECTED
								)
								.withSelectedRepositories(List.of("nope"))
				),
				List.of(group(2, "gpu", "all", false, List.of()))
		).detect();

		assertThat(fixes.getFirst().fix().execute().unfixedItems()).hasSize(2)
				.extracting(FixResult.Unfixed::reason)
				.containsOnly("no repository nope in my-org");
		assertThat(getAllServeEvents()).isEmpty();
	}

}
