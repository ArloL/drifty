package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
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
import com.github.tomakehurst.wiremock.stubbing.Scenario;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

class OrgCopilotContentExclusionTest {

	private static final String PATH = "/orgs/acme/copilot/content_exclusion";
	private static final String GROUP = "org_copilot_content_exclusion.";
	private static final Map<String, List<String>> WANTED = Map
			.of("widget", List.of("/secrets/**", "/keys.txt"));

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options())
			.build();

	@BeforeEach
	void setUp() {
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme"))
						.willReturn(okJson("{\"login\": \"acme\"}"))
		);
		has("{}");
	}

	private static void has(String rules) {
		wm.stubFor(get(urlPathEqualTo(PATH)).willReturn(okJson(rules)));
	}

	/** What GitHub has until the write and after it. */
	private static void has(String before, String after) {
		wm.stubFor(
				get(urlPathEqualTo(PATH)).inScenario("write")
						.whenScenarioStateIs(Scenario.STARTED)
						.willReturn(okJson(before))
		);
		wm.stubFor(
				get(urlPathEqualTo(PATH)).inScenario("write")
						.whenScenarioStateIs("written")
						.willReturn(okJson(after))
		);
		wm.stubFor(
				put(urlPathEqualTo(PATH)).inScenario("write")
						.willReturn(okJson("{\"message\": \"Success\"}"))
						.willSetStateTo("written")
		);
	}

	/**
	 * What GitHub has for the check, and then for the read before the write.
	 */
	private static void changes(String checked, String beforeWrite) {
		wm.stubFor(
				get(urlPathEqualTo(PATH)).inScenario("change")
						.whenScenarioStateIs(Scenario.STARTED)
						.willReturn(okJson(checked))
						.willSetStateTo("changed")
		);
		wm.stubFor(
				get(urlPathEqualTo(PATH)).inScenario("change")
						.whenScenarioStateIs("changed")
						.willReturn(okJson(beforeWrite))
		);
	}

	private static void nothingWasSent() {
		wm.verify(0, putRequestedFor(urlPathEqualTo(PATH)));
	}

	@Test
	void undeclaredSendsNothing() {
		assertThat(run(true, null, true).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(wm.getAllServeEvents()).hasSize(1);
	}

	@Test
	void theOrderOfThePathsDoesNotCount() {
		has("{\"widget\": [\"/keys.txt\", \"/secrets/**\"]}");

		assertThat(run(false, WANTED, false).diffs()).isEmpty();
	}

	/** GitHub shows no comments, so nobody can say whether any would go. */
	@Test
	void nothingIsWrittenWithoutThePermissionToLoseWhatGitHubHides() {
		CheckResult.Entry checked = run(false, WANTED, false);

		assertThat(checked.diffs()).containsExactly(
				GROUP + "widget: missing [/keys.txt, /secrets/**] (left alone by --fix: GitHub would delete comments and repeated entries, and rules with conditions if its answer leaves them out, which would show their files to Copilot: look at the rules on the website, then declare allowOverwrite = true)"
		);
		assertThat(checked.fixPreview()).isEmpty();
		assertThat(failures(run(true, WANTED, false))).singleElement()
				.asString()
				.contains(": LEFT ALONE (");
		nothingWasSent();
	}

	/** Dropping one would show its files to Copilot. */
	@Test
	void aFixAddsAndKeepsWhatTheConfigDoesNotName() {
		has(
				"{\"other\": [\"/a\"], \"widget\": [\"/keys.txt\", \"/b\"]}",
				"{\"other\": [\"/a\"], \"widget\": [\"/keys.txt\", \"/b\", \"/secrets/**\"]}"
		);

		assertThat(run(false, WANTED, true).diffs()).containsExactlyInAnyOrder(
				GROUP + "widget missing: [/secrets/**]",
				GROUP + "widget: not declared: [/b]",
				GROUP + "other: not declared: [/a]"
		);
		CheckResult.Entry fixed = run(true, WANTED, true);

		assertThat(fixed.fixReports()).filteredOn(CheckResult.FixReport::fixed)
				.singleElement()
				.extracting(CheckResult.FixReport::message)
				.asString()
				.contains(
						"any comments and repeated entries in the rules are gone, and any rules with conditions that GitHub's answer left out: Copilot now sees their files"
				);
		assertThat(failures(fixed)).hasSize(2)
				.allMatch(message -> message.contains("on the website"));
		wm.verify(
				1,
				putRequestedFor(urlPathEqualTo(PATH)).withRequestBody(
						equalToJson(
								"{\"other\": [\"/a\"], \"widget\": [\"/keys.txt\", \"/b\", \"/secrets/**\"]}"
						)
				)
		);
	}

	@Test
	void aRuleSomebodyAddedSinceTheCheckIsKept() {
		changes(
				"{\"old\": [\"/o\"]}",
				"{\"widget\": [\"/keys.txt\"], \"new\": [\"/n\"]}"
		);
		wm.stubFor(
				put(urlPathEqualTo(PATH))
						.willReturn(okJson("{\"message\": \"Success\"}"))
		);

		run(true, WANTED, true);

		wm.verify(
				1,
				putRequestedFor(urlPathEqualTo(PATH)).withRequestBody(
						equalToJson(
								"{\"widget\": [\"/keys.txt\", \"/secrets/**\"], \"new\": [\"/n\"]}"
						)
				)
		);
	}

	@Test
	void aRepositoryNameMatchesInAnyCase() {
		has("{\"Widget\": [\"/keys.txt\", \"/secrets/**\"]}");

		assertThat(run(false, WANTED, false).diffs()).isEmpty();
	}

	/** Of two entries GitHub might keep only the last. */
	@Test
	void aFixAddsToTheNameAsGitHubSpellsIt() {
		String after = "{\"Widget\": [\"/keys.txt\", \"/secrets/**\"]}";
		has("{\"Widget\": [\"/keys.txt\"]}", after);

		assertThat(failures(run(true, WANTED, true))).isEmpty();
		wm.verify(
				1,
				putRequestedFor(urlPathEqualTo(PATH))
						.withRequestBody(equalToJson(after))
		);
	}

	/** Another host may tell the two apart, so nobody can say. */
	@ParameterizedTest
	@ValueSource(
			strings = { "https://git.example.com/acme/%s.git",
					"git@git.example.com:*/%s" }
	)
	void anAddressInAnotherCaseStopsTheFix(String address) {
		String declared = address.formatted("widget");
		String has = address.formatted("Widget");
		has("{\"%s\": [\"/b\"]}".formatted(has));

		CheckResult.Entry entry = run(
				true,
				Map.of(declared, List.of("/a")),
				true
		);

		String reason = "GitHub has " + has + ", which differs from " + declared
				+ " only in case and may be the same: declare it as GitHub has it";
		assertThat(entry.diffs()).containsExactlyInAnyOrder(
				GROUP + declared + ": missing [/a] (not written by --fix: "
						+ reason + ")",
				GROUP + has + ": not declared: [/b]"
		);
		assertThat(failures(entry)).containsExactlyInAnyOrder(
				GROUP + declared + ": FAILED (" + reason + ")",
				GROUP + has
						+ ": LEFT ALONE (drifty shows no excluded file to Copilot: remove the rule on the website, or declare it)"
		);
		nothingWasSent();
	}

	@Test
	void namesOnGitHubThatDifferOnlyInCaseStopTheFix() {
		String twins = "{\"widget\": [\"/keys.txt\"], \"Widget\": [\"/b\"]}";
		has(twins);

		assertThat(failures(run(true, WANTED, true))).anyMatch(
				message -> message
						.contains("Widget, widget, which differ only in case")
		);
		nothingWasSent();

		changes("{}", twins);

		assertThat(failures(run(true, WANTED, true))).isNotEmpty();
		nothingWasSent();
	}

	/** What the config has wrong counts before what GitHub has. */
	@Test
	void anAddressInAnotherCaseIsAFailureBesideNamesThatDifferOnlyInCase() {
		String address = "https://git.example.com/acme/%s.git";
		has("""
				{"widget": ["/a"], "Widget": ["/b"], "%s": ["/c"]}
				""".formatted(address.formatted("Tool")));

		assertThat(
				failures(
						run(
								true,
								Map.of(
										address.formatted("tool"),
										List.of("/c")
								),
								true
						)
				)
		).filteredOn(message -> message.contains("FAILED"))
				.singleElement()
				.asString()
				.contains("/tool.git: FAILED (GitHub has ");
		nothingWasSent();
	}

	@Test
	void extrasAloneAreNotWritten() {
		has("{\"widget\": [\"/keys.txt\"]}");

		assertThat(run(false, Map.of(), true).fixPreview()).isEmpty();
		assertThat(failures(run(true, Map.of(), true))).hasSize(1);
		nothingWasSent();
	}

	@ParameterizedTest
	@ValueSource(
			strings = {
					// What was wanted is not there.
					"{\"other\": [\"/a\"]}",
					// What was there is gone.
					"{\"widget\": [\"/keys.txt\", \"/secrets/**\"]}" }
	)
	void aResultThatLacksARuleFails(String after) {
		has("{\"other\": [\"/a\"]}", after);

		assertThat(failures(run(true, WANTED, true))).anyMatch(
				message -> message
						.contains("GitHub accepted the change but now lacks")
		);
	}

	/** The PUT takes such rules, so there may be some. */
	@ParameterizedTest
	@ValueSource(
			strings = { "{\"other\": [{\"ifNoneMatch\": [\"/a\"]}]}",
					"{\"other\": null}" }
	)
	void aRuleInAnUnknownFormStopsTheFix(String rules) {
		has(rules);

		CheckResult.Entry entry = run(true, WANTED, true);

		assertThat(entry.diffs()).contains(
				GROUP + "other: has a rule in a form drifty does not know"
		);
		assertThat(failures(entry)).hasSize(2);
		nothingWasSent();
	}

	/** Read as "no rules", it would have a fix delete all there are. */
	@ParameterizedTest
	@ValueSource(
			strings = { "[]", "[{\"other\": [\"/a\"]}]", "null", "\"none\"" }
	)
	void anAnswerThatIsNoObjectIsNeverWrittenOver(String answer) {
		has(answer);

		CheckResult.Entry entry = run(true, WANTED, true);

		assertThat(entry.status()).isEqualTo(CheckResult.Status.ERROR);
		assertThat(entry.groupErrors()).singleElement()
				.asString()
				.startsWith(
						"org_copilot_content_exclusion: ERROR (drifty cannot read GitHub's answer to GET /orgs/acme/copilot/content_exclusion: "
				);
		nothingWasSent();
	}

	@ParameterizedTest
	@ValueSource(strings = { "[]", "null", "{\"other\": null}" })
	void anUnreadableAnswerRightBeforeTheWriteStopsTheFix(String answer) {
		changes("{}", answer);

		assertThat(failures(run(true, WANTED, true))).isNotEmpty();
		nothingWasSent();
	}

	@Test
	void aRefusedWriteFailsWithGitHubsReason() {
		wm.stubFor(
				put(urlPathEqualTo(PATH)).willReturn(
						aResponse().withStatus(422)
								.withBody("{\"message\": \"Bad path\"}")
				)
		);

		assertThat(failures(run(true, WANTED, true))).singleElement()
				.asString()
				.contains("HTTP 422", "Bad path");
	}

	@ParameterizedTest
	@ValueSource(ints = { 403, 404 })
	void aRefusedReadIsReportedOnTheSettingAlone(int status) {
		wm.stubFor(
				get(urlPathEqualTo(PATH)).willReturn(
						aResponse().withStatus(status)
								.withBody("{\"message\": \"Not for you\"}")
				)
		);

		assertThat(
				run(false, Map.of("widget", List.of("/a")), true).diffs()
		).containsExactly(
				GROUP + "rules: want={widget=[/a]} unavailable: HTTP " + status
						+ " GET /copilot/content_exclusion on acme: Not for you"
		);
		assertThat(failures(run(true, WANTED, true))).hasSize(1);
		nothingWasSent();
	}

	private static CheckResult.Entry run(
			boolean fix,
			@Nullable Map<String, List<String>> rules,
			boolean allowOverwrite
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
						.withCopilotContentExclusion(
								new Drifty.CopilotContentExclusion(
										rules,
										allowOverwrite
								)
						)
						.withManaged(
								new Drifty.OrgManaged(
										Drifty.ManageMode.ONLY,
										List.of(
												Drifty.OrgGroupName.ORG_COPILOT_CONTENT_EXCLUSION
										)
								)
						),
				List.of()
		);
		assertThat(entry.error()).isNull();
		return entry;
	}

	private static List<String> failures(CheckResult.Entry entry) {
		return entry.fixReports()
				.stream()
				.filter(report -> !report.fixed())
				.map(CheckResult.FixReport::message)
				.toList();
	}

}
