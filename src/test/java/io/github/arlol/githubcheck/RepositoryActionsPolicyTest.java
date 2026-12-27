package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.github.tomakehurst.wiremock.http.RequestMethod;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.ActionsPolicyServer;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.GraphQlStub;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;

/**
 * A repository's Actions policy, checked and fixed against a GitHub that keeps
 * what it is told: {@code actions_permissions},
 * {@code fork_pull_request_approval}, {@code artifact_and_log_retention},
 * {@code actions_access_level} and {@code private_fork_pull_request_workflows}.
 * <p>
 * Through the whole checker rather than one group at a time, because the
 * promises are about all of it: that an undeclared field sends nothing, and
 * that a second run after a fix finds nothing.
 */
class RepositoryActionsPolicyTest {

	private static final String GROUP = "private_fork_pull_request_workflows.";

	private static final ActionsPolicyServer POLICY = new ActionsPolicyServer();

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(POLICY))
			.build();

	@BeforeEach
	void setUp() {
		POLICY.reset();
		wm.stubFor(any(anyUrl()).willReturn(ok()));
		wm.stubFor(get(urlPathEqualTo("/orgs/acme/repos")).willReturn(okJson("""
				[{"name": "widget", "archived": false, "visibility": "public"}]
				""")));
		stubDetails("public");
	}

	private static void stubDetails(String visibility) {
		stubDetails(visibility, "Organization");
	}

	private static void stubDetails(String visibility, String ownerType) {
		wm.stubFor(
				get(urlPathEqualTo("/repos/acme/widget")).willReturn(
						okJson(
								PatchResponse.REPOSITORY.replace(
										"\"visibility\": \"public\"",
										"\"owner\": {\"login\": \"acme\", \"type\": \""
												+ ownerType
												+ "\"}, \"visibility\": \""
												+ visibility + "\""
								)
						)
				)
		);
	}

	// ─── Undeclared ──────────────────────────────────────────────────────

	@Test
	void anUndeclaredPolicySendsNothingAndIsNotCompared() throws Exception {
		POLICY.permissions("""
				{"enabled": true, "allowed_actions": "local_only",
				 "sha_pinning_required": true}
				""");

		assertThat(run(true, UnaryOperator.identity()).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(POLICY.requests()).isEmpty();
	}

	@Test
	void aGroupLeftOutOfManagedSendsNothing() throws Exception {
		CheckResult.Entry entry = check(
				false,
				teamPolicy(Desired.repository("widget")).withManaged(
						new Drifty.Managed(
								Drifty.ManageMode.ONLY,
								List.of(Drifty.GroupName.TOPICS)
						)
				)
		);

		assertThat(entry.status()).isEqualTo(CheckResult.Status.OK);
		assertThat(POLICY.requests()).isEmpty();
	}

	/** One request a declared field needs, and none for its neighbours. */
	@ParameterizedTest(name = "{0}")
	@MethodSource
	void aDeclaredFieldCostsOnlyItsOwnRequests(
			String field,
			UnaryOperator<Drifty.Repository> declare,
			List<String> requests
	) throws Exception {
		run(false, declare);

		assertThat(POLICY.requests()).as(field)
				.containsExactlyInAnyOrderElementsOf(requests);
	}

	static Stream<Arguments> aDeclaredFieldCostsOnlyItsOwnRequests() {
		return Stream.of(
				declared(
						"enabled",
						permissions(p -> p.withEnabled(true)),
						"GET "
				),
				declared(
						"allowedActions",
						permissions(
								p -> p.withAllowedActions(
										Drifty.AllowedActions.SELECTED
								)
						),
						"GET "
				),
				declared(
						"shaPinningRequired",
						permissions(p -> p.withShaPinningRequired(true)),
						"GET "
				),
				declared(
						"forkPullRequestApproval",
						r -> r.withForkPullRequestApproval(
								Drifty.ForkPullRequestApproval.FIRST_TIME_CONTRIBUTORS
						),
						"GET /fork-pr-contributor-approval"
				),
				declared(
						"artifactAndLogRetentionDays",
						r -> r.withArtifactAndLogRetentionDays(30L),
						"GET /artifact-and-log-retention"
				)
		);
	}

	private static Arguments declared(
			String field,
			UnaryOperator<Drifty.Repository> declare,
			String... requests
	) {
		return Arguments.of(field, declare, List.of(requests));
	}

	/**
	 * {@code selected} on GitHub is not by itself a reason to ask for the list:
	 * only a config that declares one compares it.
	 */
	@Test
	void theAllowListIsReadOnlyWhenDeclared() throws Exception {
		POLICY.permissions("""
				{"enabled": true, "allowed_actions": "selected",
				 "sha_pinning_required": false}
				""");

		run(false, permissions(p -> p.withShaPinningRequired(true)));
		assertThat(POLICY.requests()).containsExactly("GET ");

		run(false, RepositoryActionsPolicyTest::teamPolicy);
		assertThat(POLICY.requests()).contains("GET /selected-actions");
	}

	// ─── Drift ───────────────────────────────────────────────────────────

	@Test
	void everyDeclaredFieldIsReported() throws Exception {
		CheckResult.Entry entry = run(
				false,
				RepositoryActionsPolicyTest::teamPolicy
		);

		assertThat(entry.diffs()).containsExactlyInAnyOrder(
				"actions_permissions.allowed_actions: want=selected got=all",
				"actions_permissions.sha_pinning_required: want=true got=false",
				"actions_permissions.selected_actions.github_owned_allowed: want=true got=null",
				"actions_permissions.selected_actions.verified_allowed: want=false got=null",
				"actions_permissions.selected_actions.patterns_allowed: want=[acme/*, octo/action@*] got=null",
				"fork_pull_request_approval: want=all_external_contributors got=first_time_contributors",
				"artifact_and_log_retention.days: want=30 got=90"
		);
		assertThat(entry.fixPreview()).containsExactlyInAnyOrder(
				"actions_permissions",
				"fork_pull_request_approval",
				"artifact_and_log_retention"
		);
	}

	@Test
	void theAllowListIsComparedEntryByEntry() throws Exception {
		POLICY.permissions("""
				{"enabled": true, "allowed_actions": "selected",
				 "sha_pinning_required": true}
				""");
		POLICY.selectedActions("""
				{"github_owned_allowed": true, "verified_allowed": false,
				 "patterns_allowed": ["octo/action@*", "stray/*"]}
				""");

		assertThat(
				run(false, permissions(RepositoryActionsPolicyTest::selected))
						.diffs()
		).containsExactly(
				"actions_permissions.selected_actions.patterns_allowed missing: [acme/*], extra: [stray/*]"
		);
	}

	/** The list is compared field by field, like the policy it belongs to. */
	@ParameterizedTest(name = "{0}")
	@MethodSource("allowListFields")
	void anUndeclaredAllowListFieldIsNotCompared(
			String field,
			UnaryOperator<Drifty.Repository> declare,
			String diff,
			String after
	) throws Exception {
		POLICY.permissions(policy(true, "selected", false));
		POLICY.selectedActions(HARDENED);

		assertThat(run(false, declare).diffs()).as(field)
				.containsExactly(
						"actions_permissions.selected_actions." + diff
				);
	}

	/** Declared empty, it is a list of nothing to read or write. */
	@Test
	void anAllowListThatDeclaresNothingIsNotRead() throws Exception {
		POLICY.permissions(policy(true, "selected", false));

		assertThat(run(true, allowList(UnaryOperator.identity())).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(POLICY.requests()).containsExactly("GET ");
	}

	/**
	 * GitHub answers 409 for the list of a repository whose Actions are off,
	 * whatever it says is allowed there.
	 */
	@Test
	void theAllowListIsNotReadWhileActionsIsOff() throws Exception {
		POLICY.permissions(policy(false, "selected", false));
		POLICY.reportWhileOff();

		assertThat(
				run(false, permissions(RepositoryActionsPolicyTest::selected))
						.status()
		).isEqualTo(CheckResult.Status.OK);
		assertThat(POLICY.requests()).containsExactly("GET ");
	}

	/**
	 * GitHub reports neither the allowed actions nor the pinning of a
	 * repository whose Actions are off, so comparing them would be drift no fix
	 * clears.
	 */
	@Test
	void whileActionsIsOffNothingElseIsCompared() throws Exception {
		POLICY.permissions("{\"enabled\": false}");

		assertThat(
				run(false, permissions(RepositoryActionsPolicyTest::selected))
						.status()
		).isEqualTo(CheckResult.Status.OK);
		assertThat(
				run(
						false,
						permissions(
								p -> selected(p).withEnabled(false)
										.withShaPinningRequired(true)
						)
				).status()
		).isEqualTo(CheckResult.Status.OK);
	}

	// ─── Fixes ───────────────────────────────────────────────────────────

	/** Fixed, and then nothing left to fix — from three starting points. */
	@ParameterizedTest(name = "from {0}")
	@MethodSource
	void aFixConverges(String start) throws Exception {
		POLICY.permissions(start);
		UnaryOperator<Drifty.Repository> declare = r -> {
			var policy = teamPolicy(r);
			return policy.withActionsPermissions(
					policy.actionsPermissions.withEnabled(true)
			);
		};

		CheckResult.Entry fixed = run(true, declare);

		assertThat(fixed.fixReports()).isNotEmpty()
				.allSatisfy(
						report -> assertThat(report.fixed())
								.as(report.message())
								.isTrue()
				);
		assertThat(run(false, declare).diffs()).isEmpty();
	}

	static Stream<String> aFixConverges() {
		return Stream.of(
				"{\"enabled\": true, \"allowed_actions\": \"all\", \"sha_pinning_required\": false}",
				"{\"enabled\": true, \"allowed_actions\": \"selected\", \"sha_pinning_required\": false}",
				"{\"enabled\": false}"
		);
	}

	/**
	 * Each field is fixed alone here against a GitHub holding a non-default
	 * value in both of the others.
	 */
	@ParameterizedTest(name = "{0}")
	@MethodSource
	void fixingOneFieldLeavesTheUndeclaredOnesAsTheyWere(
			String field,
			UnaryOperator<Drifty.Repository> declare,
			String before,
			String after
	) throws Exception {
		POLICY.permissions(before);

		assertThat(run(true, declare).status())
				.isEqualTo(CheckResult.Status.OK);

		assertThat(POLICY.permissions().toString()).as(field)
				.isEqualToIgnoringWhitespace(after);
		assertThat(POLICY.requests()).as("the allow-list is not touched")
				.doesNotContain("PUT /selected-actions");
	}

	static Stream<Arguments> fixingOneFieldLeavesTheUndeclaredOnesAsTheyWere() {
		return Stream.of(
				Arguments.of(
						"enabled",
						permissions(p -> p.withEnabled(false)),
						policy(true, "selected", true),
						policy(false, "selected", true)
				),
				Arguments.of(
						"allowedActions",
						permissions(
								p -> p.withAllowedActions(
										Drifty.AllowedActions.LOCAL_ONLY
								)
						),
						policy(true, "selected", true),
						policy(true, "local_only", true)
				),
				Arguments.of(
						"shaPinningRequired",
						permissions(p -> p.withShaPinningRequired(true)),
						policy(true, "selected", false),
						policy(true, "selected", true)
				)
		);
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("allowListFields")
	void fixingOneAllowListFieldLeavesTheUndeclaredOnesAsTheyWere(
			String field,
			UnaryOperator<Drifty.Repository> declare,
			String diff,
			String after
	) throws Exception {
		POLICY.permissions(policy(true, "selected", false));
		POLICY.selectedActions(HARDENED);

		assertThat(run(true, declare).status())
				.isEqualTo(CheckResult.Status.OK);

		assertThat(POLICY.selectedActions().toString()).as(field)
				.isEqualToIgnoringWhitespace(after);
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("allowListFields")
	void turningSelectedOnKeepsTheUndeclaredAllowListFields(
			String field,
			UnaryOperator<Drifty.Repository> declare,
			String diff,
			String after
	) throws Exception {
		POLICY.selectedActions(HARDENED);

		assertThat(run(true, declare).status())
				.isEqualTo(CheckResult.Status.OK);

		assertThat(POLICY.selectedActions().toString()).as(field)
				.isEqualToIgnoringWhitespace(after);
		assertThat(POLICY.requests()).containsSubsequence(
				"PUT ",
				"PUT /selected-actions",
				"GET /selected-actions"
		);
		assertThat(run(false, declare).diffs()).isEmpty();
	}

	/** Only the fix that turned "selected" on has read the list. */
	@ParameterizedTest(name = "{0}")
	@MethodSource("allowListFields")
	void aListRefusedAfterSelectedIsTurnedOnIsNotFixed(
			String field,
			UnaryOperator<Drifty.Repository> declare,
			String diff,
			String after
	) throws Exception {
		POLICY.selectedActions(HARDENED);
		POLICY.refuse(body -> body.has("patterns_allowed"), "Invalid pattern");

		assertThat(failures(run(true, declare))).as(field)
				.singleElement()
				.asString()
				.startsWith("actions_permissions.selected_actions.")
				.contains(": FAILED (", "Invalid pattern");
	}

	/** An allow-list whose every field differs from what the cases declare. */
	private static final String HARDENED = allowList(
			false,
			true,
			"\"hand/added\""
	);

	static Stream<Arguments> allowListFields() {
		return Stream
				.of(
						Arguments.of(
								"githubOwnedAllowed",
								allowList(
										list -> list
												.withGithubOwnedAllowed(true)
								),
								"github_owned_allowed: want=true got=false",
								allowList(true, true, "\"hand/added\"")
						),
						Arguments.of(
								"verifiedAllowed",
								allowList(
										list -> list.withVerifiedAllowed(false)
								),
								"verified_allowed: want=false got=true",
								allowList(false, false, "\"hand/added\"")
						),
						Arguments.of(
								"patternsAllowed",
								allowList(
										list -> list.withPatternsAllowed(
												List.of("acme/*")
										)
								),
								"patterns_allowed missing: [acme/*], extra: [hand/added]",
								allowList(false, true, "\"acme/*\"")
						),
						Arguments.of(
								"patternsAllowed, declared empty",
								allowList(
										list -> list
												.withPatternsAllowed(List.of())
								),
								"patterns_allowed extra: [hand/added]",
								allowList(false, true, "")
						)
				);
	}

	private static String allowList(
			boolean githubOwned,
			boolean verified,
			String patterns
	) {
		return "{\"github_owned_allowed\":%s,\"verified_allowed\":%s,\"patterns_allowed\":[%s]}"
				.formatted(githubOwned, verified, patterns);
	}

	/**
	 * What GitHub leaves out of its answer is left out of the PUT, not sent as
	 * a {@code false} nobody declared.
	 */
	@Test
	void anAllowListFieldGitHubDoesNotReportIsNotWritten() throws Exception {
		POLICY.permissions(policy(true, "selected", false));
		POLICY.selectedActions(
				"{\"github_owned_allowed\": false, \"patterns_allowed\": []}"
		);

		run(
				true,
				allowList(list -> list.withPatternsAllowed(List.of("acme/*")))
		);

		assertThat(
				wm.findAll(
						putRequestedFor(
								urlPathEqualTo(
										"/repos/acme/widget/actions/permissions/selected-actions"
								)
						)
				)
		).singleElement()
				.satisfies(
						put -> assertThat(put.getBodyAsString()).isEqualTo(
								"{\"github_owned_allowed\":false,\"patterns_allowed\":[\"acme/*\"]}"
						)
				);
	}

	/**
	 * GitHub answers {@code false} for the pinning while Actions is off,
	 * whatever it holds. Sending that back switched the pinning off.
	 */
	@Test
	void turningActionsOnKeepsAnUndeclaredPinning() throws Exception {
		POLICY.permissions(policy(false, "selected", true));

		assertThat(run(true, permissions(p -> p.withEnabled(true))).status())
				.isEqualTo(CheckResult.Status.OK);

		assertThat(POLICY.permissions().toString())
				.isEqualTo(policy(true, "selected", true));
	}

	@Test
	void aPinningDeclaredOffIsSentWhereGitHubDoesNotShowIt() throws Exception {
		POLICY.permissions(policy(false, "all", true));
		var declare = permissions(
				p -> p.withEnabled(true).withShaPinningRequired(false)
		);

		assertThat(run(true, declare).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(run(false, declare).diffs()).isEmpty();
	}

	private static String policy(boolean enabled, String allowed, boolean sha) {
		return "{\"allowed_actions\":\"%s\",\"sha_pinning_required\":%s,\"enabled\":%s}"
				.formatted(allowed, sha, enabled);
	}

	/**
	 * An organization that forbids one value fails that field with GitHub's
	 * reason, and the ones it accepts are still applied and stay applied.
	 */
	@Test
	void aRefusedFieldFailsWithTheReasonAndTheOthersAreApplied()
			throws Exception {
		POLICY.permissions(policy(true, "all", false));
		POLICY.refuse(
				body -> body.path("allowed_actions")
						.asText()
						.equals("local_only"),
				"The organization forbids it"
		);

		CheckResult.Entry entry = run(
				true,
				permissions(
						p -> p.withEnabled(true)
								.withAllowedActions(
										Drifty.AllowedActions.LOCAL_ONLY
								)
								.withShaPinningRequired(true)
				)
		);

		assertThat(entry.status()).isEqualTo(CheckResult.Status.DRIFT);
		assertThat(failures(entry)).singleElement()
				.asString()
				.startsWith("actions_permissions.allowed_actions: FAILED")
				.contains("HTTP 409", "The organization forbids it");
		assertThat(POLICY.permissions().path("enabled").asBoolean()).isTrue();
		assertThat(
				POLICY.permissions().path("sha_pinning_required").asBoolean()
		).isTrue();
	}

	/**
	 * Turning Actions on is the one write that has to take the other declared
	 * fields along: on its own it lets everything run that the config forbids.
	 */
	@Test
	void actionsStaysOffWhenTheRestOfThePolicyIsRefused() throws Exception {
		POLICY.permissions("{\"enabled\": false}");
		POLICY.refuse(
				body -> body.path("sha_pinning_required").asBoolean(),
				"The organization forbids it"
		);

		CheckResult.Entry entry = run(
				true,
				permissions(
						p -> selected(p).withEnabled(true)
								.withShaPinningRequired(true)
				)
		);

		assertThat(POLICY.permissions().path("enabled").asBoolean()).isFalse();
		assertThat(entry.fixReports()).noneMatch(CheckResult.FixReport::fixed);
		assertThat(failures(entry))
				.filteredOn(
						message -> message
								.contains("The organization forbids it")
				)
				.hasSize(3);
		assertThat(POLICY.requests()).containsOnlyOnce("PUT ");
	}

	/** One bad pattern does not blame the two switches beside it. */
	@Test
	void aRefusedPatternFailsAlone() throws Exception {
		POLICY.permissions(policy(true, "selected", false));
		POLICY.selectedActions("""
				{"github_owned_allowed": false, "verified_allowed": true,
				 "patterns_allowed": []}
				""");
		POLICY.refuse(
				body -> !body.path("patterns_allowed").isEmpty(),
				"Patterns are not available"
		);

		CheckResult.Entry entry = run(
				true,
				permissions(RepositoryActionsPolicyTest::selected)
		);

		assertThat(failures(entry)).singleElement()
				.asString()
				.startsWith(
						"actions_permissions.selected_actions.patterns_allowed: FAILED"
				)
				.contains("Patterns are not available");
	}

	/**
	 * Every one of these PUTs answers 204 with no body, so what was applied is
	 * only known by reading it again.
	 */
	@Test
	void aWriteGitHubAcceptsWithoutApplyingFails() throws Exception {
		POLICY.permissions(policy(true, "selected", false));
		POLICY.ignoreWrites();

		CheckResult.Entry entry = run(
				true,
				RepositoryActionsPolicyTest::teamPolicy
		);

		assertThat(entry.fixReports()).noneMatch(CheckResult.FixReport::fixed);
		assertThat(failures(entry)).contains(
				"actions_permissions.sha_pinning_required: FAILED (GitHub accepted the change but did not apply it: it still reports false)",
				"fork_pull_request_approval: FAILED (GitHub accepted the change but did not apply it: it still reports first_time_contributors)",
				"artifact_and_log_retention.days: FAILED (GitHub accepted the change but did not apply it: it still reports 90)"
		);
	}

	// ─── What a repository cannot have ───────────────────────────────────

	@ParameterizedTest
	@ValueSource(strings = { "private", "internal" })
	void forkApprovalIsUnavailableUnlessPublic(String visibility)
			throws Exception {
		stubDetails(visibility);
		UnaryOperator<Drifty.Repository> declare = r -> r
				.withForkPullRequestApproval(
						Drifty.ForkPullRequestApproval.ALL_EXTERNAL_CONTRIBUTORS
				);

		CheckResult.Entry checked = run(false, declare);

		assertThat(checked.diffs()).singleElement()
				.asString()
				.startsWith(
						"fork_pull_request_approval: want=all_external_contributors unavailable: "
				)
				.contains("public");
		assertThat(checked.fixPreview()).isEmpty();
		assertThat(failures(run(true, declare))).singleElement()
				.asString()
				.contains("fork_pull_request_approval: UNAVAILABLE (")
				.contains("public");
		assertThat(POLICY.requests()).isEmpty();
	}

	/** GitHub states the most it accepts here, so a longer one is not sent. */
	@Test
	void retentionBeyondTheMaximumIsUnavailable() throws Exception {
		UnaryOperator<Drifty.Repository> declare = r -> r
				.withArtifactAndLogRetentionDays(400L);

		CheckResult.Entry checked = run(false, declare);

		assertThat(checked.diffs()).singleElement()
				.asString()
				.startsWith(
						"artifact_and_log_retention.days: want=400 unavailable: "
				)
				.contains("at most 90 days");
		assertThat(checked.fixPreview()).isEmpty();
		assertThat(failures(run(true, declare))).hasSize(1);
		assertThat(POLICY.requests())
				.doesNotContain("PUT /artifact-and-log-retention");
	}

	/**
	 * GitHub enables no workflow while Actions is off, so the policy that turns
	 * it on has to go first.
	 */
	@Test
	void thePolicyIsSetBeforeAWorkflowIsEnabled() throws Exception {
		POLICY.permissions("{\"enabled\": false}");
		wm.stubFor(GraphQlStub.workflowFiles("nightly.yaml"));
		wm.stubFor(
				get(
						urlPathEqualTo("/repos/acme/widget/actions/workflows")
				).willReturn(okJson("""
						{"workflows": [{"id": 7, "state": "disabled_inactivity",
						  "path": ".github/workflows/nightly.yaml"}]}
						"""))
		);

		check(
				true,
				permissions(p -> p.withEnabled(true))
						.apply(Desired.repository("widget"))
						.withManaged(
								new Drifty.Managed(
										Drifty.ManageMode.ONLY,
										List.of(
												Drifty.GroupName.ACTIONS_PERMISSIONS,
												Drifty.GroupName.WORKFLOW_STATE
										)
								)
						)
		);

		// WireMock lists the latest request first.
		assertThat(
				wm.getAllServeEvents()
						.reversed()
						.stream()
						.map(ServeEvent::getRequest)
						.filter(r -> RequestMethod.PUT.equals(r.getMethod()))
						.map(LoggedRequest::getUrl)
		).containsExactly(
				"/repos/acme/widget/actions/permissions",
				"/repos/acme/widget/actions/workflows/7/enable"
		);
	}

	// ─── Private and internal repositories ───────────────────────────────

	@ParameterizedTest
	@ValueSource(strings = { "private", "internal" })
	void sharingAndForkWorkflowsAreFixedUnlessPublic(String visibility)
			throws Exception {
		stubDetails(visibility);

		CheckResult.Entry checked = run(
				false,
				RepositoryActionsPolicyTest::sharedAndTrustingForks
		);

		assertThat(checked.diffs()).containsExactly(
				"actions_access_level: want=organization got=none",
				"private_fork_pull_request_workflows.run_workflows: want=true got=false",
				"private_fork_pull_request_workflows.send_write_tokens: want=true got=false",
				"private_fork_pull_request_workflows.send_secrets_and_variables: want=true got=false",
				"private_fork_pull_request_workflows.require_approval: want=true got=false"
		);
		assertThat(checked.fixPreview()).containsExactlyInAnyOrder(
				"actions_access_level",
				"private_fork_pull_request_workflows"
		);
		assertThat(
				run(true, RepositoryActionsPolicyTest::sharedAndTrustingForks)
						.status()
		).isEqualTo(CheckResult.Status.OK);
		assertThat(POLICY.access()).isEqualTo("organization");
		assertThat(POLICY.forkWorkflows().toString())
				.isEqualTo(forkWorkflows(true, true, true, true));
		assertThat(
				run(false, RepositoryActionsPolicyTest::sharedAndTrustingForks)
						.diffs()
		).isEmpty();
	}

	/** GitHub answers 422 for both there, so neither is asked for. */
	@Test
	void sharingAndForkWorkflowsAreUnavailableOnAPublicRepository()
			throws Exception {
		UnaryOperator<Drifty.Repository> declare = r -> forks(
				f -> f.withRunWorkflows(true).withRequireApproval(true)
		).apply(r.withActionsAccessLevel(Drifty.ActionsAccessLevel.NONE));
		String reason = "GitHub offers this on private and internal repositories only";

		CheckResult.Entry checked = run(false, declare);

		assertThat(checked.diffs()).containsExactly(
				"actions_access_level: want=none unavailable: " + reason,
				"private_fork_pull_request_workflows.run_workflows: want=true unavailable: "
						+ reason,
				"private_fork_pull_request_workflows.require_approval: want=true unavailable: "
						+ reason
		);
		assertThat(checked.fixPreview()).isEmpty();
		assertThat(failures(run(true, declare))).hasSize(3)
				.allMatch(message -> message.endsWith("(" + reason + ")"));
		assertThat(POLICY.requests()).isEmpty();
	}

	/** Undeclared, a public repository has nothing to report either. */
	@ParameterizedTest
	@ValueSource(strings = { "public", "private" })
	void undeclaredSharingAndForkWorkflowsSendNothing(String visibility)
			throws Exception {
		stubDetails(visibility);
		POLICY.access("organization");
		POLICY.forkWorkflows(forkWorkflows(true, true, true, true));

		assertThat(run(true, UnaryOperator.identity()).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(POLICY.requests()).isEmpty();
	}

	/**
	 * Each value belongs to one kind of owner. GitHub's description says so of
	 * {@code user} and {@code organization}; who may use {@code enterprise} it
	 * leaves open, so that one is sent and GitHub decides.
	 */
	@ParameterizedTest(name = "{0} on a repository of a {1}")
	@CsvSource(
		{ "USER, Organization, a personal account",
				"ORGANIZATION, User, an organization" }
	)
	void anAccessLevelOfTheOtherKindOfOwnerIsUnavailable(
			Drifty.ActionsAccessLevel level,
			String ownerType,
			String owner
	) throws Exception {
		stubDetails("private", ownerType);
		UnaryOperator<Drifty.Repository> declare = r -> r
				.withActionsAccessLevel(level);

		CheckResult.Entry checked = run(false, declare);

		assertThat(checked.diffs()).singleElement()
				.asString()
				.startsWith(
						"actions_access_level: want=" + level + " unavailable: "
				)
				.contains(owner);
		assertThat(checked.fixPreview()).isEmpty();
		assertThat(failures(run(true, declare))).hasSize(1);
		assertThat(POLICY.requests()).doesNotContain("PUT /access");
	}

	@ParameterizedTest(name = "{0} on a repository of a {1}")
	@CsvSource(
		{ "USER, User", "NONE, User", "ENTERPRISE, User", "NONE, Organization",
				"ORGANIZATION, Organization", "ENTERPRISE, Organization" }
	)
	void anAccessLevelThatFitsTheOwnerIsWritten(
			Drifty.ActionsAccessLevel level,
			String ownerType
	) throws Exception {
		stubDetails("private", ownerType);
		POLICY.access(
				level == Drifty.ActionsAccessLevel.NONE ? "user" : "none"
		);

		assertThat(run(true, r -> r.withActionsAccessLevel(level)).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(POLICY.access()).isEqualTo(level.toString());
	}

	/** Each alone; switching workflows off clears the others on GitHub. */
	@ParameterizedTest(name = "{0}")
	@MethodSource
	void fixingOneForkFieldLeavesTheUndeclaredOnesAsTheyWere(
			String field,
			UnaryOperator<Drifty.Repository> declare,
			String before,
			String after
	) throws Exception {
		stubDetails("private");
		POLICY.forkWorkflows(before);

		assertThat(run(false, declare).diffs()).singleElement()
				.asString()
				.startsWith("private_fork_pull_request_workflows." + field);
		assertThat(run(true, declare).status())
				.isEqualTo(CheckResult.Status.OK);

		assertThat(POLICY.forkWorkflows().toString()).as(field)
				.isEqualTo(after);
	}

	static Stream<Arguments> fixingOneForkFieldLeavesTheUndeclaredOnesAsTheyWere() {
		return Stream.of(
				Arguments.of(
						"run_workflows",
						forks(f -> f.withRunWorkflows(false)),
						forkWorkflows(true, true, true, true),
						forkWorkflows(false, false, false, false)
				),
				Arguments.of(
						"send_write_tokens",
						forks(f -> f.withSendWriteTokens(false)),
						forkWorkflows(true, true, true, true),
						forkWorkflows(true, false, true, true)
				),
				Arguments.of(
						"send_secrets_and_variables",
						forks(f -> f.withSendSecretsAndVariables(false)),
						forkWorkflows(true, true, true, true),
						forkWorkflows(true, true, false, true)
				),
				Arguments.of(
						"require_approval",
						forks(f -> f.withRequireApproval(true)),
						forkWorkflows(true, true, true, false),
						forkWorkflows(true, true, true, true)
				)
		);
	}

	/** GitHub keeps none of the three then, so a fix could never settle it. */
	@ParameterizedTest(name = "run_workflows declared: {0}")
	@ValueSource(booleans = { true, false })
	void nothingElseIsComparedWhileForkWorkflowsAreOff(boolean declared)
			throws Exception {
		stubDetails("private");
		POLICY.forkWorkflows(forkWorkflows(false, false, false, false));
		UnaryOperator<Drifty.Repository> declare = forks(
				f -> f.withRunWorkflows(declared ? false : null)
						.withSendWriteTokens(true)
						.withSendSecretsAndVariables(true)
						.withRequireApproval(true)
		);

		assertThat(run(false, declare).diffs()).isEmpty();
		assertThat(run(true, declare).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(POLICY.requests()).noneMatch(r -> r.startsWith("PUT"));
	}

	@ParameterizedTest(name = "require_approval declared: {0}")
	@ValueSource(booleans = { true, false })
	void switchingForkWorkflowsOffSettlesWhateverElseIsDeclared(
			boolean approval
	) throws Exception {
		stubDetails("private");
		POLICY.forkWorkflows(forkWorkflows(true, true, false, !approval));
		UnaryOperator<Drifty.Repository> declare = forks(
				f -> f.withRunWorkflows(false).withRequireApproval(approval)
		);

		assertThat(run(false, declare).diffs())
				.containsExactly(GROUP + "run_workflows: want=false got=true");
		assertThat(run(true, declare).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(run(false, declare).diffs()).isEmpty();
	}

	/**
	 * A fix that gives forks more must not leave behind the approval declared
	 * beside it, so a refused request is not taken apart.
	 */
	@ParameterizedTest(name = "{0}")
	@MethodSource
	void nothingIsLoosenedWithoutTheRestOfWhatIsDeclared(
			String loosened,
			UnaryOperator<Drifty.Repository> declare,
			String before,
			String refusedField
	) throws Exception {
		stubDetails("private");
		POLICY.forkWorkflows(before);
		POLICY.refuse(
				body -> body.path(refusedField).asBoolean() == refusedField
						.startsWith("require"),
				"The organization forbids it"
		);

		CheckResult.Entry entry = run(true, declare);

		assertThat(POLICY.forkWorkflows().toString()).as(loosened)
				.isEqualTo(before.replace(" ", ""));
		assertThat(failures(entry)).hasSize(2)
				.allMatch(
						message -> message
								.contains("The organization forbids it")
				);
	}

	static Stream<Arguments> nothingIsLoosenedWithoutTheRestOfWhatIsDeclared() {
		String approval = "require_approval_for_fork_pr_workflows";
		return Stream.of(
				Arguments.of(
						"run_workflows",
						forks(
								f -> f.withRunWorkflows(true)
										.withRequireApproval(true)
						),
						forkWorkflows(false, false, false, false),
						approval
				),
				Arguments.of(
						"send_write_tokens",
						forks(
								f -> f.withSendWriteTokens(true)
										.withRequireApproval(true)
						),
						forkWorkflows(true, false, false, false),
						approval
				),
				Arguments.of(
						"send_secrets_and_variables",
						forks(
								f -> f.withSendSecretsAndVariables(true)
										.withRequireApproval(true)
						),
						forkWorkflows(true, false, false, false),
						approval
				),
				Arguments.of(
						"require_approval",
						forks(
								f -> f.withRequireApproval(false)
										.withSendWriteTokens(false)
						),
						forkWorkflows(true, true, false, true),
						"send_write_tokens_to_workflows"
				)
		);
	}

	private static final String GRANTED = "GitHub has on what the config leaves unset, and forks would get it: declare ";

	/**
	 * Off, workflows from forks make nothing of a write token or secrets GitHub
	 * would send them. A fix that starts them, or lifts the approval, would, so
	 * the config has to say what becomes of both.
	 */
	@ParameterizedTest(name = "{0}")
	@MethodSource
	void aFixThatWouldHandForksWhatIsNotDeclaredIsRefused(
			String name,
			UnaryOperator<Drifty.Repository> declare,
			String before,
			List<String> refused,
			String reason
	) throws Exception {
		stubDetails("private");
		POLICY.forkWorkflows(before);

		CheckResult.Entry checked = run(false, declare);

		assertThat(checked.diffs()).as(name)
				.containsExactlyElementsOf(
						refused.stream()
								.map(
										item -> GROUP + item
												+ " (left alone by --fix: "
												+ reason + ")"
								)
								.toList()
				);
		assertThat(checked.fixPreview()).isEmpty();
		assertThat(failures(run(true, declare)))
				.containsExactlyElementsOf(
						refused.stream()
								.map(
										item -> GROUP + item
												.substring(0, item.indexOf(':'))
												+ ": LEFT ALONE (" + reason
												+ ")"
								)
								.toList()
				);
		assertThat(POLICY.requests()).noneMatch(r -> r.startsWith("PUT"));
	}

	static Stream<Arguments> aFixThatWouldHandForksWhatIsNotDeclaredIsRefused() {
		var run = List.of("run_workflows: want=true got=false");
		var approval = List.of("require_approval: want=false got=true");
		return Stream.of(
				Arguments.of(
						"run, both undeclared",
						forks(
								f -> f.withRunWorkflows(true)
										.withRequireApproval(true)
						),
						forkWorkflows(false, true, true, true),
						run,
						GRANTED + "sendWriteTokens, sendSecretsAndVariables"
				),
				Arguments.of(
						"run, write tokens undeclared",
						forks(
								f -> f.withRunWorkflows(true)
										.withSendSecretsAndVariables(true)
										.withRequireApproval(false)
						),
						forkWorkflows(false, true, true, false),
						run,
						GRANTED + "sendWriteTokens"
				),
				Arguments.of(
						"run, secrets undeclared",
						forks(
								f -> f.withRunWorkflows(true)
										.withSendWriteTokens(true)
										.withRequireApproval(false)
						),
						forkWorkflows(false, true, true, false),
						run,
						GRANTED + "sendSecretsAndVariables"
				),
				Arguments.of(
						"run, approval undeclared",
						forks(f -> f.withRunWorkflows(true)),
						forkWorkflows(false, false, false, false),
						run,
						"the workflows would run without approval: declare requireApproval"
				),
				Arguments.of(
						"run, two reasons",
						forks(f -> f.withRunWorkflows(true)),
						forkWorkflows(false, true, false, false),
						run,
						GRANTED + "sendWriteTokens; the workflows would run without approval: declare requireApproval"
				),
				Arguments.of(
						"approval, write tokens on",
						forks(f -> f.withRequireApproval(false)),
						forkWorkflows(true, true, false, true),
						approval,
						GRANTED + "sendWriteTokens"
				),
				Arguments.of(
						"approval, secrets on",
						forks(f -> f.withRequireApproval(false)),
						forkWorkflows(true, false, true, true),
						approval,
						GRANTED + "sendSecretsAndVariables"
				),
				Arguments.of(
						"what else gives forks more waits too",
						forks(
								f -> f.withRunWorkflows(true)
										.withSendWriteTokens(true)
										.withRequireApproval(false)
						),
						forkWorkflows(false, false, true, false),
						List.of(
								"run_workflows: want=true got=false",
								"send_write_tokens: want=true got=false"
						),
						GRANTED + "sendSecretsAndVariables"
				)
		);
	}

	/** Declared, either way, the config says what forks get. */
	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	void workflowsStartWhereBothRightsAreDeclared(boolean send)
			throws Exception {
		stubDetails("private");
		POLICY.forkWorkflows(forkWorkflows(false, true, true, true));

		CheckResult.Entry entry = run(
				true,
				forks(
						f -> f.withRunWorkflows(true)
								.withSendWriteTokens(send)
								.withSendSecretsAndVariables(send)
								.withRequireApproval(false)
				)
		);

		assertThat(entry.status()).isEqualTo(CheckResult.Status.OK);
		assertThat(POLICY.forkWorkflows().toString())
				.isEqualTo(forkWorkflows(true, send, send, false));
	}

	/** A write token more does not start anything, so nothing is refused. */
	@Test
	void aDeclaredRightDoesNotWaitForAnUndeclaredOneForksAlreadyHave()
			throws Exception {
		stubDetails("private");
		POLICY.forkWorkflows(forkWorkflows(true, false, true, false));

		assertThat(run(true, forks(f -> f.withSendWriteTokens(true))).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(POLICY.forkWorkflows().toString())
				.isEqualTo(forkWorkflows(true, true, true, false));
	}

	@Test
	void whatTakesRightsAwayIsAppliedBesideARefusedFix() throws Exception {
		stubDetails("private");
		POLICY.forkWorkflows(forkWorkflows(true, true, true, true));
		UnaryOperator<Drifty.Repository> declare = forks(
				f -> f.withSendWriteTokens(false).withRequireApproval(false)
		);

		assertThat(run(false, declare).fixPreview())
				.containsExactly("private_fork_pull_request_workflows");
		CheckResult.Entry entry = run(true, declare);

		assertThat(reports(entry)).containsExactly(
				GROUP + "send_write_tokens: FIXED",
				GROUP + "require_approval: LEFT ALONE (GitHub has on what the config leaves unset, and forks would get it: declare sendSecretsAndVariables)"
		);
		assertThat(POLICY.forkWorkflows().toString())
				.isEqualTo(forkWorkflows(true, false, true, true));
	}

	/**
	 * GitHub refusing the write token is no reason to go on sending secrets.
	 */
	@Test
	void whatTakesRightsAwayIsAppliedAfterGitHubRefusedTheRest()
			throws Exception {
		stubDetails("private");
		POLICY.forkWorkflows(forkWorkflows(true, false, true, false));
		POLICY.refuse(
				body -> body.path("send_write_tokens_to_workflows").asBoolean(),
				"The organization forbids it"
		);

		CheckResult.Entry entry = run(
				true,
				forks(
						f -> f.withSendWriteTokens(true)
								.withSendSecretsAndVariables(false)
								.withRequireApproval(true)
				)
		);

		assertThat(reports(entry)).hasSize(3)
				.startsWith(
						GROUP + "send_secrets_and_variables: FIXED",
						GROUP + "require_approval: FIXED"
				)
				.last()
				.asString()
				.startsWith(GROUP + "send_write_tokens: FAILED")
				.contains("The organization forbids it");
		assertThat(POLICY.forkWorkflows().toString())
				.isEqualTo(forkWorkflows(true, false, false, true));
		assertThat(POLICY.requests().stream().filter(r -> r.startsWith("PUT")))
				.as("one PUT with everything, one with what is left")
				.hasSize(2);
	}

	/**
	 * A public repository sends forks neither, so a template shared with
	 * private ones matches there.
	 */
	@Test
	void aPublicRepositoryAlreadySendsForksNothing() throws Exception {
		UnaryOperator<Drifty.Repository> nothing = forks(
				f -> f.withSendWriteTokens(false)
						.withSendSecretsAndVariables(false)
		);

		assertThat(run(false, nothing).diffs()).isEmpty();
		CheckResult.Entry fixed = run(true, nothing);
		assertThat(fixed.status()).isEqualTo(CheckResult.Status.OK);
		assertThat(fixed.fixReports()).isEmpty();
		assertThat(POLICY.requests()).isEmpty();

		assertThat(
				run(
						false,
						forks(
								f -> f.withSendWriteTokens(true)
										.withSendSecretsAndVariables(true)
										.withRequireApproval(false)
						)
				).diffs()
		).hasSize(3).allMatch(diff -> diff.contains(" unavailable: "));
	}

	/** GitHub taking a PUT is not GitHub applying all of it. */
	@Test
	void aFieldGitHubIgnoresFailsBesideTheOnesItApplied() throws Exception {
		stubDetails("private");
		POLICY.ignoreForkField("require_approval_for_fork_pr_workflows");

		CheckResult.Entry entry = run(
				true,
				forks(f -> f.withRunWorkflows(true).withRequireApproval(true))
		);

		assertThat(reports(entry)).containsExactly(
				GROUP + "run_workflows: FIXED",
				GROUP + "require_approval: FAILED (GitHub accepted the change but did not apply it: it still reports false)"
		);
	}

	/** Where every change takes something away, each stands on its own. */
	@Test
	void aRefusedForkFieldDoesNotStopTheOthersFromTightening()
			throws Exception {
		stubDetails("private");
		POLICY.forkWorkflows(forkWorkflows(true, true, true, false));
		POLICY.refuse(
				body -> body.path("require_approval_for_fork_pr_workflows")
						.asBoolean(),
				"The organization forbids it"
		);

		CheckResult.Entry entry = run(
				true,
				forks(
						f -> f.withSendWriteTokens(false)
								.withSendSecretsAndVariables(false)
								.withRequireApproval(true)
				)
		);

		assertThat(failures(entry)).singleElement()
				.asString()
				.startsWith(
						"private_fork_pull_request_workflows.require_approval: FAILED"
				)
				.contains("The organization forbids it");
		assertThat(POLICY.forkWorkflows().toString())
				.isEqualTo(forkWorkflows(true, false, false, false));
	}

	@Test
	void aRefusedOrIgnoredAccessLevelFails() throws Exception {
		stubDetails("private");
		UnaryOperator<Drifty.Repository> declare = r -> r
				.withActionsAccessLevel(Drifty.ActionsAccessLevel.ENTERPRISE);
		POLICY.refuse(_ -> true, "Not part of an enterprise");

		assertThat(failures(run(true, declare))).singleElement()
				.asString()
				.startsWith("actions_access_level: FAILED")
				.contains("HTTP 409", "Not part of an enterprise");

		POLICY.reset();
		POLICY.ignoreWrites();

		assertThat(failures(run(true, declare))).containsExactly(
				"actions_access_level: FAILED (GitHub accepted the change but did not apply it: it still reports none)"
		);
	}

	@Test
	void anIgnoredForkFieldFails() throws Exception {
		stubDetails("private");
		POLICY.forkWorkflows(forkWorkflows(true, false, false, false));
		POLICY.ignoreWrites();

		assertThat(
				failures(run(true, forks(f -> f.withSendWriteTokens(true))))
		).containsExactly(
				"private_fork_pull_request_workflows.send_write_tokens: FAILED (GitHub accepted the change but did not apply it: it still reports false)"
		);
	}

	// ─── Fixtures ────────────────────────────────────────────────────────

	private static Drifty.Repository sharedAndTrustingForks(
			Drifty.Repository repository
	) {
		return forks(
				f -> f.withRunWorkflows(true)
						.withSendWriteTokens(true)
						.withSendSecretsAndVariables(true)
						.withRequireApproval(true)
		).apply(
				repository.withActionsAccessLevel(
						Drifty.ActionsAccessLevel.ORGANIZATION
				)
		);
	}

	private static UnaryOperator<Drifty.Repository> forks(
			UnaryOperator<Drifty.PrivateForkPullRequestWorkflows> declare
	) {
		return repository -> repository.withPrivateForkPullRequestWorkflows(
				declare.apply(repository.privateForkPullRequestWorkflows)
		);
	}

	private static String forkWorkflows(
			boolean run,
			boolean writeTokens,
			boolean secrets,
			boolean approval
	) {
		return "{\"run_workflows_from_fork_pull_requests\":%s,\"send_write_tokens_to_workflows\":%s,\"send_secrets_and_variables\":%s,\"require_approval_for_fork_pr_workflows\":%s}"
				.formatted(run, writeTokens, secrets, approval);
	}

	/** The policy SPEC.md shows, plus a retention. */
	private static Drifty.Repository teamPolicy(Drifty.Repository repository) {
		return permissions(p -> selected(p).withShaPinningRequired(true))
				.apply(repository)
				.withForkPullRequestApproval(
						Drifty.ForkPullRequestApproval.ALL_EXTERNAL_CONTRIBUTORS
				)
				.withArtifactAndLogRetentionDays(30L);
	}

	private static Drifty.RepositoryActionsPermissions selected(
			Drifty.RepositoryActionsPermissions permissions
	) {
		return permissions.withAllowedActions(Drifty.AllowedActions.SELECTED)
				.withSelectedActions(
						Desired.repositorySelectedActions()
								.withGithubOwnedAllowed(true)
								.withVerifiedAllowed(false)
								.withPatternsAllowed(
										List.of("octo/action@*", "acme/*")
								)
				);
	}

	/** {@code selected}, with the fields of the list one case declares. */
	private static UnaryOperator<Drifty.Repository> allowList(
			UnaryOperator<Drifty.RepositorySelectedActions> declare
	) {
		return permissions(
				p -> p.withAllowedActions(Drifty.AllowedActions.SELECTED)
						.withSelectedActions(
								declare.apply(
										Desired.repositorySelectedActions()
								)
						)
		);
	}

	private static UnaryOperator<Drifty.Repository> permissions(
			UnaryOperator<Drifty.RepositoryActionsPermissions> declare
	) {
		return repository -> repository.withActionsPermissions(
				declare.apply(repository.actionsPermissions)
		);
	}

	/** One run over the policy's groups alone. */
	private static CheckResult.Entry run(
			boolean fix,
			UnaryOperator<Drifty.Repository> declare
	) throws Exception {
		return check(
				fix,
				declare.apply(Desired.repository("widget"))
						.withManaged(
								new Drifty.Managed(
										Drifty.ManageMode.ONLY,
										List.of(
												Drifty.GroupName.ACTIONS_PERMISSIONS,
												Drifty.GroupName.FORK_PULL_REQUEST_APPROVAL,
												Drifty.GroupName.ARTIFACT_AND_LOG_RETENTION,
												Drifty.GroupName.ACTIONS_ACCESS_LEVEL,
												Drifty.GroupName.PRIVATE_FORK_PULL_REQUEST_WORKFLOWS
										)
								)
						)
		);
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
		CheckResult.Entry entry = entries.getFirst();
		assertThat(entry.error()).isNull();
		return entry;
	}

	private static List<String> reports(CheckResult.Entry entry) {
		return entry.fixReports()
				.stream()
				.map(CheckResult.FixReport::message)
				.toList();
	}

	private static List<String> failures(CheckResult.Entry entry) {
		return entry.fixReports()
				.stream()
				.filter(report -> !report.fixed())
				.map(CheckResult.FixReport::message)
				.toList();
	}

}
