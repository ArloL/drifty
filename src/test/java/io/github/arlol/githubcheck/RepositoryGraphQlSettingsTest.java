package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.UncheckedIOException;
import java.util.List;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.drift.ManagedGroups;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.GraphQlSettingsServer;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;

/**
 * The settings only GraphQL can write, through the whole checker. GitHub
 * answers a refused mutation with a 200, so a status says nothing here.
 */
class RepositoryGraphQlSettingsTest {

	private static final GraphQlSettingsServer GITHUB = new GraphQlSettingsServer();

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(GITHUB))
			.build();

	/**
	 * @param alias the section of the query
	 * @param field GitHub's name for it
	 * @param drift what a check reports against a repository nobody has
	 *              configured
	 * @param sent  the declared value, as JSON
	 * @param unset what GitHub has until then
	 */
	private record Case(
			Drifty.GroupName group,
			String alias,
			String field,
			UnaryOperator<Drifty.Repository> declare,
			String drift,
			String sent,
			String unset
	) {

		@Override
		public String toString() {
			return group.toString();
		}

	}

	private static final Case ISSUES = new Case(
			Drifty.GroupName.ISSUE_CREATION_POLICY,
			"ic",
			"issueCreationPolicy",
			widget -> widget.withIssueCreationPolicy(
					Drifty.IssueCreationPolicy.COLLABORATORS_ONLY
			),
			"issue_creation_policy: want=collaborators_only got=all",
			"\"COLLABORATORS_ONLY\"",
			"all"
	);

	private static final Case SPONSORS = new Case(
			Drifty.GroupName.SPONSORSHIPS,
			"sp",
			"hasSponsorshipsEnabled",
			widget -> widget.withHasSponsorships(true),
			"sponsorships: want=true got=false",
			"true",
			"false"
	);

	static Stream<Case> settings() {
		return Stream.of(ISSUES, SPONSORS);
	}

	@BeforeEach
	void setUp() {
		GITHUB.reset();
		wm.stubFor(any(anyUrl()).willReturn(ok()));
		wm.stubFor(get(urlPathEqualTo("/orgs/acme/repos")).willReturn(okJson("""
				[{"name": "widget", "archived": false, "visibility": "public"}]
				""")));
		wm.stubFor(
				get(urlPathEqualTo("/repos/acme/widget"))
						.willReturn(okJson(PatchResponse.REPOSITORY))
		);
	}

	@Test
	void undeclaredSettingsAreNotAskedFor() throws Exception {
		assertThat(
				run(
						true,
						widget -> widget.withManaged(
								only(ISSUES.group(), SPONSORS.group())
						)
				).status()
		).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.queries()).isEmpty();

		run(
				true,
				widget -> widget.withManaged(only(Drifty.GroupName.RULESETS))
		);

		assertThat(GITHUB.queries()).singleElement()
				.satisfies(
						query -> settings().forEach(
								setting -> assertThat(query)
										.doesNotContain(setting.field())
						)
				);
		assertThat(GITHUB.mutations()).isEmpty();
	}

	@ParameterizedTest
	@MethodSource("settings")
	void aDeclaredSettingJoinsTheQueryThatIsSentAnyway(Case setting)
			throws Exception {
		run(
				false,
				widget -> setting.declare()
						.apply(widget)
						.withManaged(
								only(Drifty.GroupName.RULESETS, setting.group())
						)
		);

		assertThat(GITHUB.queries()).singleElement()
				.satisfies(
						query -> assertThat(query)
								.contains("rulesets", setting.field())
				);
	}

	@ParameterizedTest
	@MethodSource("settings")
	void aSettingLeftOutThroughManagedIsNeitherReadNorCompared(Case setting)
			throws Exception {
		CheckResult.Entry entry = run(
				true,
				widget -> setting.declare()
						.apply(widget)
						.withManaged(only(Drifty.GroupName.RULESETS))
		);

		assertThat(entry.status()).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.queries()).singleElement()
				.satisfies(
						query -> assertThat(query)
								.doesNotContain(setting.field())
				);
	}

	/** GitHub takes no write to it, and nothing else is compared either. */
	@ParameterizedTest
	@MethodSource("settings")
	void aRepositoryToBeArchivedIsNotAsked(Case setting) throws Exception {
		run(true, widget -> setting.declare().apply(widget).withArchived(true));

		assertThat(GITHUB.queries()).isEmpty();
		assertThat(GITHUB.mutations()).isEmpty();
	}

	@ParameterizedTest
	@MethodSource("settings")
	void aSettingThatMatchesIsNoDrift(Case setting) throws Exception {
		GITHUB.has(setting.field(), setting.sent());

		assertThat(run(true, alone(setting)).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.queries()).singleElement()
				.satisfies(
						query -> assertThat(query).contains(setting.field())
								.doesNotContain("rulesets")
				);
		assertThat(GITHUB.mutations()).isEmpty();
	}

	@ParameterizedTest
	@MethodSource("settings")
	void aCheckReportsDriftAndWritesNothing(Case setting) throws Exception {
		CheckResult.Entry entry = run(false, alone(setting));

		assertThat(entry.diffs()).containsExactly(setting.drift());
		assertThat(entry.fixPreview())
				.containsExactly(setting.group().toString());
		assertThat(GITHUB.mutations()).isEmpty();
	}

	/** Any other field in the input would be changed along with it. */
	@ParameterizedTest
	@MethodSource("settings")
	void aFixSendsTheOneFieldAndConverges(Case setting) throws Exception {
		CheckResult.Entry fixed = run(true, alone(setting));

		assertThat(fixed.fixReports()).singleElement()
				.matches(CheckResult.FixReport::fixed);
		assertThat(GITHUB.mutations()).singleElement()
				.satisfies(
						input -> assertThat(input.properties()).hasSize(2)
								.anySatisfy(id -> {
									assertThat(id.getKey())
											.isEqualTo("repositoryId");
									assertThat(id.getValue().asText())
											.isEqualTo("R_1");
								})
								.anySatisfy(field -> {
									assertThat(field.getKey())
											.isEqualTo(setting.field());
									assertThat(field.getValue().toString())
											.isEqualTo(setting.sent());
								})
				);
		assertThat(run(true, alone(setting)).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.mutations()).hasSize(1);
	}

	/** Every one of these but the 502 is a 200. None is sent again. */
	@ParameterizedTest
	@MethodSource("settings")
	void aMutationGitHubRefusesIsNotFixed(Case setting) throws Exception {
		String applied = "{\"updateRepository\": {\"repository\": {\"%s\": %s}}}"
				.formatted(setting.field(), setting.sent());
		record Refusal(
				int status,
				String body,
				String reason
		) {
		}
		for (Refusal refusal : List.of(
				new Refusal(
						200,
						"""
								{"data": {"updateRepository": null},
								 "errors": [{"type": "FORBIDDEN", "path": ["updateRepository"],
								   "message": "Resource not accessible by personal access token"}]}
								""",
						"Resource not accessible by personal access token"
				),
				new Refusal(
						200,
						"""
								{"errors": [{"message": "First reason"}, {"message": "Second reason"}]}
								""",
						"First reason; Second reason"
				),
				new Refusal(
						200,
						"{\"data\": " + applied
								+ ", \"errors\": [{\"message\": \"Partly\"}]}",
						"Partly"
				),
				new Refusal(
						200,
						"{\"data\": {\"updateRepository\": {\"repository\": null}}}",
						"lacks " + setting.field()
				),
				new Refusal(200, "{}", "lacks " + setting.field()),
				new Refusal(502, "Bad Gateway", "HTTP 502")
		)) {
			GITHUB.reset();
			GITHUB.answerMutations(refusal.status(), refusal.body());

			assertThat(run(true, alone(setting)).fixReports()).singleElement()
					.satisfies(
							report -> assertThat(report.message()).contains(
									"FAILED",
									setting.field() + " of acme/widget",
									refusal.reason()
							)
					);
			assertThat(GITHUB.mutations()).hasSize(1);
		}
	}

	@ParameterizedTest
	@MethodSource("settings")
	void aMutationGitHubIgnoresIsNotFixed(Case setting) throws Exception {
		GITHUB.ignoreMutations();

		assertThat(run(true, alone(setting)).fixReports()).singleElement()
				.satisfies(
						report -> assertThat(report.message()).contains(
								"FAILED",
								"it still reports " + setting.unset()
						)
				);
	}

	@ParameterizedTest
	@MethodSource("settings")
	void aTokenThatMayNotReadItCostsItAlone(Case setting) throws Exception {
		GITHUB.answerQueries(answer -> forbidden(setting, answer));

		RefusedRead.staysOnItsSetting(
				wm,
				setting.group(),
				setting.declare().apply(Desired.repository("widget")),
				setting.group().toString(),
				"Cannot read " + setting.field(),
				"Resource not accessible by personal access token"
		);
		assertThat(GITHUB.mutations()).isEmpty();
	}

	@ParameterizedTest
	@MethodSource("settings")
	void aSettingGitHubDoesNotFindCostsItAlone(Case setting) throws Exception {
		GITHUB.answerQueries(answer -> failed("NOT_FOUND", setting, answer));

		RefusedRead.staysOnItsSetting(
				wm,
				setting.group(),
				setting.declare().apply(Desired.repository("widget")),
				setting.group().toString(),
				"Cannot read " + setting.field()
		);
		assertThat(GITHUB.mutations()).isEmpty();
	}

	/** One that names no field may stand for the whole query. */
	@ParameterizedTest
	@MethodSource("settings")
	void anErrorThatNamesNoFieldIsNoRefusalOfTheSetting(Case setting)
			throws Exception {
		GITHUB.answerQueries(
				_ -> """
						{"data": null, "errors": [{"type": "INSUFFICIENT_SCOPES",
						  "message": "Your token has not been granted the required scopes"}]}
						"""
		);

		CheckResult.Entry entry = check(true, alone(setting));

		assertThat(entry.status()).isEqualTo(CheckResult.Status.ERROR);
		assertThat(entry.error()).contains(
				"Cannot read " + setting.field(),
				"has not been granted the required scopes"
		);
		assertThat(GITHUB.mutations()).isEmpty();
	}

	@ParameterizedTest
	@MethodSource("settings")
	void aFailedReadIsAnErrorAndNothingIsWritten(Case setting)
			throws Exception {
		GITHUB.answerQueries(
				_ -> failed("RESOURCE_LIMITS_EXCEEDED", setting, "{}")
		);
		CheckResult.Entry limited = check(true, alone(setting));
		assertThat(limited.status()).isEqualTo(CheckResult.Status.ERROR);
		assertThat(limited.error())
				.startsWith("Cannot read " + setting.field() + ": ");

		for (String answer : List.of(
				"{\"data\": {\"%s\": {\"id\": \"R_1\", \"%s\": null}}}"
						.formatted(setting.alias(), setting.field()),
				"{\"data\": {\"%s\": null}}".formatted(setting.alias()),
				"{}"
		)) {
			GITHUB.answerQueries(_ -> answer);

			CheckResult.Entry entry = check(true, alone(setting));

			assertThat(entry.status()).isEqualTo(CheckResult.Status.ERROR);
			assertThat(entry.groupErrors()).singleElement()
					.asString()
					.startsWith(
							setting.group() + ": ERROR (Cannot read "
									+ setting.field() + ": "
					);
		}
		assertThat(GITHUB.mutations()).isEmpty();
	}

	/** Nor are the workflow files, whose null an error elsewhere can cause. */
	@ParameterizedTest
	@MethodSource("settings")
	void theOtherGroupsAreReadWhereTheSettingIsForbidden(Case setting)
			throws Exception {
		stubASwitchedOffWorkflow();
		GITHUB.answerQueries(answer -> forbidden(setting, answer));

		assertThat(exportFailures(setting)).singleElement()
				.satisfies(failure -> {
					assertThat(failure.group())
							.isEqualTo(setting.group().toString());
					assertThat(failure.reason()).contains("not accessible");
				});
		assertThat(GITHUB.queries()).hasSize(1);
	}

	/** Any other error may have cut the query short, the workflow files too. */
	@ParameterizedTest
	@MethodSource("settings")
	void anotherErrorOnTheSettingLeavesTheWorkflowFilesUnread(Case setting)
			throws Exception {
		stubASwitchedOffWorkflow();
		GITHUB.answerQueries(
				answer -> failed("RESOURCE_LIMITS_EXCEEDED", setting, answer)
		);

		assertThat(exportFailures(setting))
				.extracting(FetchFailures.Failure::group)
				.containsExactlyInAnyOrder(
						setting.group().toString(),
						Drifty.GroupName.WORKFLOW_STATE.toString()
				);
	}

	/** GitHub then answers no part of the query, so it is asked again. */
	@ParameterizedTest
	@MethodSource("settings")
	void theOtherGroupsAreReadWhereGitHubDoesNotKnowTheField(Case setting)
			throws Exception {
		stubASwitchedOffWorkflow();
		GITHUB.doesNotKnow(setting.field());

		assertThat(exportFailures(setting)).singleElement()
				.satisfies(failure -> {
					assertThat(failure.group())
							.isEqualTo(setting.group().toString());
					assertThat(failure.reason()).contains(
							"Field '" + setting.field()
									+ "' doesn't exist on type 'Repository'"
					);
				});
		assertThat(GITHUB.queries()).hasSize(2);
		assertThat(GITHUB.queries().getLast()).doesNotContain(setting.field());
	}

	@ParameterizedTest
	@MethodSource("settings")
	void aFieldGitHubDoesNotKnowCostsTheSettingAlone(Case setting)
			throws Exception {
		GITHUB.doesNotKnow(setting.field());

		RefusedRead.staysOnItsSetting(
				wm,
				setting.group(),
				setting.declare().apply(Desired.repository("widget")),
				setting.group().toString(),
				"doesn't exist on type"
		);
		assertThat(GITHUB.mutations()).isEmpty();
	}

	/** One query for both, and a mutation each, so that each fails alone. */
	@Test
	void bothAreReadTogetherAndWrittenApart() throws Exception {
		CheckResult.Entry entry = run(
				true,
				widget -> SPONSORS.declare()
						.apply(ISSUES.declare().apply(widget))
						.withManaged(only(ISSUES.group(), SPONSORS.group()))
		);

		assertThat(entry.fixReports()).hasSize(2)
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.queries()).hasSize(1);
		assertThat(GITHUB.mutations()).hasSize(2);
	}

	/** GitHub may add a policy, and the config still says what is wanted. */
	@Test
	void aPolicyDriftyDoesNotKnowIsReportedByNameAndReplaced()
			throws Exception {
		GITHUB.has("issueCreationPolicy", "\"NOBODY\"");

		assertThat(run(false, alone(ISSUES)).diffs()).containsExactly(
				"issue_creation_policy: want=collaborators_only got=NOBODY"
		);

		assertThat(run(true, alone(ISSUES)).fixReports()).singleElement()
				.matches(CheckResult.FixReport::fixed);
		assertThat(run(true, alone(ISSUES)).status())
				.isEqualTo(CheckResult.Status.OK);
	}

	private static void stubASwitchedOffWorkflow() {
		wm.stubFor(
				get(urlPathEqualTo("/repos/acme/widget/actions/workflows"))
						.willReturn(okJson("""
								{"workflows": [{"id": 1, "name": "Nightly",
								  "path": ".github/workflows/nightly.yaml",
								  "state": "disabled_manually"}]}
								"""))
		);
	}

	private static List<FetchFailures.Failure> exportFailures(Case setting)
			throws Exception {
		var reader = new RepositoryStateReader(
				client(),
				FetchFailures.collecting()
		);
		reader.fetchState(
				new RepoRef("acme", "widget"),
				ManagedGroups.of(
						only(
								Drifty.GroupName.RULESETS,
								Drifty.GroupName.BRANCH_PROTECTION,
								Drifty.GroupName.WORKFLOW_STATE,
								setting.group()
						)
				),
				false,
				Set.of(),
				false,
				OptInReads.ALL
		);
		return reader.fetchFailures();
	}

	/** GitHub nulls the section and says why beside it. */
	private static String forbidden(Case setting, String answer) {
		return failed("FORBIDDEN", setting, answer);
	}

	private static String failed(String type, Case setting, String answer) {
		try {
			ObjectNode body = (ObjectNode) new ObjectMapper().readTree(answer);
			body.withObject("/data").putNull(setting.alias());
			body.putArray("errors")
					.addObject()
					.put("type", type)
					.put(
							"message",
							"Resource not accessible by personal access token"
					)
					.putArray("path")
					.add(setting.alias())
					.add(setting.field());
			return body.toString();
		} catch (JsonProcessingException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static UnaryOperator<Drifty.Repository> alone(Case setting) {
		return widget -> setting.declare()
				.apply(widget)
				.withManaged(only(setting.group()));
	}

	private static Drifty.Managed only(Drifty.GroupName... groups) {
		return new Drifty.Managed(Drifty.ManageMode.ONLY, List.of(groups));
	}

	private static CheckResult.Entry run(
			boolean fix,
			UnaryOperator<Drifty.Repository> declare
	) throws Exception {
		CheckResult.Entry entry = check(fix, declare);
		assertThat(entry.error()).isNull();
		return entry;
	}

	private static CheckResult.Entry check(
			boolean fix,
			UnaryOperator<Drifty.Repository> declare
	) throws Exception {
		GitHubClient client = client();
		return new RepositoryChecker(client, fix)
				.check(
						"acme",
						client.listOrgRepos("acme").orElseThrow(),
						List.of(declare.apply(Desired.repository("widget")))
				)
				.getFirst();
	}

	private static GitHubClient client() {
		return new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token"
		);
	}

}
