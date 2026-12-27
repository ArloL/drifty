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
import java.util.function.Consumer;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.SettingsServer;

/** An organization's template for the claim a cloud provider decides by. */
class OrgOidcSubjectClaimTest {

	private static final String PATH = "/actions/oidc/customization/sub";
	private static final String PUT = "PUT " + PATH + " ";
	private static final String GROUP = "org_oidc_subject_claim.";

	private static final String TEMPLATE = """
			{"include_claim_keys": ["repo", "context"],
			 "use_immutable_subject": false}
			""";

	/** As GitHub worded it on 2026-12-26. */
	private static final String NO_TEMPLATE = """
			{"message": "No Actions OIDC custom sub claim template found for the organization acme", "status": "404"}
			""";

	private static final SettingsServer GITHUB = new SettingsServer();

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(GITHUB))
			.build();

	@BeforeEach
	void setUp() {
		GITHUB.reset();
		GITHUB.serve(PATH, TEMPLATE, 201, (_, body) -> body);
		wm.stubFor(any(anyUrl()).willReturn(ok()));
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme"))
						.willReturn(okJson("{\"login\": \"acme\"}"))
		);
	}

	@Test
	void undeclaredSendsNothing() {
		assertThat(run(true, null, null).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
	}

	@Test
	void eachFieldIsComparedAloneAndShowsBothValues() {
		assertThat(run(false, List.of("repo", "context"), false).diffs())
				.isEmpty();
		assertThat(run(false, List.of("context", "repo"), null).diffs())
				.as("sub lists them in this order")
				.containsExactly(
						GROUP + "include_claim_keys: want=[context, repo] got=[repo, context]"
				);
		assertThat(run(false, null, true).diffs()).containsExactly(
				GROUP + "use_immutable_subject: want=true got=false"
		);
	}

	/** By then GitHub no longer has the value to go back to. */
	@Test
	void theReportOfAFixNamesTheOldValue() {
		assertThat(messages(run(true, List.of("actor"), true))).containsExactly(
				GROUP + "include_claim_keys: FIXED (was [repo, context], now [actor])",
				GROUP + "use_immutable_subject: FIXED (was false, now true)"
		);
		assertThat(GITHUB.writes()).containsExactly(
				PUT + "{\"include_claim_keys\":[\"actor\"],\"use_immutable_subject\":true}"
		);
		assertThat(run(false, List.of("actor"), true).diffs()).isEmpty();
	}

	@Test
	void theUndeclaredFieldIsSentBackAsGitHubHasIt() {
		assertThat(run(true, null, true).fixReports())
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(run(true, List.of("actor"), null).fixReports())
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.writes()).containsExactly(
				PUT + "{\"include_claim_keys\":[\"repo\",\"context\"],\"use_immutable_subject\":true}",
				PUT + "{\"include_claim_keys\":[\"actor\"],\"use_immutable_subject\":true}"
		);
	}

	@Test
	void noTemplateIsAnAnswer() {
		GITHUB.fail(PATH, 404, NO_TEMPLATE);

		assertThat(run(false, List.of("repo"), true).diffs()).containsExactly(
				GROUP + "include_claim_keys: want=[repo] got=null",
				GROUP + "use_immutable_subject: want=true got=null"
		);
	}

	/** What GitHub then states of the other field is what applied before. */
	@Test
	void aFirstTemplateMayStateTheDefaultOfTheOtherField() {
		firstTemplate(body -> body.put("use_immutable_subject", false));
		assertThat(messages(run(true, List.of("actor"), null))).containsExactly(
				GROUP + "include_claim_keys: FIXED (was null, now [actor]; GitHub now also states use_immutable_subject false)"
		);
		assertThat(GITHUB.writes())
				.containsExactly(PUT + "{\"include_claim_keys\":[\"actor\"]}");

		for (var keys : List.of(List.of(), List.of("repo", "context"))) {
			firstTemplate(body -> {
				var stated = body.putArray("include_claim_keys");
				keys.forEach(key -> stated.add(key.toString()));
			});
			assertThat(run(true, null, true).fixReports()).singleElement()
					.matches(CheckResult.FixReport::fixed);
		}
	}

	/** GitHub answers 400 to an empty list. */
	@Test
	void emptyKeysAreNotSentBack() {
		GITHUB.has(PATH, """
				{"include_claim_keys": [], "use_immutable_subject": false}
				""");

		run(true, null, true);

		assertThat(GITHUB.writes())
				.containsExactly(PUT + "{\"use_immutable_subject\":true}");
	}

	@Test
	void anythingElseUndeclaredThatAppearsFailsTheFix() {
		firstTemplate(body -> body.put("use_immutable_subject", true));
		assertThat(messages(run(true, List.of("actor"), null))).singleElement()
				.asString()
				.contains("FAILED", "use_immutable_subject from null to true");

		firstTemplate(body -> body.putArray("include_claim_keys").add("actor"));
		assertThat(messages(run(true, null, true))).singleElement()
				.asString()
				.contains("FAILED", "include_claim_keys from null to [actor]");
	}

	@Test
	void anUndeclaredFieldThatMovesFailsTheFix() {
		GITHUB.serve(PATH, TEMPLATE, 201, (_, body) -> {
			ObjectNode value = body.deepCopy();
			value.putArray("include_claim_keys").add("repo");
			return value;
		});

		assertThat(messages(run(true, null, true))).singleElement()
				.asString()
				.contains(
						"FAILED",
						"include_claim_keys from [repo, context] to [repo]"
				);
	}

	/** On its own, either field would be another claim. */
	@Test
	void aRefusedTemplateIsNotTakenApart() {
		GITHUB.refuse(body -> body.has("include_claim_keys"));

		assertThat(messages(run(true, List.of("actor"), true))).hasSize(2)
				.allMatch(message -> message.contains("FAILED (HTTP 422"));
		assertThat(GITHUB.writes()).hasSize(1);
	}

	@Test
	void aWriteGitHubIgnoresIsNotFixed() {
		GITHUB.ignoreWrites();

		assertThat(messages(run(true, List.of("actor"), null))).singleElement()
				.asString()
				.contains(
						"FAILED",
						"it still reports include_claim_keys [repo, context]"
				);
	}

	/** GitHub may have changed it, and then only the report has the old one. */
	@Test
	void anUnclearAnswerNamesTheOldTemplate() {
		String old = "may have changed all the same: before the fix it was include_claim_keys [repo, context], use_immutable_subject false";
		GITHUB.serve(PATH, TEMPLATE, 502, (_, body) -> body);
		assertThat(messages(run(true, List.of("actor"), null))).singleElement()
				.asString()
				.contains("FAILED (HTTP 502", old);

		GITHUB.serve(PATH, TEMPLATE, 201, (_, body) -> {
			GITHUB.fail(PATH, 502, "{}");
			return body;
		});
		assertThat(messages(run(true, List.of("actor"), null))).singleElement()
				.asString()
				.contains("FAILED (HTTP 502 GET", old);

		setUp();
		GITHUB.serve(PATH, TEMPLATE, 403, (value, _) -> value);
		assertThat(messages(run(true, List.of("actor"), null))).singleElement()
				.asString()
				.contains("FAILED (HTTP 403")
				.doesNotContain("may have changed");
	}

	/** The text does not say which of the two settings it is about. */
	@Test
	void aPlanRefusalOverSeveralSettingsIsAFailure() {
		GITHUB.serve(PATH, TEMPLATE, 201, (_, body) -> {
			GITHUB.fail(
					PATH,
					403,
					"{\"message\": \"Upgrade to GitHub Team to use this feature\"}"
			);
			return body;
		});

		assertThat(messages(run(true, List.of("actor"), true))).hasSize(2)
				.allMatch(message -> message.contains(": FAILED ("))
				.allMatch(message -> message.contains("Upgrade to GitHub"));
	}

	/** A token without the right gets a 404 as well. */
	@ParameterizedTest
	@CsvSource({ "404, Not Found", "403, Resource not accessible" })
	void aRefusedReadIsReportedOnTheSettingAlone(int status, String message) {
		GITHUB.fail(PATH, status, "{\"message\": \"" + message + "\"}");

		String reason = " unavailable: HTTP " + status + " GET " + PATH
				+ " on acme: " + message;
		CheckResult.Entry entry = run(false, List.of("actor"), false);
		assertThat(entry.diffs()).containsExactly(
				GROUP + "include_claim_keys: want=[actor]" + reason,
				GROUP + "use_immutable_subject: want=false" + reason
		);
		assertThat(entry.fixPreview()).isEmpty();
		assertThat(messages(run(true, List.of("actor"), false))).hasSize(2);
		assertThat(GITHUB.writes()).isEmpty();
	}

	/** GitHub answers 404 until the first PUT, and adds to what it carried. */
	private static void firstTemplate(Consumer<ObjectNode> adding) {
		GITHUB.reset();
		GITHUB.serve(PATH, "{}", 201, (_, body) -> {
			ObjectNode value = body.deepCopy();
			adding.accept(value);
			GITHUB.fail(PATH, 200, value.toString());
			return value;
		});
		GITHUB.fail(PATH, 404, NO_TEMPLATE);
	}

	private static CheckResult.Entry run(
			boolean fix,
			@Nullable List<String> keys,
			@Nullable Boolean immutable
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
						.withOidcSubjectClaim(
								new Drifty.OrgOidcSubjectClaim(keys, immutable)
						)
						.withManaged(
								new Drifty.OrgManaged(
										Drifty.ManageMode.ONLY,
										List.of(
												Drifty.OrgGroupName.ORG_OIDC_SUBJECT_CLAIM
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
