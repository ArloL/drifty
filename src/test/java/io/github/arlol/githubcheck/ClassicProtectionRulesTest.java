package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.noContent;
import static com.github.tomakehurst.wiremock.client.WireMock.notContaining;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.github.tomakehurst.wiremock.client.MappingBuilder;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepositorySummaryResponse;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.GraphQlStub;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

/**
 * GitHub keys a classic protection rule on a pattern, REST on a branch. A rule
 * for one branch is the same thing to both. One for {@code release/*} is not,
 * and has to be neither read nor written as if each branch had its own.
 */
@ExtendWith(LoopbackWireMock.class)
class ClassicProtectionRulesTest {

	private static final ObjectMapper MAPPER = new ObjectMapper()
			.setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
			.configure(
					DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
					false
			);

	private static final String RELEASE_RULE = "branch_protection.release/*: a classic protection rule for a pattern, which GitHub's REST API cannot address, so drifty does not touch it. Use a ruleset instead, change the rule in the repository's settings on GitHub, or leave branch_protection out through managed";

	private static final String RELEASE_1 = "branch_protection.release/1: protected only by the rule for release/*, a classic protection rule for a pattern, which GitHub's REST API cannot address, so drifty does not touch it. Use a ruleset instead, change the rule in the repository's settings on GitHub, or leave branch_protection out through managed";

	private static final String STALE = "branch_protection.old-develop: a classic protection rule for a branch that does not exist, which GitHub's REST API therefore cannot reach. Delete the rule in the repository's settings on GitHub";

	private static final String RELEASE_3 = RELEASE_1.replace(
			"protected only by",
			"the branch does not exist, so GitHub's REST API cannot protect it. If it is created, it falls under"
	).replace("release/1", "release/3");

	private GitHubClient client;

	@BeforeEach
	void setUp(WireMockRuntimeInfo wm) {
		client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		stubFor(any(anyUrl()).atPriority(10).willReturn(okJson("{}")));
		stubFor(get(urlPathEqualTo("/repos/acme/widget")).willReturn(okJson("""
				{
				  "id": 1, "name": "widget",
				  "owner": {"login": "acme", "type": "Organization"},
				  "private": false, "fork": false, "archived": false,
				  "disabled": false, "is_template": false,
				  "visibility": "public", "default_branch": "main",
				  "has_issues": true, "has_projects": true,
				  "has_wiki": true, "has_discussions": false,
				  "has_pages": false, "allow_forking": true,
				  "web_commit_signoff_required": false,
				  "allow_squash_merge": true,
				  "allow_merge_commit": true,
				  "allow_rebase_merge": true,
				  "allow_auto_merge": false,
				  "delete_branch_on_merge": false,
				  "allow_update_branch": false
				}
				""")));
	}

	@Test
	void aPatternRuleIsReportedByItsPatternAndNeverDeleted() throws Exception {
		stubRules(rule("release/*", "release/1", "release/2"));

		CheckResult.Entry check = check(Map.of(), false);
		assertThat(check.diffs()).containsExactly(RELEASE_RULE);
		assertThat(check.fixPreview()).isEmpty();

		CheckResult.Entry fix = check(Map.of(), true);
		assertThat(fix.fixReports()).singleElement().satisfies(report -> {
			assertThat(report.path()).isEqualTo("branch_protection.release/*");
			assertThat(report.fixed()).isFalse();
			assertThat(report.reason()).contains("Use a ruleset instead");
		});
		assertThat(writes()).isEmpty();
	}

	@Test
	void aPatternRuleThatMatchesNoBranchIsReported() throws Exception {
		stubRules(rule("release/*"));

		assertThat(check(Map.of(), false).diffs())
				.containsExactly(RELEASE_RULE);
	}

	/**
	 * What a per-branch write does to a rule several branches share is not
	 * documented, so none is sent.
	 */
	@Test
	void aDeclaredBranchOnlyAPatternRuleProtectsIsNotWritten()
			throws Exception {
		stubRules(rule("release/*", "release/1", "release/2"));
		var desired = Map.of("release/1", Desired.branchProtection());

		CheckResult.Entry check = check(desired, false);
		assertThat(check.diffs())
				.containsExactlyInAnyOrder(RELEASE_RULE, RELEASE_1);
		assertThat(check.fixPreview()).isEmpty();

		assertThat(check(desired, true).fixReports()).hasSize(2)
				.extracting(CheckResult.FixReport::outcome)
				.containsOnly(CheckResult.Outcome.LEFT_ALONE);
		assertThat(writes()).isEmpty();
	}

	/** Declaring the pattern does not make it writable, and says so once. */
	@Test
	void aDeclaredPatternIsNotWritten() throws Exception {
		var desired = Map.of("release/*", Desired.branchProtection());

		stubRules(rule("release/*", "release/1"));
		assertThat(check(desired, true).diffs()).containsExactly(RELEASE_RULE);

		stubRules("");
		assertThat(check(desired, true).diffs()).containsExactly(RELEASE_RULE);
		assertThat(writes()).isEmpty();
	}

