package io.github.arlol.githubcheck.drift;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.findAll;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.actual.ActualBranchProtection;
import io.github.arlol.githubcheck.client.BranchProtectionResponse;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

/**
 * A branch protection fix GitHub accepts leaves nothing for the next check —
 * the property {@code RulesetFixConvergenceTest} states for rulesets, for the
 * group whose write is a full replacement.
 * <p>
 * That difference is why this one matters twice over. {@code PUT
 * /repos/{owner}/{repo}/branches/{branch}/protection} replaces the whole
 * protection, so a field {@link BranchProtectionDriftGroup} compares but does
 * not put is not merely left drifted: fixing any other field on that branch
 * turns it off. A config that asks for required signatures and a linear
 * history, run through a {@code --fix} that forgot one of them, is a branch
 * that ends up with less protection than it started with, reported as FIXED.
 * <p>
 * Unlike a ruleset, the request and the response here are not the same document
 * — {@code enforce_admins} goes out as a boolean and comes back as
 * {@code {"enabled": true}}, and an actor goes out as a login and comes back as
 * an object carrying one. {@link #asResponse} is that translation and nothing
 * more; it is GitHub's documented shape for the same endpoint pair, and keeping
 * it to the shape rather than the semantics is what stops the test from quietly
 * re-implementing the code it checks. A mistake in it fails the test rather
 * than hiding a failure.
 */
@ExtendWith(LoopbackWireMock.class)
class BranchProtectionFixConvergenceTest {

	private static final ObjectMapper MAPPER = new ObjectMapper()
			.setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
			.configure(
					DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
					false
			);

	private static final String URL = "/repos/owner/repo/branches/main/protection";

	private static final String SIGNATURES_URL = URL + "/required_signatures";

	/** The wrappers GitHub answers a boolean setting with. */
	private static final List<String> WRAPPED = List.of(
			"enforce_admins",
			"required_linear_history",
			"allow_force_pushes",
			"allow_deletions",
			"block_creations",
			"required_conversation_resolution",
			"lock_branch",
			"allow_fork_syncing"
	);

	private GitHubClient client;

	@BeforeEach
	void setUp(WireMockRuntimeInfo wm) {
		client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		stubFor(
				put(urlEqualTo(URL)).willReturn(
						aResponse().withStatus(200)
								.withHeader("Content-Type", "application/json")
								.withBody("{\"url\": \"x\"}")
				)
		);
		stubFor(
				post(urlEqualTo(SIGNATURES_URL))
						.willReturn(okJson("{\"enabled\": true}"))
		);
		stubFor(
				delete(urlEqualTo(SIGNATURES_URL))
						.willReturn(aResponse().withStatus(204))
		);
	}

	@Test
	void protectingABranchFromAMaximalConfigLeavesNothingToFix()
			throws Exception {
		Drifty.BranchProtection wanted = maximal();
		everyFieldDiffersFromTheSchemaDefault(wanted);

		assertThat(fixAll(group(wanted, Map.of()))).isEmpty();

		assertThat(paths(wanted, Map.of("main", written()))).isEmpty();
	}

	/**
	 * The same, starting from a branch that is protected but at every default —
	 * the update path rather than the create path, and the one that would turn
	 * a setting off by omitting it.
	 */
	@Test
	void fixingAnUnprotectedBranchTurnsNothingOffThatWasAskedFor()
			throws Exception {
		Drifty.BranchProtection wanted = maximal();
		Map<String, ActualBranchProtection> bare = Map
				.of("main", ActualTypes.branchProtection(emptyResponse()));
		assertThat(paths(wanted, bare)).isNotEmpty();

		assertThat(fixAll(group(wanted, bare))).isEmpty();

		assertThat(paths(wanted, Map.of("main", written()))).isEmpty();
	}

	/**
	 * {@code Drifty.BranchProtection} has no field a maximal fixture cannot
	 * set, so unlike the ruleset version this exempts nothing. A field added to
	 * {@code config/drifty.pkl} arrives here at its default and has to be given
	 * a value before the build goes green.
	 */
	private static void everyFieldDiffersFromTheSchemaDefault(
			Drifty.BranchProtection maximal
	) throws Exception {
		Drifty.BranchProtection defaults = Desired.branchProtection();
		for (Field field : Drifty.BranchProtection.class.getFields()) {
			assertThat(field.get(maximal))
					.as(
							"%s is at its schema default, so protecting this"
									+ " branch does not exercise it",
							field.getName()
					)
					.isNotEqualTo(field.get(defaults));
		}
	}

