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
import java.util.stream.LongStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.pkl.Drifty.ActionsPolicyEvent;
import io.github.arlol.githubcheck.testsupport.ActionsPoliciesServer;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;

/**
 * A repository's Actions policies, checked and fixed against a GitHub that
 * keeps them and says after each write what {@code pull_request_target} starts.
 */
class RepositoryActionsPoliciesTest {

	private static final String CI = ".github/workflows/ci.yaml";
	private static final String LABEL = ".github/workflows/label.yaml";
	private static final String RELEASE = ".github/workflows/release.yaml";

	private static final String GUARD = "drifty: blocks pull_request_target during --fix";

	private static final String LIST = "GET ?per_page=100&has_parents=false";

	private static final String ONLY_PUSH = """
			"rules": [{"type": "restrict_action_events",
			  "parameters": {"allowed_events": ["push"]}}]""";
	private static final String LOCKFILE = """
			"enforcement": "active", "rules": [{"type": "require_lockfile"}]""";
	private static final String UNKNOWN = "{\"type\": \"brand_new\"}";
	private static final String ACTORS = """
			{"type": "restrict_actions_actors", "parameters":
			  {"allowed_actors": [{"id": 1, "type": "User"}]}}""";

	private static final ActionsPoliciesServer GITHUB = new ActionsPoliciesServer();

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(GITHUB))
			.build();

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
	void undeclaredPoliciesSendNothingAndStay() throws Exception {
		GITHUB.has("ci", active(ONLY_PUSH));

		assertThat(run(true, null).status()).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
	}

	@Test
	void aPolicyAsDeclaredIsNoDrift() throws Exception {
		GITHUB.has("ci", active(ONLY_PUSH));

		assertThat(run(true, Map.of("ci", events(ActionsPolicyEvent.PUSH))))
				.extracting(CheckResult.Entry::status)
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).containsExactly(LIST, "GET /1");
	}

	@Test
	void aMissingPolicyIsCreatedWholeAndConverges() throws Exception {
		var declared = Map.of(
				"everything",
				events(ActionsPolicyEvent.PUSH, ActionsPolicyEvent.PULL_REQUEST)
						.withRequireLockfile(true)
						.withExcludeWorkflows(List.of(RELEASE)),
				"releases",
				events(ActionsPolicyEvent.RELEASE)
						.withIncludeWorkflows(List.of(RELEASE))
		);

		var checked = run(false, declared);
		assertThat(checked.diffs()).containsExactly(
				"actions_policies.everything: missing",
				"actions_policies.releases: missing"
		);
		assertThat(checked.fixPreview()).containsExactly("actions_policies");

		assertThat(failures(run(true, declared))).isEmpty();
		assertThat(GITHUB.names())
				.containsExactlyInAnyOrder("everything", "releases");
		var everything = GITHUB.policy("everything");
		assertThat(everything.path("enforcement").asText()).isEqualTo("active");
		assertThat(everything.path("conditions").toString()).isEqualTo(
				"{\"workflow_path\":{\"include\":[\"~ALL\"],\"exclude\":[\""
						+ RELEASE + "\"]}}"
		);
		assertThat(everything.path("rules").toString()).isEqualTo(
				"[{\"type\":\"restrict_action_events\",\"parameters\":{\"allowed_events\":[\"push\",\"pull_request\"]}},{\"type\":\"require_lockfile\"}]"
		);
		assertThat(run(false, declared).diffs()).isEmpty();
	}

	@Test
	void everyFieldThatDiffersIsReportedAndConverges() throws Exception {
		GITHUB.has("all", active(ONLY_PUSH));
		GITHUB.has("one", """
				"enforcement": "disabled",
				"conditions": {"workflow_path":
				  {"include": [".github/workflows/x.yml"], "exclude": []}},
				"rules": [{"type": "require_lockfile"}]""");
		var declared = Map.of(
				"all",
				events(ActionsPolicyEvent.PUSH),
				"one",
				events(ActionsPolicyEvent.PUSH, ActionsPolicyEvent.RELEASE)
						.withExcludeWorkflows(List.of(LABEL))
		);

		assertThat(run(false, declared).diffs()).containsExactly(
				"actions_policies.one.enforcement: want=active got=disabled",
				"actions_policies.one.include_workflows missing: [~ALL], extra: [.github/workflows/x.yml]",
				"actions_policies.one.exclude_workflows missing: [" + LABEL
						+ "]",
				"actions_policies.one.allowed_events: want=[push, release] got=any",
				"actions_policies.one.require_lockfile: want=false got=true"
		);
		assertThat(failures(run(true, declared))).isEmpty();
		assertThat(GITHUB.writes()).containsExactly("PUT /2 one");
		assertThat(run(false, declared).diffs()).isEmpty();
	}

	@Test
	void eventsAreComparedWhateverTheirOrder() throws Exception {
		GITHUB.has("ci", active("""
				"rules": [{"type": "restrict_action_events",
				  "parameters": {"allowed_events": ["push", "release"]}}]"""));

		assertThat(
				run(
						false,
						Map.of(
								"ci",
								events(
										ActionsPolicyEvent.RELEASE,
										ActionsPolicyEvent.PULL_REQUEST
								)
						)
				).diffs()
		).containsExactly(
				"actions_policies.ci.allowed_events missing: [pull_request], extra: [push]"
		);
	}

	@ParameterizedTest
	@ValueSource(strings = { "Café", "CAFE" })
	void aNameInAnotherCaseIsRenamed(String name) throws Exception {
		GITHUB.has(name, active(ONLY_PUSH));
		var declared = Map.of("cafe", events(ActionsPolicyEvent.PUSH));

		assertThat(run(false, declared).diffs()).containsExactly(
				"actions_policies.cafe.name: want=cafe got=" + name
		);
		assertThat(failures(run(true, declared))).isEmpty();
		assertThat(GITHUB.writes()).containsExactly("PUT /1 cafe");
		assertThat(run(false, declared).diffs()).isEmpty();
	}

	@Test
	void anEmptyDeclarationDeletesThePoliciesAndSaysWhatTheyWere()
			throws Exception {
		GITHUB.has("old", active(ONLY_PUSH));
		GITHUB.has("lock", LOCKFILE);
		String old = "active, for every workflow; events: push";
		String lock = "active, for every workflow; requires a lockfile";

		assertThat(run(false, Map.of()).diffs()).containsExactly(
				"actions_policies.old: extra (should not exist): " + old,
				"actions_policies.lock: extra (should not exist): " + lock
		);
		assertThat(run(true, Map.of()).fixReports())
				.extracting(CheckResult.FixReport::message)
				.containsExactly(
						"actions_policies.old: FIXED (deleted " + old + ")",
						"actions_policies.lock: FIXED (deleted " + lock + ")"
				);
		assertThat(GITHUB.names()).isEmpty();
	}

	@Test
	void nothingIsDeletedAfterAFailedWrite() throws Exception {
		GITHUB.has("old", active(ONLY_PUSH));
		GITHUB.refuse((method, _) -> "POST".equals(method));

		assertThat(
				failures(
						run(true, Map.of("ci", events(ActionsPolicyEvent.PUSH)))
				)
		).satisfiesExactly(
				message -> assertThat(message)
						.startsWith("actions_policies.ci: FAILED")
						.contains("HTTP 500 creating Actions policy ci"),
				message -> assertThat(message)
						.startsWith("actions_policies.old: FAILED")
						.contains(
								"not deleted while these differ from the config: actions_policies.ci (see their own lines)"
						)
		);
		assertThat(GITHUB.names()).containsExactly("old");
	}

	@Test
	void aFailedDeleteNamesWhatItWas() throws Exception {
		GITHUB.has("old", LOCKFILE);
		GITHUB.refuse((method, _) -> "DELETE".equals(method));

		assertThat(failures(run(true, Map.of()))).singleElement()
				.asString()
				.contains(
						"HTTP 500 deleting Actions policy 1",
						"it was active, for every workflow; requires a lockfile"
				);
	}

	/** Neither may be written: a PUT would drop the rule. */
	@Test
	void aPolicyWithARuleTheConfigCannotDeclareIsLeftAlone() throws Exception {
		GITHUB.has("mine", """
				"enforcement": "disabled", "rules": [%s]""".formatted(UNKNOWN));
		GITHUB.has("theirs", """
				"enforcement": "active",
				"rules": [{"type": "brand_new"}]""");
		var declared = Map
				.of("mine", Desired.actionsPolicy().withRequireLockfile(true));

		var checked = run(false, declared);
		assertThat(checked.diffs()).containsExactly(
				"actions_policies.mine.enforcement: want=active got=disabled",
				"actions_policies.mine.require_lockfile: want=true got=false",
				"actions_policies.mine.rules extra: [brand_new]",
				"actions_policies.theirs: extra (should not exist): active, for every workflow; has the rule brand_new"
		);
		assertThat(checked.fixPreview()).isEmpty();
		assertThat(failures(run(true, declared))).hasSize(4)
				.allMatch(m -> m.contains("drifty leaves the policy alone"));
		assertThat(GITHUB.writes()).isEmpty();
	}

	/** A PUT would drop one of them, and no config could bring both back. */
	@Test
	void aPolicyWithTwoRulesOfATypeIsLeftAlone() throws Exception {
		String two = """
				"enforcement": "active", "rules": [
				  {"type": "restrict_action_events",
				   "parameters": {"allowed_events": ["pull_request"]}},
				  {"type": "restrict_action_events",
				   "parameters": {"allowed_events": ["push"]}}]""";
		GITHUB.has("mine", two);
		GITHUB.has("theirs", two);
		var declared = Map.of("mine", events(ActionsPolicyEvent.PUSH));

		var checked = run(false, declared);
		assertThat(checked.diffs()).containsExactly(
				"actions_policies.mine.rules extra: [two rules of type restrict_action_events]",
				"actions_policies.theirs: extra (should not exist): active, for every workflow; events: push; has two rules of type restrict_action_events"
		);
		assertThat(checked.fixPreview()).isEmpty();
		assertThat(failures(run(true, declared))).hasSize(2)
				.allMatch(
						m -> m.contains(
								"a config cannot declare two rules of type restrict_action_events, so drifty leaves the policy alone"
						)
				);
		assertThat(GITHUB.writes()).isEmpty();
	}

	@Test
	void whoMayStartWorkflowsIsComparedAndConverges() throws Exception {
		GITHUB.has("mine", active("\"rules\": [" + ACTORS + "]"));
		var declared = Map.of("mine", actors(1, 7), "new", actors(1));

		assertThat(run(false, declared).diffs()).containsExactlyInAnyOrder(
				"actions_policies.mine.allowed_actors missing: [User:7]",
				"actions_policies.new: missing"
		);
		assertThat(failures(run(true, declared))).isEmpty();
		assertThat(GITHUB.policy("mine").path("rules").toString()).isEqualTo(
				"[{\"type\":\"restrict_actions_actors\",\"parameters\":{\"allowed_actors\":[{\"id\":1,\"type\":\"User\"},{\"id\":7,\"type\":\"User\"}]}}]"
		);
		assertThat(run(false, declared).diffs()).isEmpty();
	}

	/** A config older than allowedActors must not lift such a limit. */
	@Test
	void aLimitTheConfigDoesNotMentionIsReportedAndStays() throws Exception {
		GITHUB.has("mine", active("\"rules\": [" + ACTORS + "]"));
		GITHUB.has("old", active("\"rules\": [" + ACTORS + "]"));
		var declared = Map
				.of("mine", Desired.actionsPolicy().withRequireLockfile(true));

		CheckResult.Entry checked = run(false, declared);
		assertThat(checked.diffs()).containsExactly(
				"actions_policies.mine.require_lockfile: want=true got=false",
				"actions_policies.mine.allowed_actors: want=any got=[User:1]",
				"actions_policies.old: extra (should not exist): active, for every workflow; actors: User:1"
		);
		assertThat(checked.fixPreview()).isEmpty();
		assertThat(failures(run(true, declared))).isNotEmpty()
				.allSatisfy(
						message -> assertThat(message)
								.contains("declare its allowedActors")
				);
		assertThat(GITHUB.writes()).isEmpty();
	}

	/** The rest of the policy is written, and the declared list with it. */
	@Test
	void aDeclaredLimitLetsTheRestOfThePolicyBeWritten() throws Exception {
		GITHUB.has("mine", active("\"rules\": [" + ACTORS + "]"));
		var declared = Map.of("mine", actors(1).withRequireLockfile(true));

		assertThat(failures(run(true, declared))).isEmpty();
		assertThat(GITHUB.policy("mine").path("rules").toString())
				.contains("restrict_actions_actors", "require_lockfile");
		assertThat(run(false, declared).diffs()).isEmpty();
	}

	/**
	 * The event is open here, but only for one user. If the policy that is to
	 * block it cannot be written, a longer list would open it to one more.
	 */
	@Test
	void anOpenEventIsNotOpenedToMorePeople() throws Exception {
		GITHUB.has("lifts", "\"enforcement\": \"disabled\", " + ONLY_PUSH);
		GITHUB.has("mine", active("\"rules\": [" + ACTORS + "]"));
		GITHUB.refuse((method, _) -> "POST".equals(method));

		assertThat(
				failures(
						run(
								true,
								Map.of(
										"block",
										events(ActionsPolicyEvent.PUSH),
										"mine",
										actors(1, 7)
								)
						)
				)
		).anySatisfy(
				message -> assertThat(message)
						.startsWith(
								"actions_policies.mine.allowed_actors: FAILED"
						)
						.contains("would then let pull_request_target start")
		);
		assertThat(GITHUB.policy("mine").toString())
				.contains("restrict_actions_actors")
				.doesNotContain("7");
	}

	/** A list for one workflow is no less of a limit there. */
	@Test
	void norForTheOneWorkflowAListIsFor() throws Exception {
		GITHUB.has("lifts", "\"enforcement\": \"disabled\", " + ONLY_PUSH);
		GITHUB.has(
				"mine",
				active(
						"\"rules\": [" + ACTORS + "], "
								+ """
										"conditions": {"workflow_path": {"include": ["%s"], "exclude": []}}
										"""
										.formatted(LABEL)
				)
		);
		GITHUB.refuse((method, _) -> "POST".equals(method));

		assertThat(
				failures(
						run(
								true,
								Map.of(
										"block",
										events(ActionsPolicyEvent.PUSH),
										"mine",
										actors(1, 7).withIncludeWorkflows(
												List.of(LABEL)
										)
								)
						)
				)
		).anySatisfy(
				message -> assertThat(message).startsWith(
						"actions_policies.mine.allowed_actors: FAILED"
				).contains("start " + LABEL + " in ", " for more people,")
		);
		assertThat(GITHUB.writes()).noneMatch(it -> it.startsWith("PUT"));
	}

	/** Write is 4, Maintain 2 and Admin 5, and each includes those above it. */
	@ParameterizedTest
	@CsvSource(
		{ "4, 5, true", "4, 2, true", "2, 5, true", "5, 4, false",
				"5, 2, false", "2, 4, false", "4, 4711, false",
				"4711, 5, false" }
	)
	void aHigherRoleIsFewerPeople(long from, long to, boolean written)
			throws Exception {
		GITHUB.has("lifts", "\"enforcement\": \"disabled\", " + ONLY_PUSH);
		GITHUB.has(
				"mine",
				active(
						"\"rules\": ["
								+ ACTORS.replace("\"id\": 1", "\"id\": " + from)
										.replace("User", "RepositoryRole")
								+ "]"
				)
		);
		GITHUB.refuse((method, _) -> "POST".equals(method));

		var failures = failures(
				run(
						true,
						Map.of(
								"block",
								events(ActionsPolicyEvent.PUSH),
								"mine",
								Desired.actionsPolicy()
										.withAllowedActors(
												List.of(
														new Drifty.ActionsPolicyActor(
																to,
																Drifty.ActionsPolicyActorType.REPOSITORY_ROLE
														)
												)
										)
						)
				)
		);

		assertThat(
				GITHUB.policy("mine")
						.path("rules")
						.toString()
						.contains("\"id\":" + to + ",")
		).isEqualTo(written);
		if (!written) {
			assertThat(failures).anySatisfy(
					message -> assertThat(message).contains(
							"start every workflow in ",
							" for more people,"
					)
			);
		}
	}

	/** Whom the config names beside the event is asked for. */
	@Test
	void anActorIsAddedWhereTheConfigAllowsTheEvent() throws Exception {
		String both = active(
				ONLY_PUSH.replace("push", "pull_request_target")
						.replace("[{", "[" + ACTORS + ", {")
		);
		GITHUB.has("mine", both);

		assertThat(
				failures(
						run(
								true,
								Map.of(
										"mine",
										events(
												ActionsPolicyEvent.PULL_REQUEST_TARGET
										).withAllowedActors(
												actors(1, 7).allowedActors
										)
								)
						)
				)
		).isEmpty();
		assertThat(GITHUB.writes()).containsExactly("PUT /1 mine");
	}

	private static Drifty.ActionsPolicy actors(long... ids) {
		return Desired.actionsPolicy()
				.withAllowedActors(
						LongStream.of(ids)
								.mapToObj(
										id -> new Drifty.ActionsPolicyActor(
												id,
												Drifty.ActionsPolicyActorType.USER
										)
								)
								.toList()
				);
	}

	@Test
	void theOwnersPoliciesAreNobodysBusiness() throws Exception {
		GITHUB.has("org", "\"source_type\": \"Organization\", " + LOCKFILE);

		assertThat(run(true, Map.of()).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).containsExactly(LIST);
	}

	@Test
	void whatGitHubKeepsDifferentlyIsNotReportedAsFixed() throws Exception {
		GITHUB.keep(body -> body.put("enforcement", "disabled"));

		assertThat(
				failures(
						run(
								true,
								Map.of(
										"lock",
										Desired.actionsPolicy()
												.withRequireLockfile(true)
								)
						)
				)
		).singleElement()
				.asString()
				.contains(
						"did not apply it: it still reports disabled, for every workflow; requires a lockfile"
				);
	}

	@Test
	void anAnswerWithoutTheRulesIsNotReportedAsFixed() throws Exception {
		GITHUB.keep(body -> {
			body.remove("rules");
			return body;
		});

		assertThat(
				failures(
						run(
								true,
								Map.of(
										"lock",
										Desired.actionsPolicy()
												.withRequireLockfile(true)
								)
						)
				)
		).singleElement().asString().contains("did not apply it");
	}

	/** Reading them takes a token that may write. */
	@Test
	void aTokenThatMayNotReadThemCostsThemAlone() throws Exception {
		GITHUB.answerListWith(404);

		RefusedRead.staysOnItsSetting(
				wm,
				Drifty.GroupName.ACTIONS_POLICIES,
				Desired.repository("widget")
						.withActionsPolicies(
								Map.of("ci", Desired.actionsPolicy())
						),
				"actions_policies: want=[ci]",
				"HTTP 404 for Actions policies on acme/widget"
		);
		assertThat(GITHUB.writes()).isEmpty();
	}

	/** What GitHub was seen to match, on the workflows of the test server. */
	@ParameterizedTest
	@CsvSource(
			delimiter = '|',
			value = { "~ALL|3", "*|0", "**|0", ".github/*|0", ".github/**|0",
					"label.yaml|0", "*.yaml|0", "**/*|3", ".github/**/*|3",
					".github/workflows/*|3", ".github/workflows/**|3",
					"**/ci.yaml|1", ".github/workflows/c?.yaml|1",
					".github/workflows/?.yaml|0", ".github/workflows/c*.yaml|1",
					".github/workflows/[c]i.yaml|1",
					".github/workflows/{ci,label}.yaml|0",
					".github/workflows/CI.yaml|0" }
	)
	void theTestServerMatchesPathsAsGitHubDoes(String pattern, int blocked) {
		GITHUB.has("a", active(ONLY_PUSH) + """
				, "conditions": {"workflow_path":
				  {"include": ["%s"], "exclude": []}}""".formatted(pattern));

		assertThat(GITHUB.openNow())
				.hasSize(ActionsPoliciesServer.WORKFLOWS.size() - blocked);
	}

	// ─── pull_request_target
	// ─────────────────────────────────────────────────

	@Test
	void theBlockForEveryWorkflowGoesFirst() throws Exception {
		var declared = Map.of(
				"a",
				events(ActionsPolicyEvent.PUSH)
						.withEnforcement(Drifty.RulesetEnforcement.EVALUATE),
				"b",
				events(ActionsPolicyEvent.PUSH)
		);

		assertThat(failures(run(true, declared))).isEmpty();
		assertThat(GITHUB.writes()).containsExactly("POST b", "POST a");
		assertNeverOpen();
	}

	@Test
	void whatIsOpenIsShutFirst() throws Exception {
		GITHUB.has("a", "\"enforcement\": \"disabled\", " + ONLY_PUSH);
		var declared = Map.of(
				"a",
				events(ActionsPolicyEvent.RELEASE)
						.withEnforcement(Drifty.RulesetEnforcement.DISABLED),
				"b",
				events(ActionsPolicyEvent.PUSH)
		);

		assertThat(failures(run(true, declared))).isEmpty();
		assertThat(GITHUB.writes()).containsExactly("POST b", "PUT /1 a");
		assertNeverOpen();
	}

	@Test
	void noHarmlessPolicyIsWrittenWhenTheBlockFails() throws Exception {
		GITHUB.refuse((_, name) -> name.equals("b") || name.equals(GUARD));
		var declared = Map.of(
				"a",
				events(ActionsPolicyEvent.PUSH)
						.withEnforcement(Drifty.RulesetEnforcement.EVALUATE),
				"b",
				events(ActionsPolicyEvent.PUSH)
		);

		assertThat(failures(run(true, declared))).satisfiesExactlyInAnyOrder(
				message -> assertThat(message)
						.startsWith("actions_policies.b: FAILED")
						.contains("HTTP 500"),
				message -> assertThat(message)
						.startsWith("actions_policies.a: FAILED")
						.contains(
								"not written, because GitHub would then let pull_request_target start every workflow"
						)
		);
		assertThat(GITHUB.names()).isEmpty();
		assertNeverOpen();
	}

	/**
	 * Whichever of the two is first leaves workflows open until the other.
	 */
	@Test
	void aTemporaryBlockCoversASplitWhileItIsWritten() throws Exception {
		assertThat(run(false, split()).fixPreview())
				.containsExactly("actions_policies");
		assertThat(failures(run(true, split()))).isEmpty();

		assertThat(GITHUB.writes()).startsWith("POST " + GUARD)
				.endsWith("DELETE /1")
				.hasSize(4);
		assertThat(GITHUB.names())
				.containsExactlyInAnyOrder("everything", "releases");
		assertNeverOpen();
		assertThat(run(false, split()).diffs()).isEmpty();
	}

	@Test
	void theTemporaryBlockStaysWhenHalfOfASplitFailsAndGoesWithTheNextFix()
			throws Exception {
		GITHUB.refuse((_, name) -> name.equals("releases"));

		assertThat(failures(run(true, split()))).singleElement()
				.asString()
				.startsWith("actions_policies.releases: FAILED")
				.contains("HTTP 500", "\"" + GUARD + "\" stays until a --fix");
		assertThat(GITHUB.names()).containsExactly(GUARD, "everything");
		assertNeverOpen();

		GITHUB.refuse((_, _) -> false);
		assertThat(failures(run(true, split()))).isEmpty();
		assertThat(GITHUB.names()).containsExactly("everything", "releases");
		assertNeverOpen();
	}

	@Test
	void aTemporaryBlockThatCannotBeDeletedIsReported() throws Exception {
		GITHUB.refuse((method, _) -> method.equals("DELETE"));

		assertThat(failures(run(true, split()))).singleElement()
				.asString()
				.contains(
						"applied, but the policy \"" + GUARD + "\"",
						"is still there: HTTP 500"
				);
	}

	/** Each text is about the temporary policy, or that one is still there. */
	@Test
	void aPlanRefusalAroundTheTemporaryBlockIsAFailure() throws Exception {
		String plan = "Upgrade to GitHub Team to use this feature";

		GITHUB.refuse((_, name) -> name.equals("releases"), plan);
		assertThat(failures(run(true, split()))).singleElement()
				.asString()
				.contains(": FAILED (", plan, "\"" + GUARD + "\" stays");

		GITHUB.reset();
		GITHUB.refuse((method, _) -> method.equals("DELETE"), plan);
		assertThat(failures(run(true, split()))).singleElement()
				.asString()
				.contains(": FAILED (applied, but", plan);
	}

	/** What counts is the policy GitHub answers with, not the one sent. */
	@Test
	void theTemporaryBlockStaysWhenGitHubKeepsHalfOfASplitDifferently()
			throws Exception {
		GITHUB.keep(
				body -> body.path("name").asText().equals("releases")
						? body.put("enforcement", "disabled")
						: body
		);

		assertThat(failures(run(true, split()))).singleElement()
				.asString()
				.contains("did not apply it", "\"" + GUARD + "\" stays");
		assertThat(GITHUB.names()).contains(GUARD);
		assertNeverOpen();
	}

	/** Only for the workflow the config names, never for the others. */
	@Test
	void anEventTheConfigWantsForOneWorkflowOpensThatOneOnly()
			throws Exception {
		var declared = Map.of(
				"everything",
				events(ActionsPolicyEvent.PUSH)
						.withExcludeWorkflows(List.of(LABEL)),
				"labels",
				events(ActionsPolicyEvent.PULL_REQUEST_TARGET)
						.withIncludeWorkflows(List.of(LABEL))
		);

		assertThat(failures(run(true, declared))).isEmpty();
		assertThat(GITHUB.open())
				.allSatisfy(open -> assertThat(open).isSubsetOf(LABEL));
		assertThat(GITHUB.openNow()).containsExactly(LABEL);
		assertThat(GITHUB.writes()).hasSize(2);
	}

	/**
	 * The strict policy covers it too, so the generous one alone may not go.
	 */
	@Test
	void aGenerousPolicyOpensNothingWhenTheStrictOneFails() throws Exception {
		GITHUB.has(
				"strict",
				active(ONLY_PUSH) + """
						, "conditions": {"workflow_path":
						  {"include": ["~ALL"], "exclude": ["%s"]}}"""
						.formatted(LABEL)
		);
		GITHUB.has("generous", active(ONLY_PUSH) + """
				, "conditions": {"workflow_path":
				  {"include": ["%s"], "exclude": []}}""".formatted(LABEL));
		GITHUB.refuse((_, name) -> name.equals("strict"));

		assertThat(
				failures(
						run(
								true,
								Map.of(
										"strict",
										events(
												ActionsPolicyEvent.PUSH,
												ActionsPolicyEvent.RELEASE
										),
										"generous",
										events(
												ActionsPolicyEvent.PULL_REQUEST_TARGET
										).withIncludeWorkflows(List.of(LABEL))
								)
						)
				)
		).anyMatch(m -> m.startsWith("actions_policies.strict"));
		assertNeverOpen();
	}

	/** The last event policy to go is the one that blocks the event. */
	@Test
	void extraPoliciesGoBeforeTheOneThatBlocks() throws Exception {
		GITHUB.has("block", active(ONLY_PUSH));
		GITHUB.has("test", "\"enforcement\": \"evaluate\", " + ONLY_PUSH);

		assertThat(failures(run(true, Map.of()))).isEmpty();
		assertThat(GITHUB.writes()).containsExactly("DELETE /2", "DELETE /1");
		assertNeverOpen();
	}

	@Test
	void theOneThatBlocksStaysWhenAnotherCannotBeDeleted() throws Exception {
		GITHUB.has("block", active(ONLY_PUSH));
		GITHUB.has("test", "\"enforcement\": \"evaluate\", " + ONLY_PUSH);
		GITHUB.refuse((_, name) -> name.equals("test"));

		assertThat(failures(run(true, Map.of()))).satisfiesExactly(
				message -> assertThat(message)
						.startsWith("actions_policies.block: FAILED")
						.contains("not deleted, because GitHub would"),
				message -> assertThat(message)
						.startsWith("actions_policies.test: FAILED")
		);
		assertThat(GITHUB.names()).containsExactly("block", "test");
		assertNeverOpen();
	}

	@ParameterizedTest
	@ValueSource(strings = { UNKNOWN, ACTORS })
	void theOneThatBlocksStaysBesideOneDriftyLeavesAlone(String rule)
			throws Exception {
		GITHUB.has("block", active(ONLY_PUSH));
		GITHUB.has(
				"actors",
				"\"enforcement\": \"disabled\", "
						+ ONLY_PUSH.replace("[{", "[" + rule + ", {")
		);

		assertThat(failures(run(true, Map.of()))).anySatisfy(
				message -> assertThat(message).startsWith(
						"actions_policies.block: FAILED"
				).contains("The policies drifty leaves alone count too: actors")
		);
		assertThat(run(false, Map.of()).fixPreview()).isEmpty();
		assertThat(GITHUB.writes()).isEmpty();
	}

	/** GitHub's label.yaml matches both patterns. */
	@Test
	void aBlockWhoseWorkflowAnOverlappingPathExcludesElsewhereStays()
			throws Exception {
		GITHUB.has("everything else", active(ONLY_PUSH) + """
				, "conditions": {"workflow_path": {"include": ["~ALL"],
				  "exclude": [".github/workflows/l*"]}}""");
		GITHUB.has(
				"old",
				active(ONLY_PUSH)
						+ """
								, "conditions": {"workflow_path":
								  {"include": [".github/workflows/*l.yaml"], "exclude": []}}"""
		);

		assertThat(
				failures(
						run(
								true,
								Map.of(
										"everything else",
										events(
												ActionsPolicyEvent.PUSH
										).withExcludeWorkflows(
												List.of(".github/workflows/l*")
										)
								)
						)
				)
		).singleElement()
				.asString()
				.contains(
						"actions_policies.old: FAILED",
						"start .github/workflows/*l.yaml that also match .github/workflows/l* in widget"
				);
		assertThat(GITHUB.openNow()).isEmpty();
	}

	/**
	 * A declared one drifty cannot write may be what replaces the extra one.
	 */
	@Test
	void aPolicyDriftyOnlyReportsHoldsTheDeletionsBack() throws Exception {
		GITHUB.has("mine", """
				"enforcement": "disabled", "rules": [%s]""".formatted(UNKNOWN));
		GITHUB.has("old", LOCKFILE);
		var declared = Map
				.of("mine", Desired.actionsPolicy().withRequireLockfile(true));

		assertThat(run(false, declared).fixPreview()).isEmpty();
		assertThat(failures(run(true, declared))).anySatisfy(
				message -> assertThat(message)
						.startsWith("actions_policies.old: LEFT ALONE")
						.contains(
								"not deleted while these differ from the config: actions_policies.mine"
						)
		);
		assertThat(GITHUB.writes()).isEmpty();
	}

	/** The same beside one it writes. */
	@Test
	void aPolicyDriftyOnlyReportsHoldsThemBackAfterAWriteToo()
			throws Exception {
		GITHUB.has("mine", """
				"enforcement": "disabled", "rules": [%s]""".formatted(UNKNOWN));
		GITHUB.has("old", LOCKFILE);
		var lockfile = Desired.actionsPolicy().withRequireLockfile(true);

		run(true, Map.of("mine", lockfile, "new", lockfile));

		assertThat(GITHUB.writes()).containsExactly("POST new");
	}

	/** Taking the rule off the block needs the other policy gone first. */
	@Test
	void aBlockThatLosesItsRuleIsReplacedMeanwhile() throws Exception {
		GITHUB.has("ci", active(ONLY_PUSH));
		GITHUB.has("test", "\"enforcement\": \"evaluate\", " + ONLY_PUSH);

		assertThat(
				failures(
						run(
								true,
								Map.of(
										"ci",
										Desired.actionsPolicy()
												.withRequireLockfile(true)
								)
						)
				)
		).isEmpty();
		assertThat(GITHUB.names()).containsExactly("ci");
		assertNeverOpen();
	}

	@Test
	void aConfigThatAcceptsTheHoleIsWrittenAsItIs() throws Exception {
		var declared = Map.of(
				"a",
				events(ActionsPolicyEvent.PUSH)
						.withIncludeWorkflows(List.of(CI))
		);

		var entry = check(true, declared, true);

		assertThat(entry.status()).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.writes()).containsExactly("POST a");
		assertThat(GITHUB.openNow()).containsExactly(LABEL, RELEASE);
	}

	/** GitHub never blocks the event there by itself. */
	@ParameterizedTest
	@ValueSource(strings = { "private", "internal" })
	void onlyAPublicRepositoryHasABlockToKeep(String visibility)
			throws Exception {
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

		assertThat(
				failures(
						run(
								true,
								Map.of(
										"a",
										events(ActionsPolicyEvent.PUSH)
												.withIncludeWorkflows(
														List.of(CI)
												)
								)
						)
				)
		).isEmpty();
		assertThat(GITHUB.writes()).containsExactly("POST a");
	}

	/** The schema's check goes by the visibility the config declares. */
	@Test
	void aRepositoryThatIsPublicAgainstTheConfigStaysShut() throws Exception {
		var declared = Map.of(
				"a",
				events(ActionsPolicyEvent.PUSH)
						.withIncludeWorkflows(List.of(CI))
		);

		assertThat(failures(run(true, declared))).singleElement()
				.asString()
				.contains("pull_request_target start every other workflow");
		assertThat(run(false, declared).fixPreview()).isEmpty();
		assertThat(GITHUB.writes()).isEmpty();
	}

	/**
	 * The preview goes by the writes, though the extra one could be deleted.
	 */
	@Test
	void aHeldWriteBesideADeletableExtraIsNoFixToPreview() throws Exception {
		GITHUB.has("lock", LOCKFILE);
		var declared = Map.of(
				"a",
				events(ActionsPolicyEvent.PUSH)
						.withIncludeWorkflows(List.of(CI))
		);

		var checked = run(false, declared);
		assertThat(checked.diffs()).hasSize(2);
		assertThat(checked.fixPreview()).isEmpty();
	}

	private static void assertNeverOpen() {
		assertThat(GITHUB.open()).isNotEmpty()
				.allSatisfy(open -> assertThat(open).isEmpty());
	}

	private static Map<String, Drifty.ActionsPolicy> split() {
		return Map.of(
				"everything",
				events(ActionsPolicyEvent.PUSH)
						.withExcludeWorkflows(List.of(RELEASE)),
				"releases",
				events(ActionsPolicyEvent.RELEASE)
						.withIncludeWorkflows(List.of(RELEASE))
		);
	}

	private static String active(String rules) {
		return "\"enforcement\": \"active\", " + rules;
	}

	private static Drifty.ActionsPolicy events(ActionsPolicyEvent... events) {
		return Desired.actionsPolicy().withAllowedEvents(List.of(events));
	}

	private static CheckResult.Entry run(
			boolean fix,
			Map<String, Drifty.ActionsPolicy> policies
	) throws Exception {
		CheckResult.Entry entry = check(fix, policies, false);
		assertThat(entry.error()).isNull();
		return entry;
	}

	private static CheckResult.Entry check(
			boolean fix,
			Map<String, Drifty.ActionsPolicy> policies,
			boolean unguarded
	) throws Exception {
		var client = new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token"
		);
		List<CheckResult.Entry> entries = new RepositoryChecker(
				client,
				fix
		).check(
				"acme",
				client.listOrgRepos("acme").orElseThrow(),
				List.of(
						Desired.repository("widget")
								.withActionsPolicies(policies)
								.withAllowUnguardedPullRequestTarget(unguarded)
								.withManaged(
										new Drifty.Managed(
												Drifty.ManageMode.ONLY,
												List.of(
														Drifty.GroupName.ACTIONS_POLICIES
												)
										)
								)
				)
		);
		assertThat(entries).hasSize(1);
		return entries.getFirst();
	}

	private static List<String> failures(CheckResult.Entry entry) {
		return entry.fixReports()
				.stream()
				.filter(report -> !report.fixed())
				.map(CheckResult.FixReport::message)
				.toList();
	}

}
