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
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.drift.ManagedGroups;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.ActionsPolicyServer;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

/**
 * {@link RepositoryActionsPolicyTest} for the settings an organization shares
 * with its repositories, against the same server.
 */
class OrgWorkflowRulesTest {

	private static final ActionsPolicyServer POLICY = new ActionsPolicyServer();

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(POLICY))
			.build();

	@BeforeEach
	void setUp() {
		POLICY.reset();
		wm.stubFor(any(anyUrl()).willReturn(ok()));
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme"))
						.willReturn(okJson("{\"login\": \"acme\"}"))
		);
	}

	@Test
	void whatNobodyDeclaresIsNotAskedFor() {
		assertThat(run(true, UnaryOperator.identity()).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(POLICY.requests()).isEmpty();
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("settings")
	void aDeclaredSettingCostsItsOwnRequestAlone(
			String path,
			UnaryOperator<Drifty.Organization> declare
	) {
		assertThat(run(false, declare).diffs()).isNotEmpty();
		assertThat(POLICY.requests()).containsExactly("GET /" + path);
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("settings")
	void aFixSettlesIt(
			String path,
			UnaryOperator<Drifty.Organization> declare
	) {
		assertThat(run(true, declare).fixReports()).isNotEmpty()
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(run(false, declare).status())
				.isEqualTo(CheckResult.Status.OK);
	}

	/** The PUTs answer without a body, whatever became of them. */
	@ParameterizedTest(name = "{0}")
	@MethodSource("settings")
	void aWriteGitHubIgnoresFails(
			String path,
			UnaryOperator<Drifty.Organization> declare
	) {
		POLICY.ignoreWrites();

		assertThat(failures(run(true, declare))).isNotEmpty()
				.allMatch(
						message -> message.contains(
								"GitHub accepted the change but did not apply it"
						)
				);
	}

	/** An enterprise's rule, say. */
	@ParameterizedTest(name = "{0}")
	@MethodSource("settings")
	void aRefusedWriteFailsWithGitHubsReason(
			String path,
			UnaryOperator<Drifty.Organization> declare
	) {
		POLICY.refuse(_ -> true, "The enterprise decides");

		CheckResult.Entry entry = run(true, declare);

		assertThat(entry.fixReports()).noneMatch(CheckResult.FixReport::fixed);
		assertThat(failures(entry)).isNotEmpty()
				.allMatch(
						message -> message.contains("The enterprise decides")
				);
	}

	/** Neither the plan nor an enterprise ends the organization's check. */
	@ParameterizedTest
	@ValueSource(ints = { 403, 404, 409, 422 })
	void aRefusedReadIsReportedOnTheSettingAlone(int status) {
		POLICY.refuseReads(status);

		CheckResult.Entry entry = run(false, OrgWorkflowRulesTest::all);

		assertThat(entry.diffs()).contains(
				"org_fork_pull_request_approval: want=all_external_contributors unavailable: HTTP "
						+ status
						+ " GET /actions/permissions/fork-pr-contributor-approval on acme: Not for you"
		);
		assertThat(entry.diffs()).allMatch(
				diff -> diff.contains(" unavailable: HTTP " + status)
		);
		assertThat(entry.fixPreview()).isEmpty();

		assertThat(failures(run(true, OrgWorkflowRulesTest::all)))
				.hasSameSizeAs(entry.diffs());
		assertThat(POLICY.requests())
				.allMatch(request -> request.startsWith("GET "));
	}

	/** Not an answer about the setting, so nothing may be concluded. */
	@Test
	void aFailureOfGitHubsOwnEndsTheCheck() {
		POLICY.refuseReads(502);

		assertThat(check(false, OrgWorkflowRulesTest::all).error())
				.contains("HTTP 502");
	}

	/** A 403 as well, but the next one may be answered. */
	@Test
	void aRateLimitIsNoRefusal() {
		POLICY.limitReads();

		CheckResult.Entry entry = check(false, OrgWorkflowRulesTest::all);

		assertThat(entry.status()).isEqualTo(CheckResult.Status.ERROR);
		assertThat(entry.error()).contains("HTTP 403");
	}

	@Test
	void anExportNotesARefusalAndCarriesOn() {
		POLICY.refuseReads(403);
		var reader = new OrganizationStateReader(
				client(),
				FetchFailures.collecting()
		);

		var state = reader.fetchState(
				"acme",
				ManagedGroups.of(managed()),
				List.of(),
				OrgOptInReads.ALL
		);

		assertThat(state.optIns().forkPullRequestApproval()).isNull();
		assertThat(reader.fetchFailures())
				.filteredOn(failure -> !failure.partly())
				.extracting(FetchFailures.Failure::group)
				.containsExactlyInAnyOrder(
						"org_fork_pull_request_approval",
						"org_artifact_and_log_retention",
						"org_private_fork_pull_request_workflows"
				);
	}

	/** GitHub states the most it accepts, so a longer one is not sent. */
	@Test
	void retentionBeyondTheMaximumIsUnavailable() {
		CheckResult.Entry entry = run(
				true,
				o -> o.withArtifactAndLogRetentionDays(400L)
		);

		assertThat(entry.diffs()).containsExactly(
				"org_artifact_and_log_retention.days: want=400 unavailable: GitHub keeps them at most 90 days in this organization"
		);
		assertThat(failures(entry)).hasSize(1);
		assertThat(POLICY.requests())
				.containsExactly("GET /artifact-and-log-retention");
	}

	@ParameterizedTest
	@MethodSource
	void eachFieldForForksIsReadAndComparedAlone(
			String field,
			UnaryOperator<Drifty.PrivateForkPullRequestWorkflows> declare
	) {
		POLICY.forkWorkflows(FORKS_MAY_ALL);

		assertThat(run(false, forks(declare)).diffs()).containsExactly(
				"org_private_fork_pull_request_workflows." + field
						+ ": want=false got=true"
		);
	}

	static Stream<Arguments> eachFieldForForksIsReadAndComparedAlone() {
		return Stream.of(
				fork("run_workflows", f -> f.withRunWorkflows(false)),
				fork("send_write_tokens", f -> f.withSendWriteTokens(false)),
				fork(
						"send_secrets_and_variables",
						f -> f.withSendSecretsAndVariables(false)
				),
				fork(
						"require_approval",
						f -> f.withSendWriteTokens(true)
								.withSendSecretsAndVariables(true)
								.withRequireApproval(false)
				)
		);
	}

	private static Arguments fork(
			String field,
			UnaryOperator<Drifty.PrivateForkPullRequestWorkflows> declare
	) {
		return Arguments.of(field, declare);
	}

	/** Every private repository would start them, on nobody's say-so. */
	@Test
	void workflowsForForksDoNotStartWithoutADeclaredApproval() {
		CheckResult.Entry entry = run(
				true,
				forks(f -> f.withRunWorkflows(true))
		);

		assertThat(failures(entry)).singleElement()
				.asString()
				.contains("declare requireApproval");
		assertThat(POLICY.requests())
				.containsExactly("GET /fork-pr-workflows-private-repos");
	}

	/** Even a right the config wants off is not known to be off. */
	@Test
	void aRefusedReadReportsEveryDeclaredFieldForForks() {
		POLICY.refuseReads(403);

		assertThat(
				run(
						false,
						forks(
								f -> f.withSendWriteTokens(false)
										.withSendSecretsAndVariables(false)
						)
				).diffs()
		).hasSize(2).allMatch(diff -> diff.contains("want=false unavailable"));
	}

	// ─── Fixtures ────────────────────────────────────────────────────────

	private static final String FORKS_MAY_ALL = """
			{"run_workflows_from_fork_pull_requests": true,
			 "send_write_tokens_to_workflows": true,
			 "send_secrets_and_variables": true,
			 "require_approval_for_fork_pr_workflows": true}
			""";

	private static UnaryOperator<Drifty.Organization> forks(
			UnaryOperator<Drifty.PrivateForkPullRequestWorkflows> declare
	) {
		return organization -> organization.withPrivateForkPullRequestWorkflows(
				declare.apply(organization.privateForkPullRequestWorkflows)
		);
	}

	/** The path below {@code /actions/permissions}, and a value it lacks. */
	static Stream<Arguments> settings() {
		return Stream.of(
				setting(
						"fork-pr-contributor-approval",
						o -> o.withForkPullRequestApproval(
								Drifty.ForkPullRequestApproval.ALL_EXTERNAL_CONTRIBUTORS
						)
				),
				setting(
						"artifact-and-log-retention",
						o -> o.withArtifactAndLogRetentionDays(30L)
				),
				setting(
						"fork-pr-workflows-private-repos",
						forks(
								f -> f.withRunWorkflows(true)
										.withSendWriteTokens(true)
										.withSendSecretsAndVariables(true)
										.withRequireApproval(true)
						)
				)
		);
	}

	private static Arguments setting(
			String path,
			UnaryOperator<Drifty.Organization> declare
	) {
		return Arguments.of(path, declare);
	}

	@SuppressWarnings("unchecked")
	static Drifty.Organization all(Drifty.Organization organization) {
		return settings()
				.map(s -> (UnaryOperator<Drifty.Organization>) s.get()[1])
				.reduce(
						UnaryOperator.identity(),
						(a, b) -> o -> b.apply(a.apply(o))
				)
				.apply(organization);
	}

	private static Drifty.OrgManaged managed() {
		return new Drifty.OrgManaged(
				Drifty.ManageMode.ONLY,
				List.of(
						Drifty.OrgGroupName.ORG_FORK_PULL_REQUEST_APPROVAL,
						Drifty.OrgGroupName.ORG_ARTIFACT_AND_LOG_RETENTION,
						Drifty.OrgGroupName.ORG_PRIVATE_FORK_PULL_REQUEST_WORKFLOWS
				)
		);
	}

	private static CheckResult.Entry run(
			boolean fix,
			UnaryOperator<Drifty.Organization> declare
	) {
		CheckResult.Entry entry = check(fix, declare);
		assertThat(entry.error()).isNull();
		return entry;
	}

	private static CheckResult.Entry check(
			boolean fix,
			UnaryOperator<Drifty.Organization> declare
	) {
		return new OrganizationChecker(
				client(),
				fix,
				Map.of(),
				new DriftyState()
		).check(
				"acme",
				declare.apply(Desired.organization()).withManaged(managed()),
				List.of()
		);
	}

	private static GitHubClient client() {
		return new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token"
		);
	}

	private static List<String> failures(CheckResult.Entry entry) {
		return entry.fixReports()
				.stream()
				.filter(report -> !report.fixed())
				.map(CheckResult.FixReport::message)
				.toList();
	}

}
