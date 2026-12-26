package io.github.arlol.githubcheck.drift;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.findAll;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.matching.RequestPatternBuilder;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.actual.ActualRuleset;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.RulesetDetailsResponse;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

/**
 * A fix GitHub accepts leaves nothing for the next check.
 * <p>
 * Every other test here stops at the request: it asserts that a drifted field
 * produced a PUT, and sometimes that the PUT carried the field. None of them
 * asks the question an operator actually asks, which is whether running
 * {@code --fix} makes the drift go away. A ruleset field the comparison reports
 * but {@link RulesetComparison#request} never writes is the shape that gap
 * allows: drifty reports the drift, sends a PUT that GitHub accepts, prints the
 * setting as FIXED, and reports it again on the next run — forever, with no
 * error anywhere. Forty-odd fields translate through that one method and
 * nothing was checking that the translation is onto.
 * <p>
 * The simulation is the request body read back as a response. That is not an
 * approximation of GitHub: {@code POST}/{@code PUT} and {@code GET} on a
 * ruleset carry the same document, which is why {@link RulesetRequest} and
 * {@link RulesetDetailsResponse} are near-mirrors, and
 * {@code GitHubApiContractTest} holds both to the same endpoint's spec. What
 * the round trip does not model is GitHub rejecting or normalising a value —
 * which rules a target accepts is not checked anywhere, by design, and GitHub's
 * 422 is the report.
 * <p>
 * The cases come from {@link RulesetDriftGroupTest}'s own per-field table
 * rather than a second fixture, so the two directions cannot fall out of step:
 * a row added there — one field, drifted, asserted to be reported — becomes a
 * row here asking whether fixing it sticks. The precondition assertion is what
 * makes that safe, since a case that stopped drifting would otherwise converge
 * trivially.
 */
@ExtendWith(LoopbackWireMock.class)
class RulesetFixConvergenceTest {

	private static final ObjectMapper MAPPER = new ObjectMapper()
			.setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
			.configure(
					DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
					false
			);

	private static final String URL = "/repos/owner/repo/rulesets/1";
	private static final Map<Long, String> REPOSITORIES = Map
			.of(11L, "api", 12L, "web");
	private static final String ORG_URL = "/orgs/org/rulesets/1";
	private static final String CREATE_URL = "/repos/owner/repo/rulesets";

	private GitHubClient client;

