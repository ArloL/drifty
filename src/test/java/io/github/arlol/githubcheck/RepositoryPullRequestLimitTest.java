package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.function.UnaryOperator;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;
import io.github.arlol.githubcheck.testsupport.SettingsServer;

/** The limit on outsiders' open pull requests, through the checker. */
class RepositoryPullRequestLimitTest {

	private static final String CAP = "/interaction-limits/pulls/creation-cap";
	private static final String BYPASS = "/interaction-limits/pulls/bypass-list";
	private static final String GROUP = "pull_request_limit.";

	private static final SettingsServer GITHUB = new SettingsServer();

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(GITHUB))
			.build();

	/** GitHub's answers for a repository nobody has configured. */
	@BeforeEach
	void setUp() {
		GITHUB.reset();
		GITHUB.serve(CAP, """
				{"enabled": false, "max_open_pull_requests": 1,
				 "include_drafts": false}
				""", 200, (cap, body) -> {
			ObjectNode patched = cap.deepCopy();
			return patched.setAll((ObjectNode) body);
		});
		GITHUB.serve(BYPASS, "[]", 204, RepositoryPullRequestLimitTest::adding);
		wm.stubFor(any(anyUrl()).willReturn(ok()));
		wm.stubFor(get(urlPathEqualTo("/orgs/acme/repos")).willReturn(okJson("""
				[{"name": "widget", "archived": false, "visibility": "public"}]
				""")));
		stubVisibility("public");
	}

	private static void stubVisibility(String visibility) {
		wm.stubFor(
				get(urlPathEqualTo("/repos/acme/widget"))
						.willReturn(
								okJson(
										PatchResponse.REPOSITORY.replace(
												"\"visibility\": \"public\"",
												"\"visibility\": \""
														+ visibility + "\""
										)
								)
						)
		);
	}

	private static JsonNode adding(JsonNode list, JsonNode body) {
		ArrayNode added = list.deepCopy();
		body.path("users")
				.forEach(user -> added.addObject().set("login", user));
		return added;
	}

	@Test
	void anUndeclaredLimitSendsNothing() throws Exception {
		GITHUB.fail(CAP, 403, "{}");
		GITHUB.fail(BYPASS, 403, "{}");

		assertThat(run(true, l -> l).status()).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
	}

	@Test
	void whatMatchesIsNoDriftAndCostsOnlyItsOwnRequest() throws Exception {
		GITHUB.has(CAP, """
				{"enabled": true, "max_open_pull_requests": 5,
				 "include_drafts": true}
				""");
		GITHUB.has(BYPASS, "[{\"login\": \"Octocat\"}]");

		assertThat(run(true, l -> limit(l, 5)).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).containsExactly("GET " + CAP);

		assertThat(run(true, l -> exempt(l, "octocat")).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests())
				.containsExactly("GET " + CAP, "GET " + BYPASS);
	}

	@Test
	void aFixSetsTheLimitAndConverges() throws Exception {
		assertThat(run(false, l -> limit(l, 5)).diffs()).containsExactly(
				GROUP + "enabled: want=true got=false",
				GROUP + "max_open_pull_requests: want=5 got=1"
		);

		assertThat(reports(run(true, l -> limit(l, 5)))).containsExactly(
				GROUP + "enabled: FIXED",
				GROUP + "max_open_pull_requests: FIXED"
		);

		assertThat(GITHUB.writes()).containsExactly(
				"PATCH " + CAP
						+ " {\"enabled\":true,\"max_open_pull_requests\":5,\"include_drafts\":false}"
		);
		assertThat(run(false, l -> limit(l, 5)).diffs()).isEmpty();
	}

	/** What the config leaves unset goes back as GitHub has it. */
	@Test
	void aFixKeepsWhatIsNotDeclared() throws Exception {
		GITHUB.has(CAP, """
				{"enabled": true, "max_open_pull_requests": 7,
				 "include_drafts": false}
				""");

		run(true, l -> l.withIncludeDrafts(true));

		assertThat(GITHUB.writes()).containsExactly(
				"PATCH " + CAP
						+ " {\"enabled\":true,\"max_open_pull_requests\":7,\"include_drafts\":true}"
		);
	}

	@Test
	void draftsGoOnCountingWhereTheConfigDoesNotSay() throws Exception {
		GITHUB.has(CAP, """
				{"enabled": true, "max_open_pull_requests": 7,
				 "include_drafts": true}
				""");

		run(true, l -> l.withMaxOpenPullRequests(5L));

		assertThat(GITHUB.writes()).containsExactly(
				"PATCH " + CAP
						+ " {\"enabled\":true,\"max_open_pull_requests\":5,\"include_drafts\":true}"
		);
	}

	/** The other way round, octocat would meet the limit in between. */
	@Test
	void theExemptionsAreWrittenBeforeTheLimit() throws Exception {
		run(true, l -> exempt(limit(l, 5), "octocat"));

		assertThat(GITHUB.writes()).containsExactly(
				"PUT " + BYPASS + " {\"users\":[\"octocat\"]}",
				"PATCH " + CAP
						+ " {\"enabled\":true,\"max_open_pull_requests\":5,\"include_drafts\":false}"
		);
	}

	/** GitHub states a number for it all the same. */
	@Test
	void aLimitThatIsOffIsNotComparedFurther() throws Exception {
		assertThat(run(true, l -> limit(l, 5).withEnabled(false)).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.writes()).isEmpty();
	}

	/** {@code enabled} on its own would allow one pull request. */
	@Test
	void aRefusedLimitIsNotTakenApart() throws Exception {
		GITHUB.refuse(body -> body.path("max_open_pull_requests").asInt() == 5);

		assertThat(reports(run(true, l -> limit(l, 5)))).hasSize(2)
				.allMatch(report -> report.contains("FAILED (HTTP 422"));
		assertThat(GITHUB.writes()).hasSize(1);
	}

	@Test
	void aWriteGitHubIgnoresIsNotFixed() throws Exception {
		GITHUB.ignoreWrites();

		assertThat(reports(run(true, l -> exempt(limit(l, 5), "hubot"))))
				.hasSize(3)
				.allMatch(report -> report.contains("did not apply it"));
	}

	@Test
	void theMissingAreExemptedAndTheOthersOnlyReported() throws Exception {
		GITHUB.has(BYPASS, "[{\"login\": \"Stray\"}, {\"login\": \"Hubot\"}]");
		UnaryOperator<Drifty.PullRequestLimit> declare = l -> exempt(
				l,
				"hubot",
				"octocat",
				"monalisa"
		);

		CheckResult.Entry entry = run(false, declare);
		assertThat(entry.diffs()).containsExactlyInAnyOrder(
				GROUP + "bypass_users.octocat: missing",
				GROUP + "bypass_users.monalisa: missing",
				GROUP + "bypass_users.Stray: extra (should not exist)"
		);
		assertThat(entry.fixPreview()).containsExactly("pull_request_limit");

		String left = GROUP
				+ "bypass_users.Stray: LEFT ALONE (drifty does not take away an exemption: the limit would then stop this user)";
		assertThat(reports(run(true, declare))).containsExactlyInAnyOrder(
				GROUP + "bypass_users.octocat: FIXED",
				GROUP + "bypass_users.monalisa: FIXED",
				left
		);
		assertThat(GITHUB.writes()).containsExactly(
				"PUT " + BYPASS + " {\"users\":[\"octocat\",\"monalisa\"]}"
		);

		CheckResult.Entry again = run(true, declare);
		assertThat(reports(again)).containsExactly(left);
		assertThat(GITHUB.writes()).hasSize(1);
		assertThat(run(false, declare).fixPreview()).isEmpty();
	}

	/** Declared empty, the list is compared, and everybody on it is extra. */
	@Test
	void anEmptyListTakesNobodyOff() throws Exception {
		GITHUB.has(BYPASS, "[{\"login\": \"stray\"}]");

		assertThat(reports(run(true, l -> exempt(l)))).singleElement()
				.satisfies(
						report -> assertThat(report).startsWith(
								GROUP + "bypass_users.stray: LEFT ALONE"
						)
				);
		assertThat(GITHUB.writes()).isEmpty();
	}

	@Test
	void aLoginGitHubRefusesDoesNotCostTheOthers() throws Exception {
		GITHUB.refuse(body -> body.toString().contains("nobody"));

		assertThat(
				reports(run(true, l -> exempt(l, "nobody", "octocat")))
		).satisfiesExactlyInAnyOrder(
				report -> assertThat(report)
						.isEqualTo(GROUP + "bypass_users.octocat: FIXED"),
				report -> assertThat(report).startsWith(
						GROUP + "bypass_users.nobody: FAILED (HTTP 422 exempting nobody"
				)
		);
	}

	/** GitHub documents the PUT as adding, which nobody has tried here. */
	@Test
	void aWriteThatTakesOthersOffIsReported() throws Exception {
		GITHUB.serve(
				BYPASS,
				"[{\"login\": \"stray\"}]",
				204,
				(_, body) -> adding(JsonNodeFactory.instance.arrayNode(), body)
		);

		assertThat(reports(run(true, l -> exempt(l, "octocat")))).anySatisfy(
				report -> assertThat(report).contains(
						"bypass_users.octocat: FAILED",
						"GitHub took others off the list while adding: stray"
				)
		);
	}

	@ParameterizedTest
	@ValueSource(strings = { "private", "internal" })
	void aRepositoryThatIsNotPublicIsNotAsked(String visibility)
			throws Exception {
		stubVisibility(visibility);
		String reason = " unavailable: GitHub limits pull requests in public repositories only";

		CheckResult.Entry entry = run(
				true,
				l -> exempt(limit(l, 5), "octocat")
		);

		assertThat(reports(entry)).hasSize(3)
				.allMatch(report -> report.contains("UNAVAILABLE"));
		assertThat(run(false, l -> exempt(limit(l, 5), "octocat")).diffs())
				.containsExactly(
						GROUP + "enabled: want=true" + reason,
						GROUP + "max_open_pull_requests: want=5" + reason,
						GROUP + "bypass_users: want=[octocat]" + reason
				);
		assertThat(run(false, l -> l.withEnabled(false)).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
	}

	/** Administration read, which the other settings do with, is too little. */
	@ParameterizedTest
	@ValueSource(strings = { CAP, BYPASS })
	void aTokenThatMayOnlyReadIsToldWhatItLacks(String path) throws Exception {
		GITHUB.fail(
				path,
				403,
				"{\"message\": \"Must have admin rights to Repository.\"}"
		);
		Drifty.Repository widget = Desired.repository("widget");

		RefusedRead.staysOnItsSetting(
				wm,
				Drifty.GroupName.PULL_REQUEST_LIMIT,
				widget.withPullRequestLimit(
						exempt(limit(widget.pullRequestLimit, 5), "octocat")
				),
				"pull_request_limit.max_open_pull_requests",
				"HTTP 403 for pull request limit of acme/widget",
				"Administration, write",
				"Must have admin rights"
		);
		assertThat(GITHUB.writes()).isEmpty();
	}

	@Test
	void anAnswerWithoutTheLimitIsAnError() throws Exception {
		GITHUB.fail(CAP, 200, "{}");

		assertThat(check(false, l -> limit(l, 5)).groupErrors()).singleElement()
				.asString()
				.contains(
						"drifty cannot read GitHub's answer to GET",
						"enabled"
				);
	}

	private static Drifty.PullRequestLimit limit(
			Drifty.PullRequestLimit limit,
			long max
	) {
		return limit.withEnabled(true).withMaxOpenPullRequests(max);
	}

	private static Drifty.PullRequestLimit exempt(
			Drifty.PullRequestLimit limit,
			String... logins
	) {
		return limit.withBypassUsers(List.of(logins));
	}

	private static List<String> reports(CheckResult.Entry entry) {
		return entry.fixReports()
				.stream()
				.map(CheckResult.FixReport::message)
				.toList();
	}

	private static CheckResult.Entry run(
			boolean fix,
			UnaryOperator<Drifty.PullRequestLimit> declare
	) throws Exception {
		CheckResult.Entry entry = check(fix, declare);
		assertThat(entry.error()).isNull();
		return entry;
	}

	private static CheckResult.Entry check(
			boolean fix,
			UnaryOperator<Drifty.PullRequestLimit> declare
	) throws Exception {
		var client = new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token"
		);
		Drifty.Repository widget = Desired.repository("widget");
		return new RepositoryChecker(client, fix).check(
				"acme",
				client.listOrgRepos("acme").orElseThrow(),
				List.of(
						widget.withPullRequestLimit(
								declare.apply(widget.pullRequestLimit)
						)
								.withManaged(
										new Drifty.Managed(
												Drifty.ManageMode.ONLY,
												List.of(
														Drifty.GroupName.PULL_REQUEST_LIMIT
												)
										)
								)
				)
		).getFirst();
	}

}