	/**
	 * GitHub gives a rule naming the branch precedence over one that only
	 * matches it, whichever order it lists them in.
	 */
	@Test
	void aBranchWithItsOwnRuleIsManagedBesideAPatternRule() throws Exception {
		String own = rule("main", "main").replace(
				"{\"pattern\"",
				"{\"isAdminEnforced\": true, \"pattern\""
		);
		for (String rules : List.of(
				own + "," + rule("*", "main", "dev"),
				rule("*", "main", "dev") + "," + own
		)) {
			stubRules(rules);

			CheckResult.Entry check = check(
					Map.of("main", Desired.branchProtection()),
					false
			);

			assertThat(check.diffs()).hasSize(2)
					.contains(
							"branch_protection.main.enforce_admins: want=false got=true"
					)
					.anyMatch(diff -> diff.startsWith("branch_protection.*: "));
			assertThat(check.fixPreview()).containsExactly("branch_protection");
		}
	}

	@Test
	void aRuleForABranchThatDoesNotExistYetIsThatBranchs() throws Exception {
		stubRules(rule("main"));

		assertThat(
				check(Map.of("main", Desired.branchProtection()), false).diffs()
		).isEmpty();
	}

	/** GitHub answers a DELETE there "Branch not found", on every run. */
	@Test
	void anExtraRuleForABranchThatDoesNotExistIsReportedOnly()
			throws Exception {
		stubRules(rule("old-develop") + "," + rule("main", "main"));
		var desired = Map.of("main", Desired.branchProtection());

		CheckResult.Entry check = check(desired, false);
		assertThat(check.diffs()).containsExactly(STALE);
		assertThat(check.fixPreview()).isEmpty();

		assertThat(check(desired, true).fixReports()).singleElement()
				.satisfies(report -> {
					assertThat(report.fixed()).isFalse();
					assertThat(report.reason()).contains("Delete the rule");
				});
		assertThat(writes()).isEmpty();
	}

	@Test
	void aDriftedRuleForABranchThatDoesNotExistIsNotWritten() throws Exception {
		stubRules(rule("main"));
		var desired = Map.of(
				"main",
				Desired.branchProtection()
						.withEnforceAdmins(true)
						.withRequiredSignatures(true)
		);

		CheckResult.Entry check = check(desired, false);
		assertThat(check.diffs()).containsExactlyInAnyOrder(
				"branch_protection.main.enforce_admins: want=true got=false",
				"branch_protection.main.required_signatures: want=true got=false"
		);
		assertThat(check.fixPreview()).isEmpty();

		assertThat(check(desired, true).fixReports()).hasSize(2)
				.allSatisfy(report -> {
					assertThat(report.outcome())
							.isEqualTo(CheckResult.Outcome.FAILED);
					assertThat(report.reason())
							.startsWith("the branch does not exist");
				});
		assertThat(writes()).isEmpty();
	}

	/**
	 * Every branch a pattern covers is on a rule's list, so one that is on none
	 * does not exist.
	 */
	@Test
	void aDeclaredBranchThatDoesNotExistNamesThePatternOverIt()
			throws Exception {
		stubRules(rule("release/*", "release/1") + "," + rule("v?", "v1"));
		var desired = Map.of("release/3", Desired.branchProtection());

		CheckResult.Entry check = check(desired, false);
		assertThat(check.diffs()).hasSize(3).contains(RELEASE_RULE, RELEASE_3);
		assertThat(check.fixPreview()).isEmpty();

		assertThat(check(desired, true).fixReports()).hasSize(3)
				.allMatch(
						report -> report.outcome() == (report.path()
								.equals("branch_protection.release/3")
										? CheckResult.Outcome.FAILED
										: CheckResult.Outcome.LEFT_ALONE)
				);
		assertThat(writes()).isEmpty();
	}

	/** GitHub does not say so in the answer drifty has. */
	@Test
	void aDeclaredBranchNoRuleCoversIsStillCreated() throws Exception {
		stubRules(rule("release/*", "release/1"));

		assertThat(
				check(Map.of("release", Desired.branchProtection()), false)
						.fixPreview()
		).containsExactly("branch_protection");
	}

	/** Of two rules with one pattern, GitHub lists the branch under one. */
	@Test
	void aBranchAnotherRuleListsExists() throws Exception {
		stubRules(rule("main", "main") + "," + rule("main"));

		assertThat(check(Map.of(), false).diffs()).containsExactly(
				"branch_protection.main: extra (should not exist)"
		);
	}

	// ─── What only GraphQL has
	// ──────────────────────────────────────────

	private static final String DEPLOYMENTS = "\"requiresDeployments\": true, \"requiredDeploymentEnvironments\": [\"staging\", null, \"prod\"]";

	private static final String FORCE_PUSHERS = "\"bypassForcePushAllowances\": {\"totalCount\": 2}";

	private static String main(String fields) {
		return rule("main", "main")
				.replace("{\"pattern\"", "{" + fields + ", \"pattern\"");
	}

	private static final String BOTH_ON = DEPLOYMENTS + ", " + FORCE_PUSHERS;

	private static final String WANTS_ADMINS = "branch_protection.main.enforce_admins: want=true got=false";

	private static Map<String, Drifty.BranchProtection> differing() {
		return Map.of(
				"main",
				Desired.branchProtection()
						.withEnforceAdmins(true)
						.withRequiredSignatures(true)
		);
	}