	private static Drifty.BranchProtection maximal() {
		return Desired.branchProtection()
				.withEnforceAdmins(true)
				.withRequiredLinearHistory(true)
				.withAllowForcePushes(true)
				.withAllowDeletions(true)
				.withBlockCreations(true)
				.withLockBranch(true)
				.withAllowForkSyncing(true)
				.withRequireConversationResolution(true)
				.withRequiredSignatures(true)
				.withStrictStatusChecks(true)
				.withRequiredStatusChecks(
						List.of(Desired.statusCheck("build", 15368L))
				)
				.withRequiredApprovingReviewCount(2L)
				.withDismissStaleReviews(true)
				.withRequireCodeOwnerReviews(true)
				.withRequireLastPushApproval(true)
				.withRestrictDismissals(true)
				.withDismissalUsers(List.of("octocat"))
				.withDismissalTeams(List.of("reviewers"))
				.withDismissalApps(List.of("dependabot"))
				.withBypassPullRequestUsers(List.of("hubot"))
				.withBypassPullRequestTeams(List.of("bots"))
				.withBypassPullRequestApps(List.of("renovate"))
				.withRestrictPushes(true)
				.withUsers(List.of("admin"))
				.withTeams(List.of("core"))
				.withApps(List.of("ci"));
	}

	/**
	 * The protection GitHub would return once it had applied the one PUT the
	 * fix sent and, after it, any write to the signatures endpoint.
	 */
	private static ActualBranchProtection written() throws Exception {
		List<LoggedRequest> requests = findAll(
				putRequestedFor(urlEqualTo(URL))
		);
		assertThat(requests).hasSize(1);
		ObjectNode body = (ObjectNode) MAPPER
				.readTree(requests.getFirst().getBodyAsString());
		ObjectNode response = asResponse(body);
		response.putObject("required_signatures")
				.put(
						"enabled",
						!findAll(postRequestedFor(urlEqualTo(SIGNATURES_URL)))
								.isEmpty()
				);
		return parsed(response);
	}

	/**
	 * The PUT body in the shape the GET answers with: each boolean setting
	 * wrapped in an {@code enabled} object, and each actor name expanded into
	 * the object that carries it. Everything else — {@code
	 * required_status_checks}, the review counts and flags — is spelled the
	 * same on both sides and is left alone.
	 */
	private static ObjectNode asResponse(ObjectNode request) {
		ObjectNode response = request.deepCopy();
		for (String field : WRAPPED) {
			JsonNode value = response.remove(field);
			if (value != null) {
				response.putObject(field).put("enabled", value.asBoolean());
			}
		}
		expandActors(response, "restrictions");
		JsonNode reviews = response.get("required_pull_request_reviews");
		if (reviews instanceof ObjectNode node) {
			expandActors(node, "dismissal_restrictions");
			expandActors(node, "bypass_pull_request_allowances");
		}
		return response;
	}

	private static void expandActors(ObjectNode parent, String field) {
		if (!(parent.get(field) instanceof ObjectNode actors)) {
			return;
		}
		expandNames(actors, "users", "login");
		expandNames(actors, "teams", "slug");
		expandNames(actors, "apps", "slug");
	}

	private static void expandNames(
			ObjectNode actors,
			String field,
			String nameField
	) {
		var names = actors.withArray(field);
		var expanded = MAPPER.createArrayNode();
		names.forEach(
				name -> expanded.addObject().put(nameField, name.asText())
		);
		actors.set(field, expanded);
	}

	private static ActualBranchProtection parsed(JsonNode response)
			throws Exception {
		return ActualTypes.branchProtection(
				MAPPER.treeToValue(response, BranchProtectionResponse.class)
		);
	}

	private static List<FixResult.Unfixed> fixAll(
			BranchProtectionDriftGroup group
	) {
		return group.detect()
				.stream()
				.flatMap(fix -> fix.fix().execute().unfixedItems().stream())
				.toList();
	}

	/** A branch that is protected, with every setting GitHub can omit off. */
	private static BranchProtectionResponse emptyResponse() {
		return new BranchProtectionResponse(
				null,
				null,
				new BranchProtectionResponse.EnforceAdmins(null, false),
				new BranchProtectionResponse.RequiredLinearHistory(false),
				new BranchProtectionResponse.AllowForcePushes(false),
				null,
				null,
				null,
				new BranchProtectionResponse.RequiredStatusChecks(
						null,
						null,
						false,
						List.of(),
						null,
						null
				),
				null,
				null,
				"main",
				null,
				null,
				null,
				null
		);
	}

