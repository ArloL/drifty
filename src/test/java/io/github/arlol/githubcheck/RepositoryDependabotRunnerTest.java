package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;
import io.github.arlol.githubcheck.testsupport.SettingsServer;

/** Dependabot's runner, through the checker. */
class RepositoryDependabotRunnerTest {

	private static final String RUNNER = "/dependabot/runner-settings";
	private static final Drifty.DependabotRunner STANDARD = new Drifty.DependabotRunner(
			Drifty.DependabotRunnerType.STANDARD,
			null,
			null
	);
	private static final Drifty.DependabotRunner LINUX = new Drifty.DependabotRunner(
			Drifty.DependabotRunnerType.LABELED,
			"linux",
			null
	);

	private static final SettingsServer GITHUB = new SettingsServer();

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(GITHUB))
			.build();

	/** An untouched private repository, as GitHub answered on 2026-12-26. */
	@BeforeEach
	void setUp() {
		GITHUB.reset();
		GITHUB.serve(RUNNER, """
				{"runner_type": "standard", "runner_labels": [],
				 "runner_group": null}
				""", 200, (_, body) -> stored((ObjectNode) body));
		wm.stubFor(any(anyUrl()).willReturn(ok()));
		visibility("private");
	}

	/** GitHub answers all three fields, whichever it was sent. */
	private static JsonNode stored(ObjectNode body) {
		if (!body.has("runner_labels")) {
			body.putArray("runner_labels");
		}
		if (!body.has("runner_group")) {
			body.putNull("runner_group");
		}
		return body;
	}

	private static void visibility(String visibility) {
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme/repos")).willReturn(
						okJson(
								"""
										[{"name": "widget", "archived": false, "visibility": "%s"}]
										"""
										.formatted(visibility)
						)
				)
		);
		String details = PatchResponse.REPOSITORY.replace(
				"\"visibility\": \"public\"",
				"\"visibility\": \"" + visibility + "\""
		);
		assertThat(details).contains("\"visibility\": \"" + visibility + "\"");
		wm.stubFor(
				get(urlPathEqualTo("/repos/acme/widget"))
						.willReturn(okJson(details))
		);
	}

	@Test
	void anUndeclaredRunnerSendsNothing() throws Exception {
		assertThat(run(true, null).status()).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
	}

	@Test
	void anUnmanagedRunnerSendsNothing() throws Exception {
		var entry = check(
				true,
				declare(LINUX).withManaged(
						new Drifty.Managed(
								Drifty.ManageMode.ONLY,
								List.of(Drifty.GroupName.ACTIONS_CACHE)
						)
				)
		);

		assertThat(entry.status()).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
	}

	@Test
	void aRunnerThatMatchesIsNoDrift() throws Exception {
		assertThat(run(true, STANDARD).status())
				.isEqualTo(CheckResult.Status.OK);
		// GitHub's documentation: "Labels are case-insensitive."
		has("[\"Linux\"]", null);
		assertThat(run(true, LINUX).status()).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.writes()).isEmpty();
	}

	@Test
	void aLabeledRunnerIsSetInOneRequestAndConverges() throws Exception {
		var own = LINUX.withRunnerGroup("Builders");
		assertThat(run(false, own).diffs()).containsExactly(
				"dependabot_runner.runner_type: want=labeled got=standard",
				"dependabot_runner.runner_label: want=linux got=null",
				"dependabot_runner.runner_group: want=Builders got=null"
		);
		assertThat(GITHUB.writes()).isEmpty();

		assertThat(reports(run(true, own))).containsExactly(
				"dependabot_runner.runner_type: FIXED",
				"dependabot_runner.runner_label: FIXED",
				"dependabot_runner.runner_group: FIXED"
		);

		assertThat(GITHUB.writes()).containsExactly(
				"PUT " + RUNNER
						+ " {\"runner_type\":\"labeled\",\"runner_labels\":[\"linux\"],\"runner_group\":\"Builders\"}"
		);
		assertThat(run(false, own).diffs()).isEmpty();
	}

	/** A group is told apart by its case: nothing says GitHub does not. */
	@Test
	void aGroupInAnotherCaseIsAnotherGroup() throws Exception {
		has("[\"linux\"]", "builders");

		assertThat(
				run(false, LINUX.withRunnerGroup("Builders")).diffs()
		).containsExactly(
				"dependabot_runner.runner_group: want=Builders got=builders"
		);
	}

	@Test
	void aGroupTheConfigDoesNotNameIsTakenOut() throws Exception {
		has("[\"linux\"]", "Builders");

		assertThat(run(false, LINUX).diffs()).containsExactly(
				"dependabot_runner.runner_group: want=null got=Builders"
		);
		assertThat(reports(run(true, LINUX)))
				.containsExactly("dependabot_runner.runner_group: FIXED");

		assertThat(GITHUB.writes()).containsExactly(
				"PUT " + RUNNER
						+ " {\"runner_type\":\"labeled\",\"runner_labels\":[\"linux\"]}"
		);
		assertThat(run(false, LINUX).diffs()).isEmpty();
	}

	/** GitHub refuses a label or a group beside {@code standard}. */
	@Test
	void backToTheStandardRunnerSendsTheTypeAlone() throws Exception {
		has("[\"linux\"]", "Builders");

		assertThat(reports(run(true, STANDARD)))
				.containsExactly("dependabot_runner.runner_type: FIXED");

		assertThat(GITHUB.writes()).containsExactly(
				"PUT " + RUNNER + " {\"runner_type\":\"standard\"}"
		);
		assertThat(run(false, STANDARD).diffs()).isEmpty();
	}

	/** GitHub takes a labeled runner only while Actions is on. */
	@Test
	void theRunnerIsWrittenAfterTheActionsPolicy() throws Exception {
		String permissions = "/actions/permissions";
		GITHUB.serve(permissions, "{\"enabled\": false}", 204, (_, body) -> {
			((ObjectNode) body).put("allowed_actions", "all");
			return body;
		});
		var desired = declare(LINUX).withActionsPermissions(
				new Drifty.RepositoryActionsPermissions(true, null, null, null)
		)
				.withManaged(
						new Drifty.Managed(
								Drifty.ManageMode.ONLY,
								List.of(
										Drifty.GroupName.DEPENDABOT_RUNNER,
										Drifty.GroupName.ACTIONS_PERMISSIONS
								)
						)
				);

		assertThat(check(true, desired).error()).isNull();

		assertThat(GITHUB.writes()).hasSize(2);
		assertThat(GITHUB.writes().getFirst())
				.startsWith("PUT " + permissions + " ");
		assertThat(GITHUB.writes().getLast()).startsWith("PUT " + RUNNER + " ");
	}

	/** By GitHub's description, what it answers while Actions is off. */
	@Test
	void aRunnerThatDoesNotTakeIsFailedWithTheReason() throws Exception {
		GITHUB.ignoreWrites();

		assertThat(reports(run(true, LINUX))).hasSize(2)
				.allSatisfy(
						report -> assertThat(report).contains(
								"FAILED (GitHub accepted the change but still reports the standard runner",
								"with GitHub Actions enabled"
						)
				);
	}

	@Test
	void anotherLabelThatDoesNotTakeIsFailed() throws Exception {
		has("[\"windows\"]", null);
		GITHUB.ignoreWrites();

		assertThat(reports(run(true, LINUX))).containsExactly(
				"dependabot_runner.runner_label: FAILED (GitHub accepted the change but did not apply it: it still reports windows)"
		);
	}

	@Test
	void aRefusedRunnerIsFailedWithGitHubsReason() throws Exception {
		GITHUB.refuse(_ -> true);

		assertThat(reports(run(true, LINUX))).hasSize(2)
				.allSatisfy(
						report -> assertThat(report).contains(
								"FAILED (HTTP 422",
								"Validation Failed"
						)
				);
		assertThat(GITHUB.writes()).hasSize(1);
	}

	@Test
	void aPublicRepositoryIsNotAskedAndCannotHaveALabeledRunner()
			throws Exception {
		visibility("public");

		assertThat(run(true, STANDARD).status())
				.isEqualTo(CheckResult.Status.OK);
		var entry = run(false, LINUX);
		assertThat(entry.diffs()).containsExactly(
				"dependabot_runner.runner_type: want=labeled unavailable: GitHub offers this on private and internal repositories only"
		);
		assertThat(entry.fixPreview()).isEmpty();
		assertThat(reports(run(true, LINUX))).singleElement()
				.asString()
				.contains("UNAVAILABLE (GitHub offers this on private");
		assertThat(GITHUB.requests()).isEmpty();
	}

	@Test
	void aFailedReadEndsTheRepositorysCheck() throws Exception {
		GITHUB.fail(RUNNER, 403, "{\"message\": \"Not for this token\"}");

		for (var runner : List.of(LINUX, STANDARD)) {
			var entry = check(true, declare(runner));
			assertThat(entry.status()).isEqualTo(CheckResult.Status.ERROR);
			assertThat(entry.error()).contains(
					"HTTP 403 for Dependabot runner of acme/widget",
					"Not for this token"
			);
		}
		assertThat(GITHUB.writes()).isEmpty();
	}

	@Test
	void anAnswerWithoutATypeIsNotTheStandardRunner() throws Exception {
		GITHUB.has(RUNNER, "{}");

		assertThat(check(false, declare(STANDARD)).groupErrors())
				.singleElement()
				.asString()
				.contains(
						"drifty cannot read GitHub's answer to GET",
						"runner_type"
				);
	}

	@Test
	void whatDriftyDoesNotKnowIsReportedAndReplaced() throws Exception {
		GITHUB.has(RUNNER, """
				{"runner_type": "larger", "runner_labels": ["linux", "x64"],
				 "runner_group": null}
				""");

		assertThat(run(false, LINUX).diffs()).containsExactly(
				"dependabot_runner.runner_type: want=labeled got=\"larger\", which drifty does not know",
				"dependabot_runner.runner_label: want=linux got=[linux, x64]"
		);
		assertThat(reports(run(true, LINUX))).containsExactly(
				"dependabot_runner.runner_type: FIXED",
				"dependabot_runner.runner_label: FIXED"
		);
		assertThat(run(false, LINUX).diffs()).isEmpty();
	}

	private static void has(String labels, String group) {
		GITHUB.has(
				RUNNER,
				"""
						{"runner_type": "labeled", "runner_labels": %s, "runner_group": %s}
						"""
						.formatted(
								labels,
								group == null ? "null" : "\"" + group + "\""
						)
		);
	}

	private static Drifty.Repository declare(Drifty.DependabotRunner runner) {
		return Desired.repository("widget")
				.withDependabotRunner(runner)
				.withManaged(
						new Drifty.Managed(
								Drifty.ManageMode.ONLY,
								List.of(Drifty.GroupName.DEPENDABOT_RUNNER)
						)
				);
	}

	private static List<String> reports(CheckResult.Entry entry) {
		return entry.fixReports()
				.stream()
				.map(CheckResult.FixReport::message)
				.toList();
	}

	/** One run over this group alone. */
	private static CheckResult.Entry run(
			boolean fix,
			Drifty.DependabotRunner runner
	) throws Exception {
		CheckResult.Entry entry = check(fix, declare(runner));
		assertThat(entry.error()).isNull();
		return entry;
	}

	private static CheckResult.Entry check(
			boolean fix,
			Drifty.Repository desired
	) throws Exception {
		var client = new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token"
		);
		List<CheckResult.Entry> entries = new RepositoryChecker(client, fix)
				.check(
						"acme",
						client.listOrgRepos("acme").orElseThrow(),
						List.of(desired)
				);
		assertThat(entries).hasSize(1);
		return entries.getFirst();
	}

}