	@ParameterizedTest
	@CsvSource(
			delimiter = '|',
			quoteCharacter = '`',
			value = {
					DEPLOYMENTS + " | its required deployments (prod, staging)",
					"\"requiresDeployments\": true, \"requiredDeploymentEnvironments\": null | its required deployments",
					FORCE_PUSHERS
							+ " | its list of who may bypass the force-push block (entries: 2)",
					"\"bypassForcePushAllowances\": {\"totalCount\": 1} | its list of who may bypass the force-push block (entries: 1)",
					BOTH_ON + " | its required deployments (prod, staging) and its list of who may bypass the force-push block (entries: 2)" }
	)
	void whatRestLacksHoldsBackTheDeletionAndNoUpdate(
			String fields,
			String lost
	) throws Exception {
		stubRules(main(fields));
		String extra = "no config could recreate it: GitHub's REST API lacks "
				+ lost
				+ "; delete it in the branch's settings on GitHub if you do not want it";

		CheckResult.Entry check = check(Map.of(), false);
		assertThat(check.diffs()).containsExactly(
				"branch_protection.main: extra (should not exist), left alone by --fix ("
						+ extra + ")"
		);
		assertThat(check.fixPreview()).isEmpty();
		assertThat(check(Map.of(), true).fixReports()).singleElement()
				.satisfies(report -> {
					assertThat(report.outcome())
							.isEqualTo(CheckResult.Outcome.LEFT_ALONE);
					assertThat(report.reason()).isEqualTo(extra);
				});
		assertThat(writes()).isEmpty();

		check = check(differing(), false);
		assertThat(check.diffs()).containsExactlyInAnyOrder(
				WANTS_ADMINS,
				"branch_protection.main.required_signatures: want=true got=false"
		);
		assertThat(check.fixPreview()).containsExactly("branch_protection");
		differingIsWritten();
	}

	private void differingIsWritten() throws Exception {
		assertThat(check(differing(), true).fixReports()).hasSize(2)
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(writes()).containsExactlyInAnyOrder(
				"PUT " + REST_MAIN,
				"POST " + REST_MAIN + "/required_signatures"
		);
	}

	@Test
	void aProtectionInLineWithWhatRestLacksIsNoDrift() throws Exception {
		stubRules(main(BOTH_ON));

		assertThat(
				check(Map.of("main", Desired.branchProtection()), true).diffs()
		).isEmpty();
		assertThat(writes()).isEmpty();
	}

	/** drifty asks REST for the app, and its answer has no deployments. */
	@Test
	void anOpenStatusCheckDoesNotHideWhatRestLacks() throws Exception {
		stubRules(
				requiring("null", rule("main", "main"))
						.replaceFirst("\\{", "{" + DEPLOYMENTS + ", ")
		);
		stubRestApp("99");

		assertThat(check(Map.of(), true).fixReports()).singleElement()
				.satisfies(report -> {
					assertThat(report.outcome())
							.isEqualTo(CheckResult.Outcome.LEFT_ALONE);
					assertThat(report.reason())
							.contains("its required deployments");
				});
		verify(1, getRequestedFor(urlPathEqualTo(REST_MAIN)));
		assertThat(writes()).isEmpty();
	}

	@Test
	void aProtectionLeftAloneDoesNotKeepAnother() throws Exception {
		stubRules(main(DEPLOYMENTS) + "," + rule("dev", "dev"));
		stubFor(delete(anyUrl()).willReturn(noContent()));

		assertThat(check(Map.of(), true).fixReports())
				.extracting(
						CheckResult.FixReport::path,
						CheckResult.FixReport::outcome
				)
				.containsExactlyInAnyOrder(
						tuple(
								"branch_protection.main",
								CheckResult.Outcome.LEFT_ALONE
						),
						tuple(
								"branch_protection.dev",
								CheckResult.Outcome.FIXED
						)
				);
		assertThat(writes()).containsExactly(
				"DELETE /repos/acme/widget/branches/dev/protection"
		);
	}

	/** Which of two such rules a DELETE removes is not known. */
	@Test
	void whatRestLacksIsFoundInEitherRuleOfABranch() throws Exception {
		String plain = rule("main", "main");
		for (String rules : List.of(
				main(BOTH_ON) + "," + plain,
				plain + "," + main(BOTH_ON),
				main(DEPLOYMENTS) + "," + main(FORCE_PUSHERS),
				main(FORCE_PUSHERS) + "," + main(DEPLOYMENTS)
		)) {
			stubRules(rules);

			assertThat(check(Map.of(), true).fixReports()).as(rules)
					.singleElement()
					.satisfies(
							report -> assertThat(report.reason()).contains(
									"its required deployments (prod, staging) and its list of who may bypass the force-push block (entries: 2)"
							)
					);
		}
		assertThat(writes()).isEmpty();
	}

	private static final String QUEUE = "its merge queue";

	private static final String MOVE_QUEUE = ", or declare a ruleset with mergeQueue for the branch and the --fix after the one that creates it deletes it";

	private static final String QUEUE_UNREAD = "GitHub did not show whether it has a merge queue";

	private static void stubQueue(
			String rules,
			String queue,
			String... ruleTypes
	) {
		var types = java.util.Arrays.stream(ruleTypes)
				.map("{\"type\": \"%s\"}"::formatted)
				.toList();
		stubQueueAnswer(rules, """
				{"mergeQueue": %s, "defaultBranchRef": {"rules": {
				  "pageInfo": {"hasNextPage": false}, "nodes": %s}}}
				""".formatted(queue, types));
	}