	private BranchProtectionDriftGroup group(
			Drifty.BranchProtection wanted,
			Map<String, ActualBranchProtection> actual
	) {
		return new BranchProtectionDriftGroup(
				Map.of("main", wanted),
				actual,
				Map.of(),
				Set.of(),
				client,
				new RepoRef("owner", "repo")
		);
	}

	private static List<String> paths(
			Drifty.BranchProtection wanted,
			Map<String, ActualBranchProtection> actual
	) {
		return new BranchProtectionDriftGroup(
				Map.of("main", wanted),
				actual,
				Map.of(),
				Set.of(),
				null,
				new RepoRef("owner", "repo")
		).detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.map(DriftItem::path)
				.toList();
	}

	/** The empty restriction, which three empty lists alone cannot ask for. */
	@Test
	void restrictingPushesToNobodyLeavesNothingToFix() throws Exception {
		var wanted = Desired.branchProtection().withRestrictPushes(true);

		assertThat(fixAll(group(wanted, Map.of()))).isEmpty();

		assertThat(written().restrictions()).isPresent();
		assertThat(paths(wanted, Map.of("main", written()))).isEmpty();
	}

	@Test
	void liftingARestrictionToNobodyLeavesNothingToFix() throws Exception {
		var wanted = Desired.branchProtection();
		var nobody = parsed(MAPPER.readTree("""
				{"restrictions": {"users": [], "teams": [], "apps": []}}
				"""));

		assertThat(fixAll(group(wanted, Map.of("main", nobody)))).isEmpty();

		assertThat(written().restrictions()).isEmpty();
		assertThat(paths(wanted, Map.of("main", written()))).isEmpty();
	}

	/** The endpoint answers 404 on a branch that is not protected yet. */
	@Test
	void signaturesAreRequiredOnlyAfterTheProtectionExists() {
		var wanted = Desired.branchProtection().withRequiredSignatures(true);
		stubFor(
				post(urlEqualTo(SIGNATURES_URL)).inScenario("protect")
						.whenScenarioStateIs(Scenario.STARTED)
						.willReturn(aResponse().withStatus(404))
		);
		stubFor(
				put(urlEqualTo(URL)).inScenario("protect")
						.willSetStateTo("protected")
						.willReturn(okJson("{}"))
		);
		stubFor(
				post(urlEqualTo(SIGNATURES_URL)).inScenario("protect")
						.whenScenarioStateIs("protected")
						.willReturn(okJson("{\"enabled\": true}"))
		);

		assertThat(fixAll(group(wanted, Map.of()))).isEmpty();

		verify(1, postRequestedFor(urlEqualTo(SIGNATURES_URL)));
	}

	/** Signatures have their own endpoint, so nothing else is rewritten. */
	@Test
	void aSignaturesDriftAloneSendsNoPut() throws Exception {
		var on = parsed(MAPPER.readTree("""
				{"required_signatures": {"enabled": true}}
				"""));

		assertThat(
				fixAll(group(Desired.branchProtection(), Map.of("main", on)))
		).isEmpty();
		verify(1, deleteRequestedFor(urlEqualTo(SIGNATURES_URL)));

		assertThat(
				fixAll(
						group(
								Desired.branchProtection()
										.withRequiredSignatures(true),
								Map.of(
										"main",
										ActualTypes.branchProtection(
												emptyResponse()
										)
								)
						)
				)
		).isEmpty();
		verify(1, postRequestedFor(urlEqualTo(SIGNATURES_URL)));
		verify(0, putRequestedFor(urlEqualTo(URL)));
	}

	/**
	 * The PUT has no field for signatures, so whether it keeps them is read off
	 * its answer rather than assumed.
	 */
	@Test
	void aPutThatDropsSignaturesTurnsThemBackOn() throws Exception {
		var wanted = Desired.branchProtection()
				.withRequiredSignatures(true)
				.withEnforceAdmins(true);
		var signed = Map.of("main", parsed(MAPPER.readTree("""
				{"required_signatures": {"enabled": true}}
				""")));

		stubFor(put(urlEqualTo(URL)).willReturn(okJson("""
				{"required_signatures": {"enabled": true}}
				""")));
		assertThat(fixAll(group(wanted, signed))).isEmpty();
		verify(0, postRequestedFor(urlEqualTo(SIGNATURES_URL)));

		stubFor(put(urlEqualTo(URL)).willReturn(okJson("""
				{"required_signatures": {"enabled": false}}
				""")));
		assertThat(fixAll(group(wanted, signed))).isEmpty();
		verify(1, postRequestedFor(urlEqualTo(SIGNATURES_URL)));
	}

