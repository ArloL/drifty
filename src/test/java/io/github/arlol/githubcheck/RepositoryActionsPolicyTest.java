package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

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

import com.github.tomakehurst.wiremock.http.RequestMethod;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.ActionsPolicyServer;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.GraphQlStub;
import io.github.arlol.githubcheck.testsupport.PatchResponse;

/**
 * A repository's Actions policy, checked and fixed against a GitHub that keeps
 * what it is told: {@code actions_permissions},
 * {@code fork_pull_request_approval} and {@code artifact_and_log_retention}.
 * <p>
 * Through the whole checker rather than one group at a time, because the
 * promises are about all of it: that an undeclared field sends nothing, and
 * that a second run after a fix finds nothing.
 */
class RepositoryActionsPolicyTest {

	private static final ActionsPolicyServer POLICY = new ActionsPolicyServer();

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(wireMockConfig().dynamicPort().extensions(POLICY))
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
	 * The PUT replaces the policy, so each field is fixed alone here against a
	 * GitHub holding a non-default value in both of the others.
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

	/** The allow-list's PUT replaces too, so its fields are fixed alone. */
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

	/**
	 * GitHub's list can be read only once {@code selected} is on, and that is
	 * when the undeclared fields have to be learned: the PUT needs them.
	 */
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
				"GET /selected-actions",
				"PUT /selected-actions"
		);
		assertThat(run(false, declare).diffs()).isEmpty();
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
		POLICY.selectedActions("{\"patterns_allowed\": []}");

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
								"{\"patterns_allowed\":[\"acme/*\"]}"
						)
				);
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
				.filteredOn(message -> message.contains("HTTP 409 updating"))
				.hasSize(3)
				.allMatch(
						message -> message
								.contains("The organization forbids it")
				);
		assertThat(POLICY.requests())
				.containsOnlyOnce("PUT ", "GET /selected-actions")
				.doesNotContain("PUT /selected-actions");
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
				.contains("fork_pull_request_approval: FAILED (")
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

	// ─── Fixtures ────────────────────────────────────────────────────────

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

	/** One run over the three groups alone. */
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
												Drifty.GroupName.ARTIFACT_AND_LOG_RETENTION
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

	private static List<String> failures(CheckResult.Entry entry) {
		return entry.fixReports()
				.stream()
				.filter(report -> !report.fixed())
				.map(CheckResult.FixReport::message)
				.toList();
	}

}