	private static void stubQueueAnswer(String rules, String answer) {
		stubFor(
				GraphQlStub
						.answering(
								GraphQlStub.sections(null, rules, null, true)
										.replace(
												"\"mq\": {",
												"\"mq\": " + answer
														+ ", \"_\": {"
										)
						)
		);
	}

	/** Leaves main alone for {@code reason} and deletes dev. */
	private void keepsMainAlone(String reason) throws Exception {
		WireMock.resetAllRequests();
		stubFor(delete(anyUrl()).willReturn(noContent()));

		assertThat(check(Map.of(), true).fixReports()).hasSize(2)
				.anySatisfy(report -> {
					assertThat(report.path())
							.isEqualTo("branch_protection.main");
					assertThat(report.outcome())
							.isEqualTo(CheckResult.Outcome.LEFT_ALONE);
					assertThat(report.reason()).contains(reason);
				});
		assertThat(writes()).containsExactly(
				"DELETE /repos/acme/widget/branches/dev/protection"
		);
	}

	private static final String MAIN_AND_DEV = rule("main", "main") + ","
			+ rule("dev", "dev");

	/** GitHub's own settings show it, and neither API's protection does. */
	@Test
	void aMergeQueueNoRulesetExplainsKeepsTheDefaultBranchsProtection()
			throws Exception {
		stubQueue(MAIN_AND_DEV, "{\"id\": \"MQ_1\"}", "DELETION");

		keepsMainAlone(
				"no config could recreate it: GitHub's REST API lacks " + QUEUE
						+ "; delete it in the branch's settings on GitHub if you do not want it"
						+ MOVE_QUEUE
		);
		verify(1, postRequestedFor(urlPathEqualTo("/graphql")));

		check(differing(), true);
		assertThat(writes()).contains("PUT " + REST_MAIN);
	}

	@Test
	void aMergeQueueIsNamedBesideWhatElseRestLacks() throws Exception {
		stubQueue(
				main(BOTH_ON) + "," + rule("dev", "dev"),
				"{\"id\": \"MQ_1\"}"
		);

		keepsMainAlone(
				"its required deployments (prod, staging) and its list of who may bypass the force-push block (entries: 2) and its merge queue;"
		);
		assertThat(check(Map.of(), true).fixReports()).noneSatisfy(
				report -> assertThat(report.reason()).contains(MOVE_QUEUE)
		);
	}

	@Test
	void aMergeQueueFromARulesetKeepsNothing() throws Exception {
		for (String queue : List.of("null", "{\"id\": \"MQ_1\"}")) {
			WireMock.resetAllRequests();
			stubQueue(MAIN_AND_DEV, queue, "DELETION", "MERGE_QUEUE");

			check(Map.of(), true);

			assertThat(writes()).as(queue).contains("DELETE " + REST_MAIN);
		}
	}

	/** It may be on the default branch, so only that one's rule stays. */
	@ParameterizedTest
	@ValueSource(
			strings = { "null", "{}",
					"{\"mergeQueue\": {\"id\": \"MQ_1\"}, \"defaultBranchRef\": null}",
					"{\"mergeQueue\": {\"id\": \"MQ_1\"}, \"defaultBranchRef\": {\"rules\": null}}",
					"{\"mergeQueue\": {\"id\": \"MQ_1\"}, \"defaultBranchRef\": {\"rules\": {\"pageInfo\": {\"hasNextPage\": true}, \"nodes\": []}}}" }
	)
	void anUnknownMergeQueueKeepsTheDefaultBranchsProtection(String answer)
			throws Exception {
		stubQueueAnswer(MAIN_AND_DEV, answer);

		keepsMainAlone(QUEUE_UNREAD);

		assertThat(check(protections("main", "dev"), false).diffs()).isEmpty();
	}

	/**
	 * A null beside an error may mean that GitHub gave up on it, unless the
	 * error is about the token's rights to something else.
	 */
	@Test
	void noMergeQueueBesideAnErrorIsAnAnswerOnlyIfTheErrorIsARefusal()
			throws Exception {
		String body = GraphQlStub.sections(null, MAIN_AND_DEV, null, true);
		String error = "{\"errors\": [{%s\"path\": [\"%s\"], \"message\": \"No way\"}], \"data\"";
		stubFor(delete(anyUrl()).willReturn(noContent()));
		stubFor(
				GraphQlStub.answering(
						body.replace(
								"{\"data\"",
								error.formatted(
										"\"type\": \"FORBIDDEN\", ",
										"co"
								)
						)
				)
		);
		check(Map.of(), true);
		assertThat(writes()).contains("DELETE " + REST_MAIN);

		for (String alias : List.of("co", "mq")) {
			stubFor(
					GraphQlStub.answering(
							body.replace(
									"{\"data\"",
									error.formatted("", alias)
							)
					)
			);
			keepsMainAlone(QUEUE_UNREAD);
		}
	}

	/** Off, the environments still listed are required by nobody. */
	@Test
	void aProtectionWithoutWhatRestLacksIsStillWritten() throws Exception {
		stubRules(main("\"requiredDeploymentEnvironments\": [\"prod\"]"));

		check(Map.of(), true);
		assertThat(writes()).containsExactly(
				"DELETE /repos/acme/widget/branches/main/protection"
		);

		check(differing(), true);
		assertThat(writes())
				.contains("PUT /repos/acme/widget/branches/main/protection");
	}