	/**
	 * The API can say "nobody may dismiss" on the way out and not on the way
	 * in, so a PUT for another field would lift what the config asks to keep.
	 */
	@Test
	void aFixThatWouldLiftNobodyMayDismissIsNotSent() throws Exception {
		var wanted = Desired.branchProtection()
				.withRestrictDismissals(true)
				.withEnforceAdmins(true);
		var nobody = Map.of("main", parsed(MAPPER.readTree("""
				{"required_pull_request_reviews": {
				  "dismiss_stale_reviews": false,
				  "require_code_owner_reviews": false,
				  "dismissal_restrictions": {
				    "users": [], "teams": [], "apps": []
				  }
				}}
				""")));

		assertThat(fixAll(group(wanted, nobody))).singleElement()
				.satisfies(unfixed -> {
					assertThat(unfixed.item().path())
							.isEqualTo("branch_protection.main.enforce_admins");
					assertThat(unfixed.reason()).contains("dismiss");
				});
		verify(0, putRequestedFor(urlEqualTo(URL)));
	}

	/** The same, where the config does not mention the restriction. */
	@Test
	void aFixThatWouldLiftAnUndeclaredNobodyMayDismissIsNotSent()
			throws Exception {
		var wanted = Desired.branchProtection().withEnforceAdmins(true);
		var nobody = Map.of("main", parsed(MAPPER.readTree("""
				{"required_pull_request_reviews": {
				  "dismiss_stale_reviews": false,
				  "require_code_owner_reviews": false,
				  "dismissal_restrictions": {
				    "users": [], "teams": [], "apps": []
				  }
				}}
				""")));

		assertThat(fixAll(group(wanted, nobody))).hasSize(2)
				.allSatisfy(
						unfixed -> assertThat(unfixed.reason())
								.contains("dismiss")
				);
		verify(0, putRequestedFor(urlEqualTo(URL)));

		// Naming somebody replaces "nobody", which the PUT can say.
		assertThat(
				fixAll(
						group(
								wanted.withDismissalUsers(List.of("octocat")),
								nobody
						)
				)
		).isEmpty();
		verify(1, putRequestedFor(urlEqualTo(URL)));
	}

	/**
	 * The PUT went through and the signatures did not: the report says both,
	 * and the next run has only the signatures left.
	 */
	@Test
	void signaturesThatFailAfterThePutAreReportedAsJustThat() throws Exception {
		stubFor(
				post(urlEqualTo(SIGNATURES_URL)).willReturn(
						aResponse().withStatus(404).withBody("Not Found")
				)
		);
		var wanted = Desired.branchProtection()
				.withRequiredSignatures(true)
				.withEnforceAdmins(true);
		var signed = Map.of("main", parsed(MAPPER.readTree("""
				{"required_signatures": {"enabled": true}}
				""")));

		for (var actual : List
				.of(Map.<String, ActualBranchProtection>of(), signed)) {
			var group = group(wanted, actual);
			var outcome = DriftFixer.applyFixes(Map.of(group, group.detect()));

			assertThat(outcome.fixed()).isEmpty();
			assertThat(outcome.unfixed()).singleElement()
					.satisfies(
							unfixed -> assertThat(unfixed.reason())
									.startsWith("the protection was written")
									.contains("404", "signed commits")
					);
		}

		var protectedOnly = parsed(MAPPER.readTree("""
				{"enforce_admins": {"enabled": true}}
				"""));
		assertThat(paths(wanted, Map.of("main", protectedOnly)))
				.containsExactly("branch_protection.main.required_signatures");
	}

