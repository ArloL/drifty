package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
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

/** An organization's larger runners, with their groups, through the checker. */
class OrgLargerRunnersTest {

	private static final String RUNNERS = "/actions/hosted-runners";
	private static final String GROUPS = "/actions/runner-groups";
	private static final String PAGE = "?per_page=100";
	private static final String IN_OLD = GROUPS + "/3/hosted-runners" + PAGE;
	private static final String OWN_IN_OLD = GROUPS + "/3/runners" + PAGE;
	private static final String GROUP = "org_larger_runners.";
	/** GitHub's own example, of 2026-12-26, where drifty reads it. */
	private static final String BIG = """
			{"id": 7, "name": "big", "status": "Ready", "platform": "linux-x64",
			 "runner_group_id": 2, "maximum_runners": 4, "public_ip_enabled": false,
			 "image_details": {"id": "ubuntu-24.04", "source": "github", "version": "latest"},
			 "machine_size_details": {"id": "8-core", "cpu_cores": 8}}
			""";
	private static final String GPU = """
			{"id": 2, "name": "gpu", "visibility": "all", "default": false,
			 "inherited": false, "allows_public_repositories": false,
			 "restricted_to_workflows": false, "selected_workflows": []}
			""";
	private static final String OLD = GPU.replace("\"id\": 2", "\"id\": 3")
			.replace("gpu", "old");