	/**
	 * It costs the deletion, and neither the comparison nor an update, which
	 * keeps what GitHub did not show.
	 */
	@ParameterizedTest
	@ValueSource(
			strings = { "null", "{\"branchProtectionRules\": {\"nodes\": []}}",
					"{\"branchProtectionRules\": {\"nodes\": [null]}}",
					"{\"branchProtectionRules\": {\"nodes\": [{\"pattern\": \"main\", \"requiresDeployments\": null, \"bypassForcePushAllowances\": {\"totalCount\": 0}}]}}",
					"{\"branchProtectionRules\": {\"nodes\": [{\"pattern\": \"main\", \"requiresDeployments\": false, \"bypassForcePushAllowances\": null}]}}" }
	)
	void withoutAnAnswerAboutWhatRestLacksNothingIsDeleted(String answer)
			throws Exception {
		stubFor(
				GraphQlStub.answering(
						GraphQlStub
								.sections(
										null,
										rule("main", "main"),
										null,
										true
								)
								.replace(
										"\"bx\": {",
										"\"bx\": " + answer + ", \"_\": {"
								)
				)
		);
		String unread = "GitHub did not show whether it has required deployments or a list of who may bypass the force-push block, which its REST API lacks: ";

		assertThat(check(protections("main"), false).diffs()).isEmpty();
		assertThat(check(differing(), false).diffs()).contains(WANTS_ADMINS);

		assertThat(check(Map.of(), true).fixReports()).singleElement()
				.satisfies(report -> {
					assertThat(report.outcome())
							.isEqualTo(CheckResult.Outcome.LEFT_ALONE);
					assertThat(report.reason()).startsWith(
							"drifty cannot tell whether a config could recreate it: "
									+ unread
					).doesNotEndWith(": ");
				});
		assertThat(writes()).isEmpty();

		differingIsWritten();
	}

	/**
	 * REST answers {@code allow_force_pushes: true} for a protection with a
	 * bypass list, also after a PUT that sent false (tried on 2026-12-28).
	 * GraphQL says false. The check without an app has drifty ask REST at all.
	 */
	@Test
	void aBypassListIsNotTakenForAllowedForcePushes() throws Exception {
		stubRules(
				main(
						FORCE_PUSHERS
								+ ", \"requiresStatusChecks\": true, \"requiredStatusChecks\": [{\"context\": \"ci\", \"app\": null}]"
				)
		);
		String rest = """
				{"allow_force_pushes": {"enabled": true},
				 "required_status_checks": {"strict": false, "checks": [
				  {"context": "ci", "app_id": 99}
				]}}
				""";
		stubFor(get(urlPathEqualTo(REST_MAIN)).willReturn(okJson(rest)));
		stubFor(put(urlPathEqualTo(REST_MAIN)).willReturn(okJson(rest)));
		var wanted = mainRequiring(Desired.statusCheck("ci"));

		assertThat(check(wanted, false).diffs()).isEmpty();
		assertThat(
				check(
						Map.of(
								"main",
								wanted.get("main").withEnforceAdmins(true)
						),
						true
				).fixReports()
		).singleElement().matches(CheckResult.FixReport::fixed);
		verify(2, getRequestedFor(urlPathEqualTo(REST_MAIN)));
		verify(
				1,
				putRequestedFor(urlPathEqualTo(REST_MAIN)).withRequestBody(
						matchingJsonPath(
								"$.allow_force_pushes",
								equalTo("false")
						)
				)
		);
	}

	// ─── Lists GitHub cuts off
	// ──────────────────────────────────────────

	/**
	 * Whether an unlisted branch belongs to the pattern rule or is unprotected
	 * decides between leaving it alone and writing to it, so GitHub is asked.
	 */
	@Test
	void aDeclaredBranchBeyondTheListedMatchesIsAskedAbout() throws Exception {
		stubCutOff(
				"matchingRefs",
				rule("release/*", "release/1") + "," + rule("unreleased/*")
						+ "," + rule("main", "main")
		);
		stubFor(ruleQuery().willReturn(okJson("""
				{"data": {"repository": {
				  "b0": {"branchProtectionRule": {"pattern": "release/*"}},
				  "b1": {"branchProtectionRule": null, "refUpdateRule": null},
				  "b2": null,
				  "b3": null
				}}}
				""")));

		assertThat(
				check(
						protections(
								"release/9",
								"topic",
								"unborn",
								"unreleased/1",
								"main"
						),
						false
				).diffs()
		).containsExactlyInAnyOrder(
				RELEASE_RULE,
				RELEASE_1.replace("release/1", "release/9"),
				RELEASE_RULE.replace("release/*", "unreleased/*"),
				RELEASE_3.replace("release/", "unreleased/")
						.replace("/3", "/1"),
				"branch_protection.topic: missing",
				"branch_protection.unborn: the branch does not exist, so GitHub's REST API cannot protect it. Create the branch, or take it out of the config"
		);
		verify(
				1,
				postRequestedFor(urlPathEqualTo("/graphql")).withRequestBody(
						containing(
								"b0: ref(qualifiedName: \\\"refs/heads/release/9\\\")"
						)
				)
						.withRequestBody(
								containing(
										"b2: ref(qualifiedName: \\\"refs/heads/unborn\\\")"
								)
						)
						.withRequestBody(notContaining("refs/heads/main"))
		);
	}