	@BeforeEach
	void setUp(WireMockRuntimeInfo wm) {
		client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		stubFor(
				put(urlEqualTo(URL)).willReturn(
						aResponse().withStatus(200)
								.withHeader("Content-Type", "application/json")
								.withBody("{\"id\": 1, \"name\": \"rs\"}")
				)
		);
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("cases")
	void aFixGitHubAcceptsLeavesNothingForTheNextCheck(
			String path,
			Drifty.Ruleset wanted,
			ActualRuleset actual
	) throws Exception {
		assertThat(paths(wanted, actual))
				.as("the case has to drift before fixing it means anything")
				.containsExactly(path);

		FixResult result = group(wanted, actual).detect()
				.getFirst()
				.fix()
				.execute();
		assertThat(result.unfixedItems()).isEmpty();

		assertThat(paths(wanted, written(putRequestedFor(urlEqualTo(URL)))))
				.isEmpty();
	}

	static Stream<Arguments> cases() {
		return RulesetDriftGroupTest.driftInOneFieldIsReportedAsThatField();
	}

	/**
	 * The same property on the organization endpoint, which shares the
	 * comparison and the request but not the class that sends it.
	 */
	@ParameterizedTest(name = "{0}")
	@MethodSource
	void anOrganizationFixLeavesNothingForTheNextCheckEither(
			String path,
			Drifty.OrgRuleset wanted,
			ActualRuleset actual
	) throws Exception {
		stubFor(
				put(urlEqualTo(ORG_URL)).willReturn(
						aResponse().withStatus(200)
								.withHeader("Content-Type", "application/json")
								.withBody("{\"id\": 1, \"name\": \"rs\"}")
				)
		);
		assertThat(orgPaths(wanted, actual)).containsExactly(path);

		FixResult result = orgGroup(wanted, actual).detect()
				.getFirst()
				.fix()
				.execute();
		assertThat(result.unfixedItems()).isEmpty();

		assertThat(
				orgPaths(wanted, written(putRequestedFor(urlEqualTo(ORG_URL))))
		).isEmpty();
	}

	static Stream<Arguments> anOrganizationFixLeavesNothingForTheNextCheckEither() {
		var pattern = Desired.orgRuleset()
				.withCommitterEmailPattern(
						Desired.rulePattern(
								Drifty.PatternOperator.ENDS_WITH,
								"@example.com"
						).withName("corp").withNegate(true)
				);
		var workflows = Desired.orgRuleset()
				.withWorkflows(
						List.of(
								Desired.workflowRule("ci.yml", 7).withSha("new")
						)
				)
				.withDoNotEnforceWorkflowsOnCreate(true);
		return Stream.of(
				Arguments.of(
						"org_rulesets.rs.workflows",
						workflows,
						workflow("old", "true")
				),
				Arguments.of(
						"org_rulesets.rs.workflows.do_not_enforce_on_create",
						workflows,
						workflow("new", "false")
				),
				Arguments.of(
						"org_rulesets.rs.required_code_scanning",
						Desired.orgRuleset()
								.withRequiredCodeScanning(
										List.of(
												Desired.codeScanningTool(
														"CodeQL"
												)
										)
								),
						github(
								"[]",
								"""
										{"type": "code_scanning", "parameters": {"code_scanning_tools": [
										  {"tool": "CodeQL", "alerts_threshold": "none",
										   "security_alerts_threshold": "high_or_higher"}]}}
										"""
						)
				),
				Arguments.of(
						"org_rulesets.rs.committer_email_pattern.operator",
						pattern,
						emailPattern("corp", true, "contains")
				),
				Arguments.of(
						"org_rulesets.rs.committer_email_pattern.negate",
						pattern,
						emailPattern("corp", false, "ends_with")
				),
				Arguments.of(
						"org_rulesets.rs.committer_email_pattern.name",
						pattern,
						emailPattern("old", true, "ends_with")
				),
				Arguments.of(
						"org_rulesets.rs.bypass_actors",
						Desired.orgRuleset(),
						github(
								"""
										[{"actor_id": 5, "actor_type": "Team", "bypass_mode": "always"}]
										""",
								""
						)
				),
				Arguments.of(
						"org_rulesets.rs.repositories",
						selected("api", "web"),
						github(
								"\"repository_id\": {\"repository_ids\": [11]}",
								"[]",
								""
						)
				),
				Arguments.of(
						"org_rulesets.rs.pull_request.allowed_merge_methods",
						Desired.orgRuleset()
								.withPullRequest(Desired.pullRequestRule()),
						github("[]", """
								{"type": "pull_request", "parameters": {
								  "allowed_merge_methods": ["squash"]}}
								""")
				)
		);
	}

	private static Drifty.OrgRuleset selected(String... repositories) {
		return Desired.orgRuleset()
				.withRepositoryNameInclude(List.of())
				.withRepositories(List.of(repositories));
	}

	private static ActualRuleset workflow(String sha, String onCreate) {
		return github("[]", """
				{"type": "workflows", "parameters": {
				  "do_not_enforce_on_create": %s, "workflows": [
				    {"path": "ci.yml", "repository_id": 7, "sha": "%s"}]}}
				""".formatted(onCreate, sha));
	}

	/**
	 * The PUT replaces the rule, so a flag the config leaves to GitHub goes
	 * back the way GitHub had it, and stays out where GitHub had none.
	 */
	@ParameterizedTest
	@ValueSource(strings = { "true", "false", "null" })
	void anUndeclaredWorkflowsFlagGoesBackAsItWas(String onCreate)
			throws Exception {
		stubFor(
				put(urlEqualTo(ORG_URL)).willReturn(
						aResponse().withStatus(200)
								.withHeader("Content-Type", "application/json")
								.withBody("{\"id\": 1, \"name\": \"rs\"}")
				)
		);
		var workflow = List
				.of(Desired.workflowRule("ci.yml", 7).withSha("abc"));
		var actual = workflow("abc", onCreate);

		group(
				Desired.ruleset().withDeletion(true).withWorkflows(workflow),
				actual
		).detect().getFirst().fix().execute();
		orgGroup(
				Desired.orgRuleset().withDeletion(true).withWorkflows(workflow),
				actual
		).detect().getFirst().fix().execute();

		for (String url : List.of(URL, ORG_URL)) {
			var parameters = MAPPER
					.readTree(
							findAll(putRequestedFor(urlEqualTo(url))).getFirst()
									.getBodyAsString()
					)
					.at("/rules/1/parameters");
			assertThat(parameters.path("workflows")).hasSize(1);
			assertThat(
					parameters.path("do_not_enforce_on_create").asText("null")
			).isEqualTo(onCreate);
			assertThat(parameters.has("do_not_enforce_on_create"))
					.isEqualTo(!"null".equals(onCreate));
		}
	}

	/**
	 * A pin somebody set by hand is not the config's to remove by omission, and
	 * GitHub may name a SHA for a workflow declared by its ref. It belongs to
	 * the ref it came with, so a changed ref drops it.
	 */
	@Test
	void anUndeclaredShaGoesBackUnlessTheRefChanges() throws Exception {
		stubFor(
				put(urlEqualTo(ORG_URL)).willReturn(
						aResponse().withStatus(200)
								.withHeader("Content-Type", "application/json")
								.withBody("{\"id\": 1, \"name\": \"rs\"}")
				)
		);
		var actual = github(
				"[]",
				"""
						{"type": "workflows", "parameters": {"workflows": [
						  {"path": "same.yml", "repository_id": 7, "ref": "main", "sha": "abc"},
						  {"path": "moved.yml", "repository_id": 7, "ref": "main", "sha": "def"}]}}
						"""
		);
		var same = Desired.workflowRule("same.yml", 7).withRef("main");
		var moved = Desired.workflowRule("moved.yml", 7);
		var unchanged = List.of(same, moved.withRef("main"));
		assertThat(paths(Desired.ruleset().withWorkflows(unchanged), actual))
				.isEmpty();
		assertThat(
				orgPaths(Desired.orgRuleset().withWorkflows(unchanged), actual)
		).isEmpty();

		var changed = List.of(same, moved.withRef("v2"));
		var wanted = Desired.ruleset().withWorkflows(changed);
		var wantedByOrg = Desired.orgRuleset().withWorkflows(changed);
		var fix = group(wanted, actual).detect().getFirst();
		assertThat(fix.items()).extracting(DriftItem::message)
				.containsExactly(
						"rulesets.rs.workflows missing: [moved.yml@v2#7], extra: [moved.yml@main#7 sha=def]"
				);
		fix.fix().execute();
		orgGroup(wantedByOrg, actual).detect().getFirst().fix().execute();

		for (String url : List.of(URL, ORG_URL)) {
			assertThat(
					MAPPER.readTree(
							findAll(putRequestedFor(urlEqualTo(url))).getFirst()
									.getBodyAsString()
					).at("/rules/0/parameters/workflows")
			).isEqualTo(
					MAPPER.readTree(
							"""
									[{"path": "same.yml", "repository_id": 7, "ref": "main", "sha": "abc"},
									 {"path": "moved.yml", "repository_id": 7, "ref": "v2"}]
									"""
					)
			);
		}
		assertThat(paths(wanted, written(putRequestedFor(urlEqualTo(URL)))))
				.isEmpty();
		assertThat(
				orgPaths(
						wantedByOrg,
						written(putRequestedFor(urlEqualTo(ORG_URL)))
				)
		).isEmpty();
	}

	private static ActualRuleset emailPattern(
			String name,
			boolean negate,
			String operator
	) {
		return github("[]", """
				{"type": "committer_email_pattern", "parameters": {
				  "name": "%s", "negate": %s, "operator": "%s",
				  "pattern": "@example.com"}}
				""".formatted(name, negate, operator));
	}

	/** A ruleset at its defaults but for the given wire fragments. */
	private static ActualRuleset github(String bypassActors, String rule) {
		return github(
				"\"repository_name\": {\"include\": [\"~ALL\"]}",
				bypassActors,
				rule
		);
	}

	private static ActualRuleset github(
			String repositories,
			String bypassActors,
			String rule
	) {
		try {
			return ActualTypes.ruleset(
					MAPPER.readValue(
							"""
									{"id": 1, "name": "rs", "target": "branch",
									 "enforcement": "active",
									 "conditions": {%s},
									 "bypass_actors": %s, "rules": [%s]}
									""".formatted(
									repositories,
									bypassActors,
									rule
							),
							RulesetDetailsResponse.class
					),
					REPOSITORIES
			);
		} catch (JsonProcessingException e) {
			throw new IllegalArgumentException(e);
		}
	}

	/**
	 * No request can name an actor of a kind drifty does not know, so the list
	 * is reported and left out of the PUT that fixes the rest, on both
	 * endpoints.
	 */
	@Test
	void aBypassListWithAnUnknownActorIsReportedAndNeverWritten()
			throws Exception {
		stubFor(
				put(urlEqualTo(ORG_URL)).willReturn(
						aResponse().withStatus(200)
								.withHeader("Content-Type", "application/json")
								.withBody("{\"id\": 1, \"name\": \"rs\"}")
				)
		);
		var actual = github("""
				[{"actor_id": 5, "actor_type": "Team", "bypass_mode": "always"},
				 {"actor_type": "EnterpriseOwner", "bypass_mode": "always"}]
				""", "");
		var user = Desired.bypassActor(
				9L,
				Drifty.ActorType.USER,
				Drifty.BypassMode.ALWAYS
		);

		assertThat(orgGroup(Desired.orgRuleset(), actual).detect())
				.singleElement()
				.satisfies(fix -> {
					assertThat(fix.actionable()).isFalse();
					assertThat(fix.items()).extracting(DriftItem::message)
							.containsExactly(
									"org_rulesets.rs.bypass_actors extra: [EnterpriseOwner:null:always, Team:5:always]"
							);
					assertThat(fix.fix().execute().unfixedItems())
							.singleElement()
							.satisfies(
									u -> assertThat(u.reason())
											.contains("EnterpriseOwner")
											.doesNotContain("token")
							);
				});

		var fixes = new ArrayList<DriftFix>();
		fixes.addAll(
				group(
						Desired.ruleset()
								.withDeletion(true)
								.withBypassActors(List.of(user)),
						actual
				).detect()
		);
		fixes.addAll(
				orgGroup(
						Desired.orgRuleset()
								.withDeletion(true)
								.withBypassActors(List.of(user)),
						actual
				).detect()
		);
		assertThat(fixes).extracting(DriftFix::actionable)
				.containsExactly(true, false, true, false);
		assertThat(
				fixes.stream()
						.flatMap(f -> f.fix().execute().unfixedItems().stream())
						.map(u -> u.item().path())
		).containsExactly(
				"rulesets.rs.bypass_actors",
				"org_rulesets.rs.bypass_actors"
		);
		for (String url : List.of(URL, ORG_URL)) {
			assertThat(findAll(putRequestedFor(urlEqualTo(url))))
					.singleElement()
					.satisfies(
							request -> assertThat(
									MAPPER.readTree(request.getBodyAsString())
											.has("bypass_actors")
							).isFalse()
					);
		}
	}

	/**
	 * Reading an omission back as "every method" or "nobody" would let the two
	 * convergence tests above pass on a request that left the field out, which
	 * GitHub may read as "unchanged". The two lists have to be in the body.
	 */
	@Test
	void anEmptyListInTheConfigIsSpelledOutInTheRequest() throws Exception {
		var actual = github("""
				[{"actor_id": 5, "actor_type": "Team", "bypass_mode": "always"}]
				""", """
				{"type": "pull_request", "parameters": {
				  "allowed_merge_methods": ["squash"]}}
				""");

		group(
				Desired.ruleset().withPullRequest(Desired.pullRequestRule()),
				actual
		).detect().getFirst().fix().execute();

		var body = MAPPER.readTree(
				findAll(putRequestedFor(urlEqualTo(URL))).getFirst()
						.getBodyAsString()
		);
		assertThat(body.path("bypass_actors").isArray()).isTrue();
		assertThat(body.path("bypass_actors")).isEmpty();
		assertThat(
				body.at("/rules/0/parameters/allowed_merge_methods").toString()
		).isEqualTo("[\"merge\",\"squash\",\"rebase\"]");
	}

	/**
	 * The same property for a ruleset GitHub does not have yet, and for every
	 * field at once.
	 * <p>
	 * The table above is eighteen rows against {@code Drifty.Ruleset}'s
	 * twenty-eight fields, because it was written from what mutation testing
	 * found rather than from the schema — so the fields it misses are exactly
	 * the ones where a missing write would still be invisible. Setting all of
	 * them on one ruleset and creating it covers those, and covers the create
	 * path, which takes the same {@code RulesetComparison.request} through a
	 * different endpoint.
	 * <p>
	 * {@link #everyFieldDiffersFromTheSchemaDefault} is what keeps it that way:
	 * a field added to {@code config/drifty.pkl} arrives here at its default,
	 * fails that assertion, and has to be given a value before the build goes
	 * green — the same rule {@code SchemaCoverageTest} applies to the export.
	 * Without it this fixture would quietly stop being maximal on the first
	 * schema change.
	 */
	@Test
	void creatingARulesetFromAMaximalConfigLeavesNothingToFix()
			throws Exception {
		stubFor(
				post(urlEqualTo(CREATE_URL)).willReturn(
						aResponse().withStatus(201)
								.withHeader("Content-Type", "application/json")
								.withBody("{\"id\": 1, \"name\": \"rs\"}")
				)
		);
		Drifty.Ruleset wanted = maximal();
		everyFieldDiffersFromTheSchemaDefault(wanted);

		FixResult result = new RulesetDriftGroup(
				Map.of("rs", wanted),
				List.of(),
				client,
				new RepoRef("owner", "repo")
		).detect().getFirst().fix().execute();
		assertThat(result.unfixedItems()).isEmpty();

		assertThat(
				paths(wanted, written(postRequestedFor(urlEqualTo(CREATE_URL))))
		).isEmpty();
	}

	/**
	 * {@code target} is the one field left at its default, and it has to be:
	 * the schema refuses {@code includePatterns} and {@code excludePatterns} on
	 * any target but {@code branch} and {@code tag}, so a fixture that moved it
	 * could not also carry those two. {@code tag} would satisfy both — it is
	 * {@code branch} here only because a branch ruleset is the target every
	 * other rule in the fixture is legal on, and this test does not model
	 * GitHub refusing a rule.
	 */
	private static void everyFieldDiffersFromTheSchemaDefault(
			Drifty.Ruleset maximal
	) throws Exception {
		Drifty.Ruleset defaults = Desired.ruleset();
		for (Field field : Drifty.Ruleset.class.getFields()) {
			if ("target".equals(field.getName())) {
				continue;
			}
			assertThat(field.get(maximal))
					.as(
							"%s is at its schema default, so creating this"
									+ " ruleset does not exercise it",
							field.getName()
					)
					.isNotEqualTo(field.get(defaults));
		}
	}

	private static Drifty.Ruleset maximal() {
		return Desired.ruleset()
				.withEnforcement(Drifty.RulesetEnforcement.EVALUATE)
				.withIncludePatterns(List.of("refs/heads/main"))
				.withExcludePatterns(List.of("refs/heads/tmp/*"))
				.withRequiredLinearHistory(true)
				.withNoForcePushes(true)
				.withStrictRequiredStatusChecks(true)
				.withDoNotEnforceStatusChecksOnCreate(true)
				.withRequiredStatusChecks(
						List.of(Desired.statusCheck("build", 15368L))
				)
				.withPullRequest(
						Desired.pullRequestRule()
								.withRequiredApprovingReviewCount(2L)
								.withDismissStaleReviewsOnPush(true)
								.withRequireCodeOwnerReview(true)
								.withRequireLastPushApproval(true)
								.withRequireExtraApprovalForUnattributedChanges(
										false
								)
								.withRequiredReviewThreadResolution(true)
								.withAllowedMergeMethods(
										List.of(Drifty.MergeMethod.SQUASH)
								)
								.withRestrictReviewDismissals(true)
								.withReviewDismissalActors(
										List.of(
												Desired.dismissalActor(
														3L,
														Drifty.DismissalActorType.TEAM
												)
										)
								)
								.withRequiredReviewers(
										List.of(
												Desired.requiredReviewer(
														4L,
														List.of("src/**")
												).withMinimumApprovals(1L)
										)
								)
				)
				.withRequiredCodeScanning(
						List.of(
								Desired.codeScanningTool("CodeQL")
										.withAlertsThreshold(
												Drifty.AlertsThreshold.ALL
										)
										.withSecurityAlertsThreshold(
												Drifty.SecurityAlertsThreshold.CRITICAL
										)
						)
				)
				.withCreation(true)
				.withDeletion(true)
				.withRequiredSignatures(true)
				.withUpdate(true)
				.withUpdateAllowsFetchAndMerge(true)
				.withCommitMessagePattern(
						Desired.rulePattern(
								Drifty.PatternOperator.STARTS_WITH,
								"feat"
						).withName("feat").withNegate(true)
				)
				.withCommitAuthorEmailPattern(
						Desired.rulePattern(
								Drifty.PatternOperator.ENDS_WITH,
								"@example.com"
						)
				)
				.withCommitterEmailPattern(
						Desired.rulePattern(
								Drifty.PatternOperator.CONTAINS,
								"noreply"
						)
				)
				.withBranchNamePattern(
						Desired.rulePattern(
								Drifty.PatternOperator.REGEX,
								"^feature/"
						)
				)
				.withTagNamePattern(
						Desired.rulePattern(
								Drifty.PatternOperator.STARTS_WITH,
								"v"
						)
				)
				.withRequiredDeployments(List.of("production"))
				.withMergeQueue(
						Desired.mergeQueueRule()
								.withCheckResponseTimeoutMinutes(30L)
								.withGroupingStrategy(
										Drifty.MergeQueueGroupingStrategy.HEADGREEN
								)
								.withMaxEntriesToBuild(4L)
								.withMaxEntriesToMerge(3L)
								.withMergeMethod(
										Drifty.MergeQueueMergeMethod.SQUASH
								)
								.withMinEntriesToMerge(2L)
								.withMinEntriesToMergeWaitMinutes(10L)
				)
				.withWorkflows(
						List.of(
								Desired.workflowRule(
										".github/workflows/ci.yml",
										7
								).withSha("0f1e2d3c")
						)
				)
				.withDoNotEnforceWorkflowsOnCreate(true)
				.withFilePathRestrictions(List.of("secrets/*"))
				.withFilePathRestrictionsIgnoredPaths(
						List.of("secrets/README.md")
				)
				.withMaxFilePathLength(200L)
				.withFileExtensionRestrictions(List.of("*.exe"))
				.withMaxFileSize(50L)
				.withMaxFileSizeIgnoredPaths(List.of("assets/**"))
				.withCodeQualitySeverity(Drifty.CodeQualitySeverity.WARNINGS)
				.withCodeCoverage(
						Desired.codeCoverageRule()
								.withMaxCoverageDrop(2.5)
								.withMinimumCoverage(80.0)
				)
				.withCopilotCodeReview(
						Desired.copilotCodeReviewRule()
								.withReviewOnPush(true)
								.withReviewDraftPullRequests(true)
				)
				.withLicenseComplianceScanning(true)
				.withBypassActors(
						List.of(
								Desired.bypassActor(
										1L,
										Drifty.ActorType.TEAM,
										Drifty.BypassMode.ALWAYS
								)
						)
				);
	}

	/**
	 * The ruleset GitHub would return once it had applied the one write the fix
	 * sent — the request body, given the id and name the endpoint fills in,
	 * parsed as the response it shares a shape with.
	 */
	private static ActualRuleset written(RequestPatternBuilder pattern)
			throws Exception {
		List<LoggedRequest> requests = findAll(pattern);
		assertThat(requests).hasSize(1);
		ObjectNode body = (ObjectNode) MAPPER
				.readTree(requests.getFirst().getBodyAsString());
		body.put("id", 1);
		body.put("name", "rs");
		return ActualTypes.ruleset(
				MAPPER.treeToValue(body, RulesetDetailsResponse.class),
				REPOSITORIES
		);
	}

	private RulesetDriftGroup group(
			Drifty.Ruleset wanted,
			ActualRuleset actual
	) {
		return new RulesetDriftGroup(
				Map.of("rs", wanted),
				List.of(actual),
				client,
				new RepoRef("owner", "repo")
		);
	}

	private OrgRulesetDriftGroup orgGroup(
			Drifty.OrgRuleset wanted,
			ActualRuleset actual
	) {
		return new OrgRulesetDriftGroup(
				Map.of("rs", wanted),
				List.of(actual),
				Map.of("api", 11L, "web", 12L),
				client,
				"org"
		);
	}

	private List<String> orgPaths(
			Drifty.OrgRuleset wanted,
			ActualRuleset actual
	) {
		return orgGroup(wanted, actual).detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.map(DriftItem::path)
				.toList();
	}

	private static List<String> paths(
			Drifty.Ruleset wanted,
			ActualRuleset actual
	) {
		return new RulesetDriftGroup(
				Map.of("rs", wanted),
				List.of(actual),
				null,
				new RepoRef("owner", "repo")
		).detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.map(DriftItem::path)
				.toList();
	}

	/** A classic protection's -1, in a check both of them use. */
	@Test
	void minusOneIsAnyAppAsInAClassicProtection() {
		var anyApp = Desired.ruleset()
				.withRequiredStatusChecks(
						List.of(Desired.statusCheck("build", -1L))
				);
		var unset = Desired.ruleset()
				.withRequiredStatusChecks(
						List.of(Desired.statusCheck("build"))
				);

		assertThat(RulesetComparison.request("rs", anyApp, null, null))
				.isEqualTo(RulesetComparison.request("rs", unset, null, null));
	}

}
