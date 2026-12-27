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
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;
import io.github.arlol.githubcheck.testsupport.SettingsServer;

/**
 * A repository's OIDC subject claim, through the whole checker, against a
 * GitHub that resets whatever a PUT leaves out. Whether the real one does is
 * not documented.
 */
class RepositoryOidcSubjectClaimTest {

	private static final String PATH = "/actions/oidc/customization/sub";
	private static final String GET = "GET " + PATH;
	private static final String PUT = "PUT " + PATH + " ";

	private static final SettingsServer GITHUB = new SettingsServer();

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(GITHUB))
			.build();

	@BeforeEach
	void setUp() {
		GITHUB.reset();
		GITHUB.serve(PATH, """
				{"use_default": true, "use_immutable_subject": true,
				 "sub_claim_prefix": "repo:acme@1/widget@2"}
				""", 201, (_, body) -> replacing(body));
		wm.stubFor(any(anyUrl()).willReturn(ok()));
		wm.stubFor(get(urlPathEqualTo("/orgs/acme/repos")).willReturn(okJson("""
				[{"name": "widget", "archived": false, "visibility": "public"}]
				""")));
		wm.stubFor(
				get(urlPathEqualTo("/repos/acme/widget"))
						.willReturn(okJson(PatchResponse.REPOSITORY))
		);
	}

	private static JsonNode replacing(JsonNode body) {
		ObjectNode value = body.deepCopy();
		if (!value.has("use_immutable_subject")) {
			value.put("use_immutable_subject", false);
		}
		return value;
	}

	@Test
	void anUndeclaredClaimSendsNothing() throws Exception {
		assertThat(run(true, c -> c).status()).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
	}

	@Test
	void aClaimThatMatchesIsNoDrift() throws Exception {
		GITHUB.has(PATH, """
				{"use_default": false, "use_immutable_subject": false,
				 "include_claim_keys": ["repo", "context"]}
				""");

		assertThat(
				run(true, c -> custom(c).withUseImmutableSubject(false))
						.status()
		).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).containsExactly(GET);
	}

	@Test
	void eachDeclaredFieldIsReported() throws Exception {
		CheckResult.Entry entry = run(
				false,
				c -> custom(c).withUseImmutableSubject(false)
		);

		assertThat(entry.diffs()).containsExactly(
				"oidc_subject_claim.use_default: want=false got=true",
				"oidc_subject_claim.include_claim_keys: want=[repo, context] got=null",
				"oidc_subject_claim.use_immutable_subject: want=false got=true"
		);
		assertThat(entry.fixPreview()).containsExactly("oidc_subject_claim");
		assertThat(GITHUB.requests()).containsExactly(GET);
	}

	/** {@code sub} lists them in this order, and a provider compares text. */
	@Test
	void theOrderOfTheKeysCounts() throws Exception {
		GITHUB.has(PATH, """
				{"use_default": false, "use_immutable_subject": false,
				 "include_claim_keys": ["context", "repo"]}
				""");

		assertThat(
				run(false, RepositoryOidcSubjectClaimTest::custom).diffs()
		).containsExactly(
				"oidc_subject_claim.include_claim_keys: want=[repo, context] got=[context, repo]"
		);
	}

	/** One PUT, which carries what the config leaves unset as GitHub has it. */
	@ParameterizedTest(name = "{0}")
	@MethodSource
	void aFixWritesWhatIsDeclaredAndKeepsTheRest(
			String field,
			String before,
			UnaryOperator<Drifty.OidcSubjectClaim> declare,
			String body
	) throws Exception {
		GITHUB.has(PATH, before);

		CheckResult.Entry fixed = run(true, declare);

		assertThat(fixed.fixReports()).isNotEmpty()
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.writes()).as(field).containsExactly(PUT + body);
		assertThat(run(false, declare).diffs()).isEmpty();
	}

	static Stream<Arguments> aFixWritesWhatIsDeclaredAndKeepsTheRest() {
		String customized = """
				{"use_default": false, "use_immutable_subject": true,
				 "include_claim_keys": ["actor"]}
				""";
		UnaryOperator<Drifty.OidcSubjectClaim> keys = RepositoryOidcSubjectClaimTest::custom;
		UnaryOperator<Drifty.OidcSubjectClaim> immutable = c -> c
				.withUseImmutableSubject(false);
		UnaryOperator<Drifty.OidcSubjectClaim> toDefault = c -> c
				.withUseDefault(true);
		UnaryOperator<Drifty.OidcSubjectClaim> toTemplate = c -> c
				.withUseDefault(false);
		return Stream.of(
				Arguments.of(
						"custom keys",
						"{\"use_default\": true, \"use_immutable_subject\": true}",
						keys,
						"{\"use_default\":false,\"include_claim_keys\":[\"repo\",\"context\"],\"use_immutable_subject\":true}"
				),
				Arguments.of(
						"other keys",
						customized,
						keys,
						"{\"use_default\":false,\"include_claim_keys\":[\"repo\",\"context\"],\"use_immutable_subject\":true}"
				),
				Arguments.of(
						"immutable subject",
						customized,
						immutable,
						"{\"use_default\":false,\"include_claim_keys\":[\"actor\"],\"use_immutable_subject\":false}"
				),
				Arguments.of(
						"back to the default",
						customized,
						toDefault,
						"{\"use_default\":true,\"include_claim_keys\":[\"actor\"],\"use_immutable_subject\":true}"
				),
				Arguments.of(
						"the organization's template, not the ignored keys",
						"{\"use_default\": true, \"use_immutable_subject\": true, \"include_claim_keys\": [\"actor\"]}",
						toTemplate,
						"{\"use_default\":false,\"use_immutable_subject\":true}"
				),
				Arguments.of(
						"declared keys GitHub already had, but ignored",
						"{\"use_default\": true, \"use_immutable_subject\": true, \"include_claim_keys\": [\"repo\", \"context\"]}",
						keys,
						"{\"use_default\":false,\"include_claim_keys\":[\"repo\",\"context\"],\"use_immutable_subject\":true}"
				)
		);
	}

	/**
	 * GitHub may not say whether the subject is immutable. drifty then does not
	 * say either, and reports what the PUT made of it.
	 */
	@Test
	void whatTheConfigLeavesUnsetAndGitHubChangesIsReported() throws Exception {
		GITHUB.has(PATH, "{\"use_default\": true}");

		CheckResult.Entry entry = run(
				true,
				RepositoryOidcSubjectClaimTest::custom
		);

		assertThat(GITHUB.writes()).containsExactly(
				PUT + "{\"use_default\":false,\"include_claim_keys\":[\"repo\",\"context\"]}"
		);
		assertThat(entry.fixReports()).hasSize(2)
				.allSatisfy(
						report -> assertThat(report.message()).contains(
								"FAILED",
								"use_immutable_subject from null to false"
						)
				);
	}

	/** By then GitHub no longer has the value to go back to. */
	@Test
	void theReportOfAFixNamesTheOldValue() throws Exception {
		assertThat(
				run(true, c -> custom(c).withUseImmutableSubject(false))
						.fixReports()
		).extracting(CheckResult.FixReport::message)
				.containsExactly(
						"oidc_subject_claim.use_default: FIXED (was true, now false)",
						"oidc_subject_claim.include_claim_keys: FIXED (was null, now [repo, context])",
						"oidc_subject_claim.use_immutable_subject: FIXED (was true, now false)"
				);
	}

	/** Neither answer says whether GitHub has the new claim. */
	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	void anUnclearAnswerNamesTheOldClaim(boolean written) throws Exception {
		String before = "{\"use_default\": false, \"use_immutable_subject\": true, \"include_claim_keys\": [\"actor\"]}";
		GITHUB.serve(PATH, before, written ? 201 : 502, (_, body) -> {
			GITHUB.fail(PATH, 502, "");
			return body;
		});

		assertThat(
				run(true, c -> c.withUseImmutableSubject(false)).fixReports()
		).singleElement()
				.extracting(CheckResult.FixReport::message)
				.asString()
				.contains(
						"FAILED",
						"HTTP 502",
						"before the fix it was use_default false, include_claim_keys [actor], use_immutable_subject true"
				);
	}

	/** Whatever the PUT carried, GitHub may make another claim of it. */
	@ParameterizedTest
	@MethodSource
	void anUndeclaredFieldThatChangedAllTheSameFailsTheFix(
			String after,
			String change
	) throws Exception {
		GITHUB.serve(PATH, """
				{"use_default": false, "use_immutable_subject": true,
				 "include_claim_keys": ["actor"]}
				""", 201, (_, _) -> json(after));

		CheckResult.Entry entry = run(
				true,
				c -> c.withUseImmutableSubject(false)
		);

		assertThat(entry.fixReports()).singleElement()
				.satisfies(
						report -> assertThat(report.message()).contains(
								"FAILED",
								change,
								"before the fix it was use_default false, include_claim_keys [actor]"
						)
				);
	}

	static Stream<Arguments> anUndeclaredFieldThatChangedAllTheSameFailsTheFix() {
		return Stream.of(
				Arguments.of(
						"{\"use_default\": true, \"use_immutable_subject\": false}",
						"use_default from false to true"
				),
				Arguments.of(
						"{\"use_default\": false, \"use_immutable_subject\": false, \"include_claim_keys\": [\"repo\"]}",
						"include_claim_keys from [actor] to [repo]"
				)
		);
	}

	private static JsonNode json(String text) {
		try {
			return new ObjectMapper().readTree(text);
		} catch (JsonProcessingException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** On its own, {@code use_default} would switch to another claim. */
	@Test
	void aRefusedClaimIsNotTakenApart() throws Exception {
		GITHUB.refuse(body -> body.has("include_claim_keys"));

		CheckResult.Entry entry = run(
				true,
				RepositoryOidcSubjectClaimTest::custom
		);

		assertThat(entry.fixReports()).hasSize(2)
				.allSatisfy(
						report -> assertThat(report.message())
								.contains("FAILED", "HTTP 422")
				);
		assertThat(GITHUB.writes()).hasSize(1);
	}

	@Test
	void aWriteGitHubIgnoresIsNotFixed() throws Exception {
		GITHUB.ignoreWrites();

		assertThat(
				run(true, c -> c.withUseImmutableSubject(false)).fixReports()
		).singleElement()
				.satisfies(
						report -> assertThat(report.message()).contains(
								"FAILED",
								"it still reports true",
								"leave the field unset or declare true"
						)
				);
	}

	/**
	 * GitHub answers 201 and keeps it on where a repository started with it.
	 */
	@Test
	void anImmutableSubjectThatStaysFailsAlone() throws Exception {
		GITHUB.serve(PATH, """
				{"use_default": true, "use_immutable_subject": true}
				""", 201, (_, body) -> {
			ObjectNode value = body.deepCopy();
			return value.put("use_immutable_subject", true);
		});

		CheckResult.Entry entry = run(
				true,
				c -> custom(c).withUseImmutableSubject(false)
		);

		assertThat(entry.fixReports()).filteredOn(report -> !report.fixed())
				.singleElement()
				.satisfies(
						report -> assertThat(report.message()).contains(
								"use_immutable_subject: FAILED",
								"leave the field unset or declare true"
						)
				);
		assertThat(entry.fixReports()).hasSize(3);
	}

	@Test
	void aTokenThatMayNotReadItCostsItAlone() throws Exception {
		GITHUB.fail(PATH, 404, "{\"message\": \"Not Found\"}");
		Drifty.Repository widget = Desired.repository("widget");

		RefusedRead.staysOnItsSetting(
				wm,
				Drifty.GroupName.OIDC_SUBJECT_CLAIM,
				widget.withOidcSubjectClaim(custom(widget.oidcSubjectClaim)),
				"oidc_subject_claim.include_claim_keys",
				"HTTP 404 for OIDC subject claim of acme/widget"
		);
		assertThat(GITHUB.writes()).isEmpty();
	}

	@ParameterizedTest
	@MethodSource
	void anAnswerThatDoesNotSayIsAnError(int status, String body)
			throws Exception {
		GITHUB.fail(PATH, status, body);

		CheckResult.Entry entry = check(true, c -> c.withUseDefault(true));

		assertThat(entry.status()).isEqualTo(CheckResult.Status.ERROR);
		assertThat(entry.error() + entry.groupErrors()).containsAnyOf(
				"OIDC subject claim",
				"answer to GET /repos/acme/widget/actions/oidc/customization/sub"
		);
		assertThat(GITHUB.writes()).isEmpty();
	}

	static Stream<Arguments> anAnswerThatDoesNotSayIsAnError() {
		return Stream.of(
				Arguments.of(500, "{\"message\": \"Oops\"}"),
				Arguments.of(200, "{}")
		);
	}

	private static Drifty.OidcSubjectClaim custom(
			Drifty.OidcSubjectClaim claim
	) {
		return claim.withUseDefault(false)
				.withIncludeClaimKeys(List.of("repo", "context"));
	}

	private static CheckResult.Entry run(
			boolean fix,
			UnaryOperator<Drifty.OidcSubjectClaim> declare
	) throws Exception {
		CheckResult.Entry entry = check(fix, declare);
		assertThat(entry.error()).isNull();
		return entry;
	}

	private static CheckResult.Entry check(
			boolean fix,
			UnaryOperator<Drifty.OidcSubjectClaim> declare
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
						widget.withOidcSubjectClaim(
								declare.apply(widget.oidcSubjectClaim)
						)
								.withManaged(
										new Drifty.Managed(
												Drifty.ManageMode.ONLY,
												List.of(
														Drifty.GroupName.OIDC_SUBJECT_CLAIM
												)
										)
								)
				)
		).getFirst();
	}

}