	@Test
	void nothingMoreIsAskedWhenEveryDeclaredBranchIsAccountedFor()
			throws Exception {
		stubCutOff(
				"matchingRefs",
				rule("release/*", "release/1") + "," + rule("main", "main")
		);

		check(protections("release/1", "main", "hotfix/*"), false);
		check(Map.of(), false);

		verify(2, postRequestedFor(urlPathEqualTo("/graphql")));
	}

	@Test
	void aFailedQuestionFailsTheCheck() throws Exception {
		stubCutOff("matchingRefs", rule("release/*", "release/1"));
		stubFor(ruleQuery().willReturn(okJson("""
				{"data": {"repository": null},
				 "errors": [{"path": ["repository"], "message": "No way"}]}
				""")));

		assertThat(check(protections("release/9"), true).error())
				.contains("No way");
		assertThat(writes()).isEmpty();
	}

	private static final String LACKS = "branch_protection: ERROR (GitHub's GraphQL answer lacks ";

	/** Taken for empty, it would have --fix write, or delete {@code ""}. */
	@Test
	void anIncompleteAnswerFailsTheGroup() throws Exception {
		for (String rules : List.of("null", "{}")) {
			stubRules(rules);
			assertThat(check(protections("main"), true).groupErrors()).as(rules)
					.singleElement()
					.asString()
					.startsWith(LACKS);
		}

		stubCutOff("matchingRefs", rule("release/*", "release/1"));
		stubFor(
				ruleQuery()
						.willReturn(okJson("{\"data\": {\"repository\": {}}}"))
		);
		assertThat(check(protections("release/9"), true).groupErrors())
				.singleElement()
				.asString()
				.startsWith(LACKS);
		assertThat(writes()).isEmpty();
	}

	/** Beyond the cut may be a rule the config would create or delete. */
	@Test
	void moreRulesThanGitHubListsFailTheCheck() throws Exception {
		stubCutOff("branchProtectionRules", rule("main", "main"));

		assertThat(check(Map.of(), true).error()).isEqualTo(
				"the repository has more than 100 classic protection rules, and drifty reads only the first 100. Leave branch_protection out through managed"
		);
		assertThat(writes()).isEmpty();
	}

	/** The PUT replaces the whole list, so an unread rest would be dropped. */
	@Test
	void moreActorsThanGitHubListsFailTheCheck() throws Exception {
		for (String list : List.of(
				"pushAllowances",
				"reviewDismissalAllowances",
				"bypassPullRequestAllowances"
		)) {
			String withActors = rule("main", "main").replace(
					"{\"pattern\"",
					"{\"" + list + "\": {\"nodes\": []}, \"pattern\""
			);
			stubCutOff(list, withActors);

			assertThat(check(Map.of(), true).error()).as(list)
					.isEqualTo(
							"the classic protection rule for main names more than 100 actors in one list, and drifty reads only the first 100. Leave branch_protection out through managed"
					);

			// Nothing about a rule for a pattern is written, so who it names
			// does not matter.
			stubCutOff(list, withActors.replace("main", "release/*"));
			assertThat(check(Map.of(), true).diffs()).as(list)
					.containsExactly(RELEASE_RULE);
		}
		assertThat(writes()).isEmpty();
	}

	// ─── Apps GitHub does not name
	// ──────────────────────────────────────────

	private static final String REST_MAIN = "/repos/acme/widget/branches/main/protection";

	private static String requiring(String app, String rule) {
		return rule.replace("{\"pattern\"", """
				{"requiresStatusChecks": true,
				 "requiredStatusChecks": [{"context": "ci", "app": %s}],
				 "pattern\"""".formatted(app));
	}

	private static void stubRestApp(String appId) {
		stubFor(get(urlPathEqualTo(REST_MAIN)).willReturn(okJson("""
				{"required_status_checks": {"strict": false, "checks": [
				  {"context": "ci", "app_id": %s}
				]}}
				""".formatted(appId))));
	}

	private static Map<String, Drifty.BranchProtection> mainRequiring(
			Drifty.StatusCheck check
	) {
		return Map.of(
				"main",
				Desired.branchProtection()
						.withRequiredStatusChecks(List.of(check))
		);
	}

	/**
	 * GraphQL's null may be any app, or one the token may not see. Taken for
	 * any, the next fix of anything else would open the check to every app.
	 */
	@Test
	void anAppOnlyRestNamesIsKept() throws Exception {
		stubRules(requiring("null", rule("main", "main")));

		for (var app : Map.of("99", "99", "null", "-1").entrySet()) {
			WireMock.resetAllRequests();
			stubRestApp(app.getKey());
			var wanted = mainRequiring(Desired.statusCheck("ci"));
			assertThat(check(wanted, false).diffs()).isEmpty();

			check(
					Map.of("main", wanted.get("main").withEnforceAdmins(true)),
					true
			);

			verify(
					1,
					putRequestedFor(urlPathEqualTo(REST_MAIN)).withRequestBody(
							matchingJsonPath(
									"$.required_status_checks.checks[0].app_id",
									equalTo(app.getValue())
							)
					)
			);
		}
	}

