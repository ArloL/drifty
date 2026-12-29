package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.pkl.Drifty.ActionsPolicyEvent;
import io.github.arlol.githubcheck.pkl.Drifty.RulesetEnforcement;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.ActionsPoliciesServer;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.OrgActionsPoliciesServer;

/**
 * An organization's Actions policies, checked and fixed against a GitHub that
 * says after each write where {@code pull_request_target} starts a workflow.
 */
class OrgActionsPoliciesTest {

	private static final String CI = ".github/workflows/ci.yaml";
	private static final String LABEL = ".github/workflows/label.yaml";
	private static final String RELEASE = ".github/workflows/release.yaml";

	private static final String GROUP = "org_actions_policies.";
	private static final String GUARD = "drifty: blocks pull_request_target during --fix";
	private static final String LIST = "GET ?per_page=100&has_parents=false";

	private static final String EVERYWHERE = conditions(
			"\"repository_name\": {\"include\": [\"~ALL\"], \"exclude\": []}"
	);
	private static final String ONLY_PUSH = """
			"rules": [{"type": "restrict_action_events",
			  "parameters": {"allowed_events": ["push"]}}]""";
	private static final String LOCKFILE = """
			"rules": [{"type": "require_lockfile"}]""";

	private static final OrgActionsPoliciesServer GITHUB = new OrgActionsPoliciesServer();

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(GITHUB))
			.build();

	@BeforeEach
	void setUp() {
		GITHUB.reset();
		GITHUB.repository("web", true, Map.of("tier", "one"));
		GITHUB.repository("docs", true, Map.of());
		GITHUB.repository("secret", false, Map.of());
		wm.stubFor(any(anyUrl()).willReturn(ok()));
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme"))
						.willReturn(okJson("{\"login\": \"acme\"}"))
		);
	}

	@Test
	void undeclaredPoliciesSendNothingAndStay() {
		GITHUB.has("ci", active(ONLY_PUSH, EVERYWHERE));

		assertThat(run(true, null).status()).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
	}

	@Test
	void aPolicyAsDeclaredIsNoDrift() {
		GITHUB.has("ci", active(ONLY_PUSH, EVERYWHERE));

		assertThat(run(true, Map.of("ci", events(ActionsPolicyEvent.PUSH))))
				.extracting(CheckResult.Entry::status)
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).containsExactly(LIST, "GET /1");
	}

	@Test
	void theEnterprisesPoliciesAreNobodysBusiness() {
		GITHUB.has(
				"above",
				"\"source_type\": \"Enterprise\", "
						+ active(LOCKFILE, EVERYWHERE)
		);

		assertThat(run(true, Map.of()).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).containsExactly(LIST);
	}

	@Test
	void aMissingPolicyIsCreatedWholeAndConverges() {
		var declared = Map.of(
				"everything",
				events(ActionsPolicyEvent.PUSH, ActionsPolicyEvent.RELEASE)
						.withRequireLockfile(true)
						.withRepositoryNameExclude(List.of("doc*"))
						.withAllowedActors(List.of(actor(5), actor(7))),
				"picked",
				events(ActionsPolicyEvent.RELEASE)
						.withRepositoryNameInclude(List.of())
						.withRepositories(List.of("Docs", "secret")),
				"tiers",
				events(ActionsPolicyEvent.RELEASE)
						.withRepositoryNameInclude(List.of())
						.withRepositoryPropertyInclude(
								List.of(property("tier", "one", "custom"))
						)
		);

		var checked = run(false, declared);
		assertThat(checked.diffs()).containsExactly(
				GROUP + "everything: missing",
				GROUP + "picked: missing",
				GROUP + "tiers: missing"
		);
		assertThat(checked.fixPreview())
				.containsExactly("org_actions_policies");

		assertThat(failures(run(true, declared))).isEmpty();
		assertNeverOpen();
		var everything = GITHUB.policy("everything");
		assertThat(everything.path("conditions").toString()).isEqualTo(
				"{\"workflow_path\":{\"include\":[\"~ALL\"],\"exclude\":[]},\"repository_name\":{\"include\":[\"~ALL\"],\"exclude\":[\"doc*\"]}}"
		);
		assertThat(everything.path("rules").toString()).isEqualTo(
				"[{\"type\":\"restrict_action_events\",\"parameters\":{\"allowed_events\":[\"push\",\"release\"]}},{\"type\":\"restrict_actions_actors\",\"parameters\":{\"allowed_actors\":[{\"id\":5,\"type\":\"User\"},{\"id\":7,\"type\":\"User\"}]}},{\"type\":\"require_lockfile\"}]"
		);
		assertThat(
				GITHUB.policy("picked")
						.path("conditions")
						.path("repository_id")
						.toString()
		).isEqualTo("{\"repository_ids\":[2,3]}");
		assertThat(
				GITHUB.policy("tiers")
						.path("conditions")
						.path("repository_property")
						.toString()
		).isEqualTo(
				"{\"include\":[{\"name\":\"tier\",\"property_values\":[\"one\"],\"source\":\"custom\"}],\"exclude\":[]}"
		);
		assertThat(run(false, declared).diffs()).isEmpty();
	}

	/** GitHub keeps what a PUT leaves out, so it has to name everything. */
	@Test
	void everyFieldThatDiffersIsReportedAndConverges() {
		GITHUB.has("all", active(ONLY_PUSH, EVERYWHERE));
		GITHUB.has("one", """
				"enforcement": "disabled",
				"conditions": {
				  "workflow_path": {"include": ["%s"], "exclude": []},
				  "repository_id": {"repository_ids": [1]}},
				"rules": [{"type": "require_lockfile"}]""".formatted(CI));
		var declared = Map.of(
				"all",
				events(ActionsPolicyEvent.PUSH),
				"one",
				events(ActionsPolicyEvent.PUSH)
						.withRepositoryNameInclude(List.of("web"))
						.withRepositoryNameProtected(true)
						.withAllowedActors(List.of(actor(7)))
		);

		assertThat(run(false, declared).diffs()).containsExactly(
				GROUP + "one.enforcement: want=active got=disabled",
				GROUP + "one.include_workflows missing: [~ALL], extra: [" + CI
						+ "]",
				GROUP + "one.allowed_events: want=[push] got=any",
				GROUP + "one.require_lockfile: want=false got=true",
				GROUP + "one.allowed_actors: want=[User:7] got=any",
				GROUP + "one.repositories extra: [web]",
				GROUP + "one.repository_name.include missing: [web]",
				GROUP + "one.repository_name.protected: want=true got=false"
		);
	}

	@Test
	void anUpdateReplacesTheKindOfCondition() {
		GITHUB.has(
				"one",
				active(
						LOCKFILE,
						conditions(
								"\"repository_id\": {\"repository_ids\": [1]}"
						)
				)
		);
		GITHUB.keep(body -> body);
		var declared = Map.of(
				"one",
				everywhere().withRequireLockfile(true)
						.withAllowedActors(List.of(actor(7)))
		);

		assertThat(failures(run(true, declared))).isEmpty();
		assertThat(GITHUB.writes()).containsExactly("PUT /1 one");
		assertThat(run(false, declared).diffs()).isEmpty();
	}

	@Test
	void anEmptyDeclarationDeletesThePoliciesAndSaysWhatTheyWere() {
		GITHUB.has("old", active(ONLY_PUSH, EVERYWHERE));
		GITHUB.has(
				"ids",
				active(
						"""
								"rules": [{"type": "require_lockfile"}]""",
						"""
								"conditions": {"repository_id": {"repository_ids": [2, 9]}}"""
				)
		);

		assertThat(failures(run(true, Map.of()))).singleElement()
				.asString()
				.contains(
						"drifty cannot tell whether a config could recreate it: it covers",
						"by id [9]"
				);
		assertThat(run(false, Map.of()).diffs()).containsExactly(
				GROUP + "ids: extra (should not exist): active, for every workflow; in the repositories docs, id 9; requires a lockfile"
		);
	}

	@Test
	void aPolicyWithTwoRulesOfATypeStays() {
		GITHUB.has(
				"old",
				active(
						"""
								"rules": [{"type": "require_lockfile"}, {"type": "require_lockfile"}]""",
						EVERYWHERE
				)
		);

		assertThat(failures(run(true, Map.of()))).singleElement()
				.asString()
				.contains(
						"a config cannot declare two rules of type require_lockfile"
				);
		assertThat(GITHUB.writes()).isEmpty();
	}

	@Test
	void nothingIsDeletedAfterAFailedWrite() {
		GITHUB.has("old", active(ONLY_PUSH, EVERYWHERE));
		GITHUB.refuse((method, _) -> "POST".equals(method));

		assertThat(
				failures(
						run(true, Map.of("ci", events(ActionsPolicyEvent.PUSH)))
				)
		).satisfiesExactly(
				message -> assertThat(message).startsWith(GROUP + "ci: FAILED")
						.contains("HTTP 500"),
				message -> assertThat(message).startsWith(GROUP + "old: FAILED")
						.contains("not deleted while these differ")
		);
		assertThat(GITHUB.names()).containsExactly("old");
	}

	// ─── Repositories
	// ─────────────────────────────────────────────────

	/** GitHub would take it, and cover nothing. */
	@Test
	void aRepositoryInAnotherCaseIsReportedAndNothingWritten() {
		GITHUB.has("old", active(ONLY_PUSH, EVERYWHERE));
		var declared = Map.of(
				"ci",
				events(ActionsPolicyEvent.PUSH)
						.withRepositoryNameInclude(List.of("Web", "docs", "D*"))
		);

		var checked = run(false, declared);
		assertThat(checked.diffs()).containsExactly(
				GROUP + "old: extra (should not exist): active, for every workflow; in ~ALL; events: push",
				GROUP + "ci: missing",
				GROUP + "ci.repository_name: case matters here, and in this one GitHub matches no repository: D*, Web"
		);
		assertThat(checked.fixPreview()).isEmpty();
		assertThat(failures(run(true, declared))).hasSize(3)
				.allMatch(message -> message.contains(": FAILED ("));
		assertThat(GITHUB.writes()).isEmpty();
	}

	@Test
	void aRepositoryGitHubDoesNotListKeepsThePolicyFromBeingWritten() {
		var declared = Map.of(
				"ci",
				events(ActionsPolicyEvent.PUSH)
						.withRepositoryNameInclude(List.of())
						.withRepositories(List.of("web", "nope"))
		);

		assertThat(failures(run(true, declared))).singleElement()
				.asString()
				.contains("FAILED (no repository nope in acme");
		assertThat(GITHUB.writes()).isEmpty();
	}

	/** Whatever else keeps the policy, somebody has to correct the config. */
	@Test
	void aRepositoryGitHubDoesNotListIsAFailureInAPolicyLeftAlone() {
		var declared = Map.of(
				"ci",
				everywhere().withRepositoryNameInclude(List.of())
						.withRepositories(List.of("web", "nope"))
		);
		for (String rules : List
				.of(onlyFor(5), "\"rules\": [{\"type\": \"something_new\"}]")) {
			setUp();
			GITHUB.has("old", active(ONLY_PUSH, EVERYWHERE));
			GITHUB.has("ci", active(rules, EVERYWHERE));

			assertThat(failures(run(true, declared))).anyMatch(
					message -> message.startsWith(GROUP + "ci")
							&& message.contains("(no repository nope in acme)")
			)
					.anyMatch(message -> message.startsWith(GROUP + "old"))
					.allMatch(message -> message.contains(": FAILED ("));
			assertThat(GITHUB.writes()).isEmpty();
		}
	}

	@Test
	void aPolicyForRepositoriesNobodyCanNameIsNotUpdated() {
		GITHUB.has(
				"ci",
				active(
						LOCKFILE,
						conditions(
								"\"repository_id\": {\"repository_ids\": [9]}"
						)
				)
		);

		assertThat(
				failures(
						run(
								true,
								Map.of(
										"ci",
										everywhere().withRequireLockfile(true)
								)
						)
				)
		).isNotEmpty()
				.allMatch(
						m -> m.contains(
								"LEFT ALONE (an update replaces what the policy"
						)
				);
		assertThat(GITHUB.writes()).isEmpty();
	}

	@Test
	void aRefusedReadIsReportedOnTheGroupAlone() {
		GITHUB.answerListWith(403);

		assertThat(
				run(false, Map.of("ci", events(ActionsPolicyEvent.PUSH)))
						.diffs()
		).containsExactly(
				"org_actions_policies: want=[ci] unavailable: HTTP 403 GET /actions/policies on acme: Not Found"
		);
	}

	// ─── pull_request_target
	// ─────────────────────────────────────────────

	@Test
	void theBlockForEveryWorkflowGoesFirst() {
		var declared = Map.of(
				"a",
				events(ActionsPolicyEvent.PUSH)
						.withEnforcement(RulesetEnforcement.EVALUATE),
				"b",
				events(ActionsPolicyEvent.PUSH)
		);

		assertThat(failures(run(true, declared))).isEmpty();
		assertThat(GITHUB.writes()).containsExactly("POST b", "POST a");
		assertNeverOpen();
	}

	/** Unlike a repository's own. */
	@Test
	void aDisabledPolicyLiftsNothing() {
		var declared = Map.of(
				"a",
				events(ActionsPolicyEvent.PUSH)
						.withEnforcement(RulesetEnforcement.DISABLED)
		);

		assertThat(failures(run(true, declared))).isEmpty();
		assertThat(GITHUB.writes()).containsExactly("POST a");
		assertNeverOpen();
	}

	@Test
	void aBlockIsSwitchedOffAfterWhatLiftsGitHubs() {
		GITHUB.has("block", active(ONLY_PUSH, EVERYWHERE));
		GITHUB.has(
				"test",
				"\"enforcement\": \"evaluate\", " + ONLY_PUSH + ", "
						+ EVERYWHERE
		);
		var declared = Map.of(
				"block",
				events(ActionsPolicyEvent.PUSH)
						.withEnforcement(RulesetEnforcement.DISABLED),
				"test",
				events(ActionsPolicyEvent.PUSH)
						.withEnforcement(RulesetEnforcement.DISABLED)
		);

		assertThat(failures(run(true, declared))).isEmpty();
		assertThat(GITHUB.writes())
				.containsExactly("PUT /2 test", "PUT /1 block");
		assertNeverOpen();
	}

	/** For public repositories alone, since the others may need the event. */
	@Test
	void aTemporaryBlockCoversASplitWhileItIsWritten() {
		assertThat(failures(run(true, split()))).isEmpty();

		assertThat(GITHUB.writes()).startsWith("POST " + GUARD)
				.endsWith("DELETE /1")
				.hasSize(4);
		assertNeverOpen();
		assertThat(run(false, split()).diffs()).isEmpty();
	}

	@Test
	void theTemporaryBlockStaysWhenHalfFailsAndGoesWithTheNextFix() {
		GITHUB.refuse((_, name) -> name.equals("releases"));

		assertThat(failures(run(true, split()))).singleElement()
				.asString()
				.contains("HTTP 500", "\"" + GUARD + "\" stays until a --fix");
		assertThat(
				GITHUB.policy(GUARD)
						.path("conditions")
						.path("repository_property")
						.path("include")
						.toString()
		).isEqualTo(
				"[{\"name\":\"visibility\",\"property_values\":[\"public\"],\"source\":\"system\"}]"
		);
		assertNeverOpen();

		GITHUB.refuse((_, _) -> false);
		assertThat(failures(run(true, split()))).isEmpty();
		assertThat(GITHUB.names())
				.containsExactlyInAnyOrder("everything", "releases");
		assertNeverOpen();
	}

	/** Each text is about the temporary policy, or that one is still there. */
	@Test
	void aPlanRefusalAroundTheTemporaryBlockIsAFailure() {
		String plan = "Upgrade to GitHub Team to use this feature";

		GITHUB.refuse((_, name) -> name.equals(GUARD), plan);
		assertThat(failures(run(true, split()))).isNotEmpty()
				.allSatisfy(
						failure -> assertThat(failure)
								.contains(": FAILED (not written", plan)
				);
		assertThat(GITHUB.names()).isEmpty();

		setUp();
		GITHUB.refuse((_, name) -> name.equals("releases"), plan);
		assertThat(failures(run(true, split()))).singleElement()
				.asString()
				.contains(": FAILED (", plan, "\"" + GUARD + "\" stays");
		assertNeverOpen();

		setUp();
		GITHUB.refuse((method, _) -> method.equals("DELETE"), plan);
		assertThat(failures(run(true, split()))).singleElement()
				.asString()
				.contains(": FAILED (applied, but", plan);
	}

	/** Which repositories have the property is not known here. */
	@Test
	void aBlockByPropertyIsNoneForTheOthers() {
		GITHUB.has("everywhere", active(ONLY_PUSH, EVERYWHERE));
		var declared = Map.of(
				"by property",
				events(ActionsPolicyEvent.PUSH)
						.withRepositoryNameInclude(List.of())
						.withRepositoryPropertyInclude(
								List.of(property("tier", "one", "custom"))
						),
				"test",
				events(ActionsPolicyEvent.PUSH)
						.withEnforcement(RulesetEnforcement.EVALUATE)
		);

		assertThat(failures(run(true, declared))).anySatisfy(
				message -> assertThat(message)
						.startsWith(GROUP + "everywhere: FAILED")
						.contains(
								"not deleted, because GitHub would then let pull_request_target start every workflow in any other public repository, docs, web"
						)
		);
		assertNeverOpen();
	}

	/** The config accepts it, so the order no longer matters. */
	@Test
	void aConfigThatAcceptsTheHoleIsWrittenAsItIs() {
		var declared = Map.of(
				"a",
				events(ActionsPolicyEvent.PUSH)
						.withIncludeWorkflows(List.of(CI))
		);

		assertThat(
				check(
						true,
						organization(declared)
								.withAllowUnguardedPullRequestTarget(true)
				).status()
		).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.openNow()).hasSize(4);
	}

	// ─── A repository's own policies
	// ─────────────────────────────────────

	/** Its own policy, though disabled, has lifted GitHub's block there. */
	@Test
	void aPolicyThatIsAllThatBlocksTheEventInARepositoryStays() {
		GITHUB.repository("web", true, Map.of())
				.has("own", "\"enforcement\": \"disabled\", " + ONLY_PUSH);
		GITHUB.has("block", active(ONLY_PUSH, EVERYWHERE));

		assertThat(run(false, Map.of()).fixPreview())
				.containsExactly("org_actions_policies");
		assertThat(failures(run(true, Map.of()))).singleElement()
				.asString()
				.startsWith(GROUP + "block: FAILED")
				.contains(
						"let pull_request_target start every workflow in web, which the config does not ask for",
						"Policies of the repository's own have lifted GitHub's block: own of web. Not in the config: web. Declare it with actionsPolicies"
				);
		assertThat(GITHUB.names()).containsExactly("block");
		assertNeverOpenOrUntouched();
	}

	/** What a refused write is to replace is no repository's matter. */
	@Test
	void noRemedyInTheRepositoryIsNamedForABlockThatIsStillToCome() {
		GITHUB.repository("web", true, Map.of())
				.has("own", "\"enforcement\": \"disabled\", " + ONLY_PUSH);
		GITHUB.has("block", active(ONLY_PUSH, EVERYWHERE));
		GITHUB.has(
				"old",
				active(
						ONLY_PUSH,
						EVERYWHERE.replace(
								"\"repository_name\": {\"include\": [\"~ALL\"]",
								"\"repository_name\": {\"include\": [\"docs\"]"
						)
				)
		);
		GITHUB.refuse((_, name) -> name.equals("old"));
		var declared = Map.of(
				"block",
				events(ActionsPolicyEvent.PUSH)
						.withRepositoryNameExclude(List.of("web")),
				"old",
				events(ActionsPolicyEvent.PUSH)
		);

		assertThat(failures(run(true, declared)))
				.filteredOn(message -> message.startsWith(GROUP + "block"))
				.singleElement()
				.asString()
				.contains("have lifted GitHub's block: own of web")
				.doesNotContain("Declare ");
	}

	/** Its own turn comes after the organization's. */
	@Test
	void aRepositoryThatDeclaresItsPoliciesIsToldNothingToDeclare() {
		GITHUB.repository("web", true, Map.of())
				.has("own", "\"enforcement\": \"disabled\", " + ONLY_PUSH);
		GITHUB.has("block", active(ONLY_PUSH, EVERYWHERE));
		var organization = organization(Map.of()).withRepositories(
				List.of(Desired.repository("web").withActionsPolicies(Map.of()))
		);

		assertThat(failures(check(true, organization))).singleElement()
				.asString()
				.contains("own of web")
				.doesNotContain("Declare ");
	}

	@Test
	void theSameGoesForADeclaredPolicyThatCoversLess() {
		GITHUB.repository("web", true, Map.of())
				.has("own", "\"enforcement\": \"disabled\", " + ONLY_PUSH);
		GITHUB.has("block", active(ONLY_PUSH, EVERYWHERE));
		var declared = Map.of(
				"block",
				events(ActionsPolicyEvent.PUSH)
						.withRepositoryNameExclude(List.of("web"))
		);

		assertThat(failures(run(true, declared))).singleElement()
				.asString()
				.contains("every workflow in web");
		assertThat(GITHUB.writes()).isEmpty();
	}

	@Test
	void aRepositoryWhoseConfigAcceptsTheHoleHoldsNothingBack() {
		GITHUB.repository("web", true, Map.of())
				.has("own", "\"enforcement\": \"disabled\", " + ONLY_PUSH);
		GITHUB.has("block", active(ONLY_PUSH, EVERYWHERE));

		assertThat(
				failures(
						check(
								true,
								organization(Map.of()).withRepositories(
										List.of(
												Desired.repository("web")
														.withAllowUnguardedPullRequestTarget(
																true
														)
										)
								)
						)
				)
		).isEmpty();
		assertThat(GITHUB.names()).isEmpty();
	}

	/** Its own policy blocks the event just as well. */
	@Test
	void aRepositoryWithABlockOfItsOwnHoldsNothingBack() {
		GITHUB.repository("web", true, Map.of())
				.has("own", "\"enforcement\": \"active\", " + ONLY_PUSH);
		GITHUB.has("block", active(ONLY_PUSH, EVERYWHERE));

		assertThat(failures(run(true, Map.of()))).isEmpty();
		assertThat(GITHUB.names()).isEmpty();
		assertNeverOpen();
	}

	@Test
	void nothingIsWrittenWhileARepositorysPoliciesCannotBeRead() {
		GITHUB.repository("web", true, Map.of()).answerListWith(403);
		GITHUB.has("block", active(ONLY_PUSH, EVERYWHERE));

		assertThat(failures(run(true, Map.of()))).singleElement()
				.asString()
				.contains(
						"not deleted, because GitHub",
						"every workflow in web",
						"could not read whether web has policies of its own",
						"HTTP 403"
				);
		assertThat(GITHUB.names()).containsExactly("block");
	}

	/** One request per repository only where a block goes. */
	@Test
	void theRepositoriesAreNotReadForAPolicyThatGoesOnBlocking() {
		var web = GITHUB.repository("web", true, Map.of());
		GITHUB.has("block", active(ONLY_PUSH, EVERYWHERE));

		assertThat(
				failures(
						run(
								true,
								Map.of(
										"block",
										events(
												ActionsPolicyEvent.PUSH,
												ActionsPolicyEvent.RELEASE
										)
								)
						)
				)
		).isEmpty();
		assertThat(web.requests()).isEmpty();
	}

	// ─── Any order
	// ───────────────────────────────────────────────────

	/**
	 * Random policies on GitHub, random ones in the config, a random failure:
	 * no write opens a workflow that the finished config would not open.
	 */
	@ParameterizedTest
	@ValueSource(ints = { 1, 2, 3, 4 })
	void noWriteOpensWhatTheConfigDoesNot(int seed) {
		var random = new Random(seed);
		for (int i = 0; i < 40; i++) {
			GITHUB.reset();
			var declared = policies(random, "a", "b", "c", "d");
			var before = policies(random, "a", "b", "c", "e");
			boolean hasOwn = random.nextBoolean();
			String own = "\"enforcement\": \""
					+ anyOf(random, "active", "evaluate", "disabled") + "\", "
					+ ONLY_PUSH;

			threeRepositories();
			writeWhatever(declared);
			List<String> open = new ArrayList<>(GITHUB.openNow());

			GITHUB.reset();
			var api = threeRepositories();
			if (hasOwn) {
				api.has("own", own);
			}
			writeWhatever(before);
			open.addAll(GITHUB.openNow());
			int from = GITHUB.open().size();
			String failing = anyOf(random, "a", "b", "c", "d", "e", GUARD);
			boolean fails = random.nextBoolean();
			GITHUB.refuse((_, name) -> fails && name.equals(failing));

			run(true, declared);

			assertThat(GITHUB.open().subList(from, GITHUB.open().size()))
					.as("seed %d, round %d", seed, i)
					.allSatisfy(now -> assertThat(open).containsAll(now));
		}
	}

	// ─── Who may start workflows
	// ─────────────────────────────────────

	@Test
	void aLimitTheConfigDoesNotMentionIsReportedAndStays() {
		GITHUB.has("mine", active(onlyFor(5), EVERYWHERE));
		GITHUB.has("old", active(onlyFor(5), EVERYWHERE));
		var declared = Map.of("mine", everywhere().withRequireLockfile(true));

		CheckResult.Entry checked = run(false, declared);
		assertThat(checked.diffs()).containsExactly(
				GROUP + "mine.require_lockfile: want=true got=false",
				GROUP + "mine.allowed_actors: want=any got=[User:5]",
				GROUP + "old: extra (should not exist): active, for every workflow; in ~ALL; actors: User:5"
		);
		assertThat(checked.fixPreview()).isEmpty();
		assertThat(failures(run(true, declared))).isNotEmpty()
				.allSatisfy(
						message -> assertThat(message).contains(
								"declare its allowedActors",
								"the organization's settings on GitHub"
						)
				);
		assertThat(GITHUB.writes()).isEmpty();
	}

	/**
	 * "lifts" opens the event for every workflow but one, so a longer list lets
	 * more people start them until the policy that blocks it is there.
	 */
	@Test
	void anOpenEventIsNotOpenedToMorePeople() {
		GITHUB.has("lifts", active(ONLY_PUSH, forLabel()));
		GITHUB.has("mine", active(onlyFor(5), EVERYWHERE));
		GITHUB.refuse((method, _) -> "POST".equals(method));

		assertThat(
				failures(
						run(
								true,
								Map.of(
										"block",
										events(ActionsPolicyEvent.PUSH),
										"mine",
										everywhere().withAllowedActors(
												List.of(actor(5), actor(7))
										)
								)
						)
				)
		).anySatisfy(
				message -> assertThat(message)
						.startsWith(GROUP + "mine.allowed_actors: FAILED")
						.contains(
								"would then let pull_request_target start every other workflow in",
								" for more people,"
						)
		);
		assertThat(GITHUB.writes()).noneMatch(it -> it.startsWith("PUT"));
	}

	/** No policy with an event rule tells docs from the other repositories. */
	@Test
	void anOpenEventIsNotOpenedToMorePeopleInOneRepository() {
		GITHUB.has("lifts", active(ONLY_PUSH, forLabel()));
		GITHUB.has(
				"mine",
				active(
						onlyFor(5),
						EVERYWHERE.replace(
								"\"repository_name\": {\"include\": [\"~ALL\"]",
								"\"repository_name\": {\"include\": [\"docs\"]"
						)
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
										everywhere()
												.withRepositoryNameInclude(
														List.of("docs")
												)
												.withAllowedActors(
														List.of(
																actor(5),
																actor(7)
														)
												)
								)
						)
				)
		).anySatisfy(
				message -> assertThat(message)
						.startsWith(GROUP + "mine.allowed_actors: FAILED")
						.contains(
								"would then let pull_request_target start every other workflow in",
								" for more people,"
						)
		);
		assertThat(GITHUB.writes()).noneMatch(it -> it.startsWith("PUT"));
	}

	/** The event is open in web alone, and the list is for docs. */
	@Test
	void aLongerListWhereTheEventIsBlockedIsWritten() {
		GITHUB.has(
				"lifts",
				active(
						ONLY_PUSH,
						forLabel().replace(
								"~ALL\"], \"exclude\": []}}",
								"web\"], \"exclude\": []}}"
						)
				)
		);
		GITHUB.has(
				"mine",
				active(
						onlyFor(5),
						EVERYWHERE.replace(
								"\"repository_name\": {\"include\": [\"~ALL\"]",
								"\"repository_name\": {\"include\": [\"docs\"]"
						)
				)
		);
		GITHUB.refuse((method, _) -> "POST".equals(method));

		run(
				true,
				Map.of(
						"block",
						events(ActionsPolicyEvent.PUSH),
						"mine",
						everywhere().withRepositoryNameInclude(List.of("docs"))
								.withAllowedActors(List.of(actor(5), actor(7)))
				)
		);

		assertThat(GITHUB.writes()).anyMatch(it -> it.endsWith(" mine"));
	}

	private static String onlyFor(long user) {
		return """
				"rules": [{"type": "restrict_actions_actors", "parameters":
				  {"allowed_actors": [{"id": %d, "type": "User"}]}}]"""
				.formatted(user);
	}

	private static String forLabel() {
		return EVERYWHERE.replace(
				"\"workflow_path\": {\"include\": [\"~ALL\"]",
				"\"workflow_path\": {\"include\": [\"" + LABEL + "\"]"
		);
	}

	private static ActionsPoliciesServer threeRepositories() {
		GITHUB.repository("web", true, Map.of("tier", "one", "kind", "x"));
		GITHUB.repository("docs", true, Map.of("tier", "one"));
		return GITHUB.repository("api", true, Map.of("kind", "x"));
	}

	private static void writeWhatever(
			Map<String, Drifty.OrgActionsPolicy> policies
	) {
		assertThat(
				failures(
						check(
								true,
								organization(policies)
										.withAllowUnguardedPullRequestTarget(
												true
										)
						)
				)
		).isEmpty();
		assertThat(GITHUB.names())
				.containsExactlyInAnyOrderElementsOf(policies.keySet());
	}

	private static Map<String, Drifty.OrgActionsPolicy> policies(
			Random random,
			String... names
	) {
		var policies = new HashMap<String, Drifty.OrgActionsPolicy>();
		for (String name : names) {
			if (random.nextInt(3) > 0) {
				policies.put(name, policy(random));
			}
		}
		return policies;
	}

	private static Drifty.OrgActionsPolicy policy(Random random) {
		var policy = random.nextInt(3) > 0 ? events(ActionsPolicyEvent.PUSH)
				: events(
						ActionsPolicyEvent.PUSH,
						ActionsPolicyEvent.PULL_REQUEST_TARGET
				);
		policy = policy.withEnforcement(
				anyOf(
						random,
						RulesetEnforcement.ACTIVE,
						RulesetEnforcement.ACTIVE,
						RulesetEnforcement.EVALUATE,
						RulesetEnforcement.DISABLED
				)
		);
		policy = switch (random.nextInt(4)) {
		case 0 -> policy.withIncludeWorkflows(List.of(LABEL));
		case 1 -> policy.withExcludeWorkflows(List.of(LABEL));
		default -> policy;
		};
		return switch (random.nextInt(6)) {
		case 0 -> policy.withRepositoryNameInclude(List.of())
				.withRepositories(List.of("web"));
		case 1 -> policy.withRepositoryNameInclude(List.of())
				.withRepositoryPropertyInclude(
						List.of(property("tier", "one", "custom"))
				);
		case 2 -> policy.withRepositoryNameInclude(List.of())
				.withRepositoryPropertyInclude(
						List.of(property("kind", "x", "custom"))
				);
		case 3 -> policy.withRepositoryNameExclude(List.of("web"));
		default -> policy;
		};
	}

	@SafeVarargs
	private static <T> T anyOf(Random random, T... values) {
		return values[random.nextInt(values.length)];
	}

	private static void assertNeverOpen() {
		assertThat(GITHUB.open()).isNotEmpty();
		assertNeverOpenOrUntouched();
	}

	private static void assertNeverOpenOrUntouched() {
		assertThat(GITHUB.open())
				.allSatisfy(open -> assertThat(open).isEmpty());
	}

	private static Map<String, Drifty.OrgActionsPolicy> split() {
		return Map.of(
				"everything",
				events(ActionsPolicyEvent.PUSH)
						.withExcludeWorkflows(List.of(RELEASE)),
				"releases",
				events(ActionsPolicyEvent.RELEASE)
						.withIncludeWorkflows(List.of(RELEASE))
		);
	}

	private static String active(String rules, String conditions) {
		return "\"enforcement\": \"active\", " + rules + ", " + conditions;
	}

	private static String conditions(String repositories) {
		return "\"conditions\": {\"workflow_path\": {\"include\": [\"~ALL\"], \"exclude\": []}, "
				+ repositories + "}";
	}

	private static Drifty.OrgActionsPolicy everywhere() {
		return Desired.orgActionsPolicy()
				.withRepositoryNameInclude(List.of("~ALL"));
	}

	private static Drifty.OrgActionsPolicy events(
			ActionsPolicyEvent... events
	) {
		return everywhere().withAllowedEvents(List.of(events));
	}

	private static Drifty.ActionsPolicyActor actor(long id) {
		return new Drifty.ActionsPolicyActor(
				id,
				Drifty.ActionsPolicyActorType.USER
		);
	}

	private static Drifty.PropertyCondition property(
			String name,
			String value,
			String source
	) {
		return new Drifty.PropertyCondition(name, List.of(value), source);
	}

	private static Drifty.Organization organization(
			@Nullable Map<String, Drifty.OrgActionsPolicy> policies
	) {
		return Desired.organization()
				.withActionsPolicies(policies)
				.withManaged(
						new Drifty.OrgManaged(
								Drifty.ManageMode.ONLY,
								List.of(
										Drifty.OrgGroupName.ORG_ACTIONS_POLICIES
								)
						)
				);
	}

	private static CheckResult.Entry run(
			boolean fix,
			@Nullable Map<String, Drifty.OrgActionsPolicy> policies
	) {
		return check(fix, organization(policies));
	}

	private static CheckResult.Entry check(
			boolean fix,
			Drifty.Organization organization
	) {
		var client = new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token"
		);
		CheckResult.Entry entry = new OrganizationChecker(
				client,
				fix,
				Map.of(),
				new DriftyState()
		).check(
				"acme",
				organization,
				client.listOrgRepos("acme").orElseThrow()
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