	/**
	 * GitHub binds a check sent without an app to the one that last reported it
	 * and answers -1 as no app (both seen on 2026-12-26). Neither may come back
	 * as drift.
	 */
	@Test
	void theAppGitHubPicksForAnUndeclaredOneIsNotDrift() throws Exception {
		var wanted = Desired.branchProtection()
				.withRequiredStatusChecks(
						List.of(Desired.statusCheck("build"))
				);

		assertThat(fixAll(group(wanted, Map.of()))).isEmpty();

		assertThat(sentChecks()).isEqualTo("[{\"context\":\"build\"}]");
		assertThat(paths(wanted, Map.of("main", checks("build", "15368"))))
				.isEmpty();
	}

	@Test
	void anyAppIsDeclaredAsMinusOne() throws Exception {
		var wanted = Desired.branchProtection()
				.withRequiredStatusChecks(
						List.of(Desired.statusCheck("build", -1L))
				);
		var bound = Map.of("main", checks("build", "15368"));

		assertThat(paths(wanted, bound)).containsExactly(
				"branch_protection.main.required_status_checks"
		);
		assertThat(fixAll(group(wanted, bound))).isEmpty();

		assertThat(sentChecks())
				.isEqualTo("[{\"context\":\"build\",\"app_id\":-1}]");
		assertThat(paths(wanted, Map.of("main", checks("build", "null"))))
				.isEmpty();
	}

	/** The PUT replaces the checks, so it carries what nobody declared. */
	@Test
	void anotherFixKeepsTheAppOfACheckThatDeclaresNone() throws Exception {
		var wanted = Desired.branchProtection()
				.withEnforceAdmins(true)
				.withRequiredStatusChecks(
						List.of(Desired.statusCheck("build"))
				);

		assertThat(
				fixAll(group(wanted, Map.of("main", checks("build", "15368"))))
		).isEmpty();
		assertThat(sentChecks())
				.isEqualTo("[{\"context\":\"build\",\"app_id\":15368}]");

		WireMock.resetAllRequests();
		assertThat(
				fixAll(group(wanted, Map.of("main", checks("build", "null"))))
		).isEmpty();
		assertThat(sentChecks())
				.isEqualTo("[{\"context\":\"build\",\"app_id\":-1}]");
	}

	/**
	 * An empty section would switch "Require status checks" on (seen on
	 * 2026-12-29). Sent for a new protection, for one that has it off, and
	 * where the config drops the last check.
	 */
	@Test
	void aConfigWithoutChecksSwitchesThemOff() throws Exception {
		var wanted = Desired.branchProtection().withEnforceAdmins(true);
		for (var actual : List.of(
				Map.<String, ActualBranchProtection>of(),
				Map.of("main", parsed(MAPPER.readTree("{}"))),
				Map.of("main", checks("build", "15368"))
		)) {
			WireMock.resetAllRequests();

			assertThat(fixAll(group(wanted, actual))).isEmpty();

			assertThat(sentStatusChecks()).isEqualTo("null");
			assertThat(paths(wanted, Map.of("main", written()))).isEmpty();
		}
	}

	/** Without the section, strict would drift again on every run. */
	@Test
	void strictWithoutChecksIsStillWritten() throws Exception {
		var wanted = Desired.branchProtection().withStrictStatusChecks(true);

		assertThat(
				fixAll(group(wanted, Map.of("main", checks("build", "15368"))))
		).isEmpty();

		assertThat(sentStatusChecks())
				.isEqualTo("{\"strict\":true,\"checks\":[]}");
		assertThat(paths(wanted, Map.of("main", written()))).isEmpty();
	}

	/** drifty itself left many protections like this. */
	@Test
	void statusChecksSwitchedOnWithoutACheckAreNotDrift() throws Exception {
		var empty = parsed(MAPPER.readTree("""
				{"required_status_checks": {"strict": false, "checks": []}}
				"""));

		assertThat(paths(Desired.branchProtection(), Map.of("main", empty)))
				.isEmpty();
	}

	private static ActualBranchProtection checks(String context, String appId)
			throws Exception {
		return parsed(MAPPER.readTree("""
				{"required_status_checks": {"strict": false, "checks": [
				  {"context": "%s", "app_id": %s}
				]}}
				""".formatted(context, appId)));
	}

	private static String sentChecks() throws Exception {
		return sentBody().at("/required_status_checks/checks").toString();
	}

	private static String sentStatusChecks() throws Exception {
		return sentBody().path("required_status_checks").toString();
	}

	private static JsonNode sentBody() throws Exception {
		var requests = findAll(putRequestedFor(urlEqualTo(URL)));
		assertThat(requests).hasSize(1);
		return MAPPER.readTree(requests.getFirst().getBodyAsString());
	}

}