	@Test
	void aDeclaredAppIsComparedWithTheOneRestNames() throws Exception {
		stubRules(requiring("null", rule("main", "main")));
		stubRestApp("99");

		assertThat(
				check(mainRequiring(Desired.statusCheck("ci", 99L)), false)
						.diffs()
		).isEmpty();
		assertThat(
				check(mainRequiring(Desired.statusCheck("ci", -1L)), false)
						.diffs()
		).containsExactly(
				"branch_protection.main.required_status_checks missing: [ci], extra: [ci:99]"
		);
	}

	/** GitHub answers 404 to a token that may not see the protection, too. */
	@Test
	void withoutRestsAnswerNothingIsWritten() throws Exception {
		stubRules(requiring("null", rule("main", "main")));

		for (int status : List.of(403, 404)) {
			stubFor(
					get(urlPathEqualTo(REST_MAIN))
							.willReturn(aResponse().withStatus(status))
			);
			assertThat(
					check(mainRequiring(Desired.statusCheck("ci")), true)
							.error()
			).startsWith("HTTP " + status);
		}
		assertThat(writes()).isEmpty();
	}

	/** REST knows no branch that does not exist, and none is written there. */
	@Test
	void restIsAskedOnlyWhereTheAppIsOpen() throws Exception {
		stubRules(requiring("null", rule("main")));
		check(mainRequiring(Desired.statusCheck("ci")), false);
		stubRules(requiring("{\"databaseId\": 99}", rule("main", "main")));
		check(mainRequiring(Desired.statusCheck("ci")), false);

		verify(0, getRequestedFor(urlPathEqualTo(REST_MAIN)));
	}

	/** Neither after one another nor after the question about release/9. */
	@Test
	void restIsAskedAboutEveryBranchAtOnce() throws Exception {
		int delay = 500;
		stubCutOff(
				"matchingRefs",
				requiring("null", rule("main", "main")) + ","
						+ requiring("null", rule("dev", "dev")) + ","
						+ requiring("null", rule("next", "next")) + ","
						+ rule("release/*", "release/1")
		);
		stubFor(
				ruleQuery().willReturn(
						okJson(
								"{\"data\": {\"repository\": {\"b0\": {\"branchProtectionRule\": {\"pattern\": \"release/*\"}}}}}"
						).withFixedDelay(delay)
				)
		);
		stubFor(
				get(urlPathMatching("/repos/acme/widget/branches/.*"))
						.willReturn(okJson("""
								{"required_status_checks": {"strict": false,
								 "checks": [{"context": "ci", "app_id": 99}]}}
								""").withFixedDelay(delay))
		);

		assertThat(check(protections("release/9"), false).error()).isNull();

		var sent = WireMock.getAllServeEvents()
				.stream()
				.map(ServeEvent::getRequest)
				.filter(
						request -> request.getUrl().contains("/branches/")
								|| request.getBodyAsString()
										.contains("ref(qualifiedName")
				)
				.mapToLong(request -> request.getLoggedDate().getTime())
				.summaryStatistics();
		assertThat(sent.getCount()).isEqualTo(4);
		assertThat(sent.getMax() - sent.getMin()).isLessThan(delay);
	}

	// ─── Rules GitHub withholds
	// ──────────────────────────────────────────

	/**
	 * Taken for "no rules", an undeclared rule goes unmentioned and a declared
	 * one looks missing.
	 */
	@Test
	void rulesGitHubWithholdsFailTheCheck() throws Exception {
		// The default branch need not be among the first hundred.
		stubFor(
				GraphQlStub.answering(
						GraphQlStub.sections(null, null, null, true)
								.replace(
										"\"defaultBranchRef\": null",
										"\"defaultBranchRef\": " + GraphQlStub
												.branch("main", "main")
								)
				)
		);
		for (var desired : List.of(
				Map.<String, Drifty.BranchProtection>of(),
				protections("main")
		)) {
			for (boolean fix : List.of(false, true)) {
				CheckResult.Entry entry = check(desired, fix);
				assertThat(entry.error()).isEqualTo(
						"GitHub protects main with a classic rule for main but does not show the rule to this token. That takes admin access to the repository, and of a fine-grained token or a GitHub App the Administration permission. Or leave branch_protection out through managed"
				);
				assertThat(entry.fixReports()).isEmpty();
			}
		}
		assertThat(writes()).isEmpty();
	}

	@Test
	void aWithheldPatternRuleOverAnotherBranchFailsTheCheck() throws Exception {
		stubBranches(
				null,
				GraphQlStub.branch("main", null),
				GraphQlStub.branch("release/1", "release/*")
		);

		assertThat(check(Map.of(), true).error()).startsWith(
				"GitHub protects release/1 with a classic rule for release/* but"
		);
		assertThat(writes()).isEmpty();
	}

	/** An admin's token sees the rule in both places. */
	@Test
	void aRuleGitHubShowsIsNotWithheld() throws Exception {
		stubBranches(rule("main", "main"), GraphQlStub.branch("main", "main"));

		assertThat(check(protections("main"), false).diffs()).isEmpty();
		verify(1, postRequestedFor(urlPathEqualTo("/graphql")));
	}

	/** The branch has a rule, and the one GitHub shows is for a pattern. */
	@Test
	void aPatternRuleGitHubShowsIsNotWithheld() throws Exception {
		stubBranches(
				rule("release/*", "release/1"),
				GraphQlStub.branch("main", null),
				GraphQlStub.branch("release/1", "release/*")
		);

		CheckResult.Entry entry = check(Map.of(), false);

		assertThat(entry.error()).isNull();
		assertThat(entry.diffs()).containsExactly(RELEASE_RULE);
	}