	private static final SettingsServer GITHUB = new SettingsServer();

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(GITHUB))
			.build();

	@BeforeEach
	void setUp() {
		GITHUB.reset();
		has(BIG);
		groups(GPU);
		answers(BIG);
		GITHUB.serve(IN_OLD, "{\"runners\": []}", 200, (old, _) -> old);
		GITHUB.serve(OWN_IN_OLD, "{\"runners\": []}", 200, (old, _) -> old);
		GITHUB.serve(GROUPS + "/3", "{}", 204, (old, _) -> old);
		wm.stubFor(any(anyUrl()).willReturn(ok()));
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme"))
						.willReturn(okJson("{\"login\": \"acme\"}"))
		);
	}

	private static void has(String... runners) {
		GITHUB.serve(
				RUNNERS + PAGE,
				"{\"runners\": [" + String.join(",", runners) + "]}",
				200,
				(old, _) -> old
		);
	}

	private static void groups(String... groups) {
		GITHUB.serve(
				GROUPS + PAGE,
				"{\"runner_groups\": [" + String.join(",", groups) + "]}",
				200,
				(old, _) -> old
		);
	}

	/** What GitHub makes of the next write. */
	private static void answers(String runner) {
		GITHUB.serve(RUNNERS, runner, 201, (old, _) -> old);
		GITHUB.serve(RUNNERS + "/7", runner, 200, (old, _) -> old);
	}

	@Test
	void undeclaredSendsNothing() {
		assertThat(run(true, null).status()).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
	}

	@Test
	void aRunnerAsDeclaredIsClean() {
		assertThat(run(false, Map.of("big", Desired.largerRunner())).status())
				.isEqualTo(CheckResult.Status.OK);
	}

	@Test
	void aFixSendsOnlyWhatDiffers() {
		answers(
				BIG.replace("ners\": 4", "ners\": 2")
						.replace("8-core", "4-core")
		);
		var declared = Map.of(
				"big",
				Desired.largerRunner().withSize("4-core").withMaximumRunners(2L)
		);

		assertThat(run(false, declared).diffs()).containsExactly(
				GROUP + "big.size: want=4-core got=8-core",
				GROUP + "big.maximum_runners: want=2 got=4"
		);
		assertThat(run(true, declared).fixReports()).hasSize(2)
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.writes()).containsExactly(
				"PATCH " + RUNNERS
						+ "/7 {\"maximum_runners\":2,\"size\":\"4-core\"}"
		);
	}

	/** Alone, a higher maximum could go to the larger size. */
	@Test
	void aRefusedUpdateIsNotTakenApart() {
		GITHUB.refuse(_ -> true);

		assertThat(
				run(
						true,
						Map.of(
								"big",
								Desired.largerRunner()
										.withSize("4-core")
										.withMaximumRunners(20L)
						)
				).fixReports()
		).hasSize(2).noneMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.writes()).hasSize(1);
	}

	@Test
	void theImageGoesOutWhole() {
		answers(
				BIG.replace(
						"\"id\": \"ubuntu-24.04\", \"source\": \"github\", \"version\": \"latest\"",
						"\"id\": 3, \"source\": \"custom\", \"version\": \"1.2.0\""
				)
		);

		assertThat(
				run(
						true,
						Map.of(
								"big",
								Desired.largerRunner()
										.withImage("3")
										.withImageSource(
												Drifty.LargerRunnerImageSource.CUSTOM
										)
										.withImageVersion("1.2.0")
						)
				).fixReports()
		).hasSize(3).allMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.writes()).containsExactly(
				"PATCH " + RUNNERS
						+ "/7 {\"image_id\":\"3\",\"image_source\":\"custom\",\"image_version\":\"1.2.0\"}"
		);
	}

	@Test
	void aMissingRunnerIsCreatedAndAnExtraOneStays() {
		answers(BIG.replace("\"big\"", "\"new\""));
		var declared = Map.of("new", Desired.largerRunner());

		var check = run(false, declared);
		assertThat(check.diffs()).containsExactly(
				GROUP + "new: missing",
				GROUP + "big: extra (should not exist)"
		);
		assertThat(messages(run(true, declared))).containsExactlyInAnyOrder(
				GROUP + "new: FIXED",
				GROUP + "big: LEFT ALONE (drifty does not delete a larger runner: the workflows that name it would stop, and its static addresses would be lost)"
		);
		assertThat(GITHUB.writes()).containsExactly(
				"POST " + RUNNERS
						+ " {\"name\":\"new\",\"image\":{\"id\":\"ubuntu-24.04\",\"source\":\"github\"},\"size\":\"8-core\",\"runner_group_id\":2,\"maximum_runners\":4}"
		);
	}

	/** GitHub took it and is still at work, so its answer proves nothing. */
	@Test
	void anAnswerOf202CountsAsTaken() {
		GITHUB.serve(RUNNERS, "{}", 202, (old, _) -> old);
		GITHUB.serve(RUNNERS + "/7", "{}", 202, (old, _) -> old);

		assertThat(
				messages(
						run(
								true,
								Map.of(
										"new",
										Desired.largerRunner(),
										"big",
										Desired.largerRunner()
												.withSize("4-core")
												.withMaximumRunners(2L)
												.withStaticIp(true)
								)
						)
				)
		).containsExactlyInAnyOrder(
				GROUP + "new: FIXED",
				GROUP + "big.size: FIXED",
				GROUP + "big.maximum_runners: FIXED",
				GROUP + "big.static_ip: FIXED"
		);
		assertThat(GITHUB.writes()).hasSize(2);
	}

	@Test
	void aRunnerStillBeingSetUpIsNotCreatedAgain() {
		has(BIG.replace("Ready", "Provisioning"));

		assertThat(run(true, Map.of("big", Desired.largerRunner())).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.writes()).isEmpty();
	}

	@Test
	void aRunnerBeingDeletedIsNeitherExtraNorReplacedYet() {
		has(BIG.replace("Ready", "Deleting"));

		assertThat(run(false, Map.of()).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(
				messages(run(true, Map.of("big", Desired.largerRunner())))
		).containsExactly(
				GROUP + "big: FAILED (GitHub is deleting it: run drifty again once it is gone)"
		);
		assertThat(GITHUB.writes()).isEmpty();
	}

	@Test
	void ofTwoRunnersOfOneNameNoneIsChanged() {
		has(BIG, BIG.replace("\"id\": 7", "\"id\": 8"));

		assertThat(
				run(
						true,
						Map.of("big", Desired.largerRunner().withSize("4-core"))
				).fixReports()
		).singleElement()
				.extracting(CheckResult.FixReport::outcome)
				.isEqualTo(CheckResult.Outcome.FAILED);
		assertThat(GITHUB.writes()).isEmpty();
	}

	@Test
	void addressesAreGivenButNeverTakenAway() {
		answers(BIG.replace("abled\": false", "abled\": true"));
		assertThat(
				messages(
						run(
								true,
								Map.of(
										"big",
										Desired.largerRunner()
												.withStaticIp(true)
								)
						)
				)
		).containsExactly(GROUP + "big.static_ip: FIXED");
		assertThat(GITHUB.writes()).containsExactly(
				"PATCH " + RUNNERS + "/7 {\"enable_static_ip\":true}"
		);

		has(BIG.replace("abled\": false", "abled\": true"));
		var check = run(
				true,
				Map.of("big", Desired.largerRunner().withStaticIp(false))
		);
		assertThat(messages(check)).containsExactly(
				GROUP + "big.static_ip: LEFT ALONE (drifty does not give up static addresses, which cannot be recovered: do it on the website)"
		);
		assertThat(GITHUB.writes()).hasSize(1);
	}

	/** The run creates the group, then the runner in it. */
	@Test
	void aRunnerGoesToAGroupOfTheSameRun() {
		groups();
		GITHUB.serve(GROUPS, GPU, 201, (old, _) -> {
			GITHUB.has(GROUPS + PAGE, "{\"runner_groups\": [" + GPU + "]}");
			return old;
		});
		has();

		assertThat(
				messages(
						run(
								true,
								Map.of("big", Desired.largerRunner()),
								Map.of("gpu", Desired.runnerGroup())
						)
				)
		).contains("org_runner_groups.gpu: FIXED");
		assertThat(GITHUB.writes()).hasSize(2)
				.last()
				.asString()
				.startsWith("POST " + RUNNERS + " ")
				.contains("\"runner_group_id\":2");
	}

	@Test
	void aRunnerWithoutItsGroupIsNotSentToAnother() {
		groups(OLD);
		has();

		assertThat(
				messages(run(true, Map.of("big", Desired.largerRunner())))
		).containsExactly(
				GROUP + "big: FAILED (nothing sent: there is no runner group gpu in acme)"
		);
		assertThat(GITHUB.writes()).isEmpty();
	}

	/** Its PATCH was refused, so all repositories may still use it. */
	@Test
	void aGroupMoreOpenThanDeclaredGetsNoRunner() {
		has();
		GITHUB.serve(GROUPS + "/2", GPU, 200, (old, _) -> old);
		GITHUB.refuse(body -> body.has("restricted_to_workflows"));

		assertThat(
				messages(
						run(
								true,
								Map.of("big", Desired.largerRunner()),
								Map.of(
										"gpu",
										Desired.runnerGroup()
												.withVisibility(
														Drifty.RunnerGroupVisibility.PRIVATE
												)
								)
						)
				)
		).contains(
				GROUP + "big: FAILED (nothing sent: the runner group gpu differs from the config, so others might use the runner)"
		);
		assertThat(GITHUB.writes()).hasSize(1);
	}

	@Test
	void anExtraGroupGoesAfterItsRunnerHasMoved() {
		has(BIG.replace("group_id\": 2", "group_id\": 3"));
		groups(GPU, OLD);

		assertThat(
				run(
						true,
						Map.of("big", Desired.largerRunner()),
						Map.of("gpu", Desired.runnerGroup())
				).fixReports()
		).hasSize(2).allMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.writes()).containsExactly(
				"PATCH " + RUNNERS + "/7 {\"runner_group_id\":2}",
				"DELETE " + GROUPS + "/3 "
		);
	}

	/** GitHub's list may not show the runner there yet. */
	@Test
	void anExtraGroupThatADeclaredRunnerNamesStays() {
		groups(GPU, OLD);
		var declared = Map.of("big", Desired.largerRunner().withGroup("old"));

		assertThat(
				messages(
						run(
								true,
								declared,
								Map.of("gpu", Desired.runnerGroup())
						)
				)
		).contains(
				"org_runner_groups.old: FAILED (not deleted, because the config puts a larger runner into it: add it to runnerGroups or give the runner another group)"
		);
		assertThat(GITHUB.writes()).containsExactly(
				"PATCH " + RUNNERS + "/7 {\"runner_group_id\":3}"
		);
	}

	/** Undeclared runners count as well. */
	@Test
	void anExtraGroupWithALargerRunnerStays() {
		groups(GPU, OLD);
		GITHUB.has(IN_OLD, "{\"runners\": [" + BIG + "]}");

		assertThat(
				messages(run(true, null, Map.of("gpu", Desired.runnerGroup())))
		).containsExactly(
				"org_runner_groups.old: FAILED (not deleted, because larger runners are in it, which need another group first: big)"
		);

		GITHUB.fail(IN_OLD, 403, "{\"message\": \"Forbidden\"}");
		assertThat(
				run(true, null, Map.of("gpu", Desired.runnerGroup()))
						.fixReports()
		).noneMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.writes()).isEmpty();
	}

	/** Check and fix say the same, so a check offers no deletion. */
	private static void assertOldStays(String reason) {
		var none = Map.<String, Drifty.RunnerGroup>of();
		var checked = run(false, null, none);
		assertThat(checked.diffs()).containsExactly(
				"org_runner_groups.old: extra (should not exist), left alone by --fix ("
						+ reason + ")"
		);
		assertThat(checked.fixPreview()).isEmpty();
		assertThat(messages(run(true, null, none))).containsExactly(
				"org_runner_groups.old: LEFT ALONE (" + reason + ")"
		);
		assertThat(GITHUB.writes()).isEmpty();
	}

	@Test
	void anExtraGroupWithSelfHostedRunnersStays() {
		groups(OLD);
		GITHUB.has(
				OWN_IN_OLD,
				"""
						{"total_count": 2, "runners": [
						  {"id": 1, "name": "mac-1", "os": "macos", "status": "online", "busy": false, "labels": []},
						  {"id": 2, "name": "mac-2", "os": "macos", "status": "offline", "busy": false, "labels": []}]}
						"""
		);

		assertOldStays(
				"self-hosted runners are in it, which need another group first: mac-1, mac-2"
		);
	}

	@Test
	void anExtraGroupWhoseRunnersCannotBeReadStays() {
		groups(OLD);
		GITHUB.fail(OWN_IN_OLD, 403, "{\"message\": \"Forbidden\"}");
		assertOldStays(
				"self-hosted runners may be in it: HTTP 403 GET /actions/runner-groups/3/runners on acme: Forbidden"
		);
	}

	@Test
	void anExtraGroupWhoseRunnersAreUnreadableStays() {
		groups(OLD);
		GITHUB.has(OWN_IN_OLD, "{\"total_count\": 1}");
		var fixed = run(true, null, Map.of());
		assertThat(messages(fixed)).singleElement()
				.asString()
				.startsWith(
						"org_runner_groups.old: LEFT ALONE (self-hosted runners may be in it: "
				);
		assertThat(GITHUB.writes()).isEmpty();
	}

	/** No request for its runners: they would not change the answer. */
	@Test
	void anExtraGroupWithAPrivateNetworkStays() {
		groups(
				OLD.replace(
						"\"inherited\"",
						"\"network_configuration_id\": \"NC1\", \"inherited\""
				)
		);

		assertOldStays(
				"no config could bring back the private network it uses; delete it in the organization's settings on GitHub"
		);
		assertThat(GITHUB.requests()).noneMatch(r -> r.contains("/runners"));
	}

	@Test
	void onlyAnExtraGroupIsAskedForItsRunners() {
		groups(GPU, OLD.replace("\"default\": false", "\"default\": true"));
		assertThat(
				run(false, null, Map.of("gpu", Desired.runnerGroup())).diffs()
		).isEmpty();
		assertThat(GITHUB.requests()).noneMatch(r -> r.contains("/runners"));
	}

	/** GitHub's answer on the Free plan, where there are no larger runners. */
	@Test
	void anExtraGroupGoesWhereThereAreNoLargerRunners() {
		groups(GPU, OLD);
		GITHUB.fail(
				IN_OLD,
				404,
				"{\"message\": \"GitHub hosted runners are not supported for this organization\"}"
		);

		assertThat(
				messages(run(true, null, Map.of("gpu", Desired.runnerGroup())))
		).containsExactly("org_runner_groups.old: FIXED");
	}

	@Test
	void aRefusedReadIsReportedAndNothingSent() {
		var declared = Map.of("big", Desired.largerRunner());
		GITHUB.fail(GROUPS + PAGE, 403, "{\"message\": \"Forbidden\"}");
		assertThat(run(false, declared).diffs()).containsExactly(
				"org_larger_runners: want=[big] unavailable: HTTP 403 GET /actions/runner-groups on acme: Forbidden"
		);
		GITHUB.fail(RUNNERS + PAGE, 404, "{\"message\": \"Not here\"}");
		assertThat(run(true, declared).diffs()).containsExactly(
				"org_larger_runners: want=[big] unavailable: HTTP 404 GET /actions/hosted-runners on acme: Not here"
		);
		assertThat(GITHUB.writes()).isEmpty();
	}

	private static CheckResult.Entry run(
			boolean fix,
			@Nullable Map<String, Drifty.LargerRunner> runners
	) {
		return run(fix, runners, null);
	}

	/** @param groups null where drifty does not manage them */
	private static CheckResult.Entry run(
			boolean fix,
			@Nullable Map<String, Drifty.LargerRunner> runners,
			@Nullable Map<String, Drifty.RunnerGroup> groups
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
						.withLargerRunners(runners)
						.withRunnerGroups(groups == null ? Map.of() : groups)
						.withManaged(
								new Drifty.OrgManaged(
										Drifty.ManageMode.ONLY,
										groups == null ? List.of(
												Drifty.OrgGroupName.ORG_LARGER_RUNNERS
										)
												: List.of(
														Drifty.OrgGroupName.ORG_LARGER_RUNNERS,
														Drifty.OrgGroupName.ORG_RUNNER_GROUPS
												)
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