	@Test
	void anUnprotectedRepositoryIsStillProtected() throws Exception {
		stubBranches(null, GraphQlStub.branch("main", null));

		assertThat(check(Map.of(), false).diffs()).isEmpty();
		assertThat(check(protections("main"), false).fixPreview())
				.containsExactly("branch_protection");
		verify(2, postRequestedFor(urlPathEqualTo("/graphql")));
	}

	/** Only beside no rules does it matter what GitHub says of the branches. */
	@Test
	void anUnreadableBranchListFailsOnlyWithoutRules() throws Exception {
		for (String rules : List.of("", rule("main", "main"))) {
			stubFor(
					GraphQlStub.answering(
							GraphQlStub.sections(null, rules, null, true)
									.replace(
											"{\"data\"",
											"{\"errors\": [{\"path\": [\"br\", \"refs\"], \"message\": \"No way\"}], \"data\""
									)
					)
			);
			String error = check(Map.of(), false).error();
			if (rules.isEmpty()) {
				assertThat(error).isEqualTo(
						"Cannot tell whether GitHub hides classic protection rules, because it did not list the branches: No way. A fine-grained token or a GitHub App needs the Contents permission for that. Or leave branch_protection out through managed"
				);
			} else {
				assertThat(error).isNull();
			}
		}
	}

	/** One question, and only about declared branches. */
	@Test
	void aDeclaredBranchBeyondTheFirstHundredIsAskedAbout() throws Exception {
		stubFor(
				GraphQlStub.answering(
						GraphQlStub.cutOff(
								"refs",
								GraphQlStub.branches(
										GraphQlStub.sections(
												null,
												null,
												null,
												true
										),
										GraphQlStub.branch("main", null)
								)
						)
				)
		);
		check(Map.of(), false);
		verify(1, postRequestedFor(urlPathEqualTo("/graphql")));

		stubFor(ruleQuery().willReturn(okJson("""
				{"data": {"repository": {"b0": {
				  "branchProtectionRule": null,
				  "refUpdateRule": {"pattern": "v*"}
				}}}}
				""")));
		assertThat(check(protections("v1"), true).error()).startsWith(
				"GitHub protects v1 with a classic rule for v* but"
		);

		stubFor(ruleQuery().willReturn(okJson("""
				{"data": {"repository": {"b0": {
				  "branchProtectionRule": null, "refUpdateRule": null
				}}}}
				""")));
		assertThat(check(protections("v1"), false).diffs())
				.containsExactly("branch_protection.v1: missing");
		assertThat(writes()).isEmpty();
	}

	private static void stubBranches(String rules, String... branches) {
		stubFor(
				GraphQlStub.answering(
						GraphQlStub.branches(
								GraphQlStub.sections(null, rules, null, true),
								branches
						)
				)
		);
	}

	private static Map<String, Drifty.BranchProtection> protections(
			String... branches
	) {
		var out = new java.util.LinkedHashMap<String, Drifty.BranchProtection>();
		for (String branch : branches) {
			out.put(branch, Desired.branchProtection());
		}
		return out;
	}

	private static void stubCutOff(String list, String rules) {
		stubFor(
				GraphQlStub.answering(
						GraphQlStub.cutOff(
								list,
								GraphQlStub.sections(null, rules, null, true)
						)
				)
		);
	}

	/** The query that names single branches, not the one for everything. */
	private static MappingBuilder ruleQuery() {
		return post(urlPathEqualTo("/graphql")).atPriority(1)
				.withRequestBody(containing("ref(qualifiedName"));
	}

	private CheckResult.Entry check(
			Map<String, Drifty.BranchProtection> protections,
			boolean fix
	) throws Exception {
		return new RepositoryChecker(client, fix).check(
				"acme",
				List.of(
						MAPPER.readValue(
								"{\"name\": \"widget\", \"archived\": false, \"visibility\": \"public\"}",
								RepositorySummaryResponse.class
						)
				),
				List.of(
						Desired.repository("widget")
								.withManaged(
										new Drifty.Managed(
												Drifty.ManageMode.ONLY,
												List.of(
														Drifty.GroupName.BRANCH_PROTECTION
												)
										)
								)
								.withBranchProtections(protections)
				)
		).getFirst();
	}

	private static void stubRules(String nodes) {
		stubFor(
				GraphQlStub.answering(
						GraphQlStub.sections(null, nodes, null, true)
				)
		);
	}

	private static String rule(String pattern, String... branches) {
		var refs = java.util.Arrays.stream(branches)
				.map("{\"name\": \"%s\"}"::formatted)
				.toList();
		return "{\"pattern\": \"" + pattern
				+ "\", \"matchingRefs\": {\"nodes\": " + refs + "}}";
	}

	/** Everything sent that is neither a read nor the GraphQL query. */
	private static List<String> writes() {
		return WireMock.getAllServeEvents()
				.stream()
				.map(event -> (LoggedRequest) event.getRequest())
				.filter(
						request -> !"GET".equals(request.getMethod().getName())
								&& !"/graphql".equals(request.getUrl())
				)
				.map(request -> request.getMethod() + " " + request.getUrl())
				.toList();
	}

}
