package io.github.arlol.githubcheck.drift;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.CheckResult;
import io.github.arlol.githubcheck.actual.ActualRuleset;
import io.github.arlol.githubcheck.client.GitHubClient;

import io.github.arlol.githubcheck.client.Rule;
import io.github.arlol.githubcheck.client.RulePatternOperator;
import io.github.arlol.githubcheck.client.RulesetDetailsResponse;
import io.github.arlol.githubcheck.client.RulesetEnforcement;
import io.github.arlol.githubcheck.client.RulesetTarget;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;

@ExtendWith(LoopbackWireMock.class)
class RulesetDriftGroupTest {

	private GitHubClient client;

	@BeforeEach
	void setUp(WireMockRuntimeInfo wm) {
		client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
	}

	private static ActualRuleset matchingResponse(String name) {
		return ActualTypes.ruleset(
				new RulesetDetailsResponse(
						1L,
						name,
						RulesetTarget.BRANCH,
						RulesetEnforcement.ACTIVE,
						null,
						null,
						null,
						null,
						null,
						null,
						List.of(),
						new RulesetDetailsResponse.Conditions(
								new RulesetDetailsResponse.Conditions.RefName(
										List.of(),
										List.of()
								),
								null,
								null,
								null
						),
						List.of()
				)
		);
	}

	@Test
	void extraRulesetFix_deletesIt() {
		stubFor(
				delete(urlEqualTo("/repos/owner/repo/rulesets/1"))
						.willReturn(aResponse().withStatus(204))
		);
		var desired = Desired.repository("repo");
		var group = new RulesetDriftGroup(
				desired.rulesets,
				List.of(matchingResponse("ci")),
				client,
				new RepoRef("owner", "repo")
		);

		var result = group.detect().getFirst().fix().execute();

		assertThat(result.unfixedItems()).isEmpty();
		verify(deleteRequestedFor(urlEqualTo("/repos/owner/repo/rulesets/1")));
	}

	/**
	 * The create payload has to carry the bypass actors, translated from the
	 * Pkl enum names into the API's spellings.
	 */
	@Test
	void missingRulesetFix_createsItWithBypassActors() {
		stubFor(
				post(urlEqualTo("/repos/owner/repo/rulesets")).willReturn(
						PatchResponse.applying("{\"id\": 1}").withStatus(201)
				)
		);
		var desired = Desired.repository("repo")
				.withRulesets(
						Map.of(
								"ci",
								Desired.ruleset()
										.withBypassActors(
												List.of(
														Desired.bypassActor(
																5L,
																Drifty.ActorType.TEAM,
																Drifty.BypassMode.ALWAYS
														)
												)
										)
						)
				);
		var group = new RulesetDriftGroup(
				desired.rulesets,
				List.of(),
				client,
				new RepoRef("owner", "repo")
		);

		var result = group.detect().getFirst().fix().execute();

		assertThat(result.unfixedItems()).isEmpty();
		verify(
				postRequestedFor(urlEqualTo("/repos/owner/repo/rulesets"))
						.withRequestBody(
								// equalToJson rather than matchingJsonPath:
								// the latter's pattern class has no
								// reachability metadata, so it throws in the
								// native test image.
								equalToJson("""
										{
											"bypass_actors": [
												{
													"actor_id": 5,
													"actor_type": "Team",
													"bypass_mode": "always"
												}
											]
										}
										""", true, true)
						)
		);
	}

	/**
	 * A push ruleset has no conditions: GitHub answers it without any, and the
	 * create body carries none — not an empty object, which GitHub rejects. The
	 * file rules are the same ones a branch ruleset can carry.
	 */
	@Test
	void pushRuleset_hasNoConditionsAndCompareByItsFileRules() {
		stubFor(
				post(urlEqualTo("/repos/owner/repo/rulesets")).willReturn(
						PatchResponse.applying("{\"id\": 2}").withStatus(201)
				)
		);
		var wanted = Desired.ruleset()
				.withTarget(Drifty.RulesetTarget.PUSH)
				.withFileExtensionRestrictions(List.of("*.exe"))
				.withMaxFileSize(5L);
		var matching = ActualTypes.ruleset(
				new RulesetDetailsResponse(
						2L,
						"no-binaries",
						RulesetTarget.PUSH,
						RulesetEnforcement.ACTIVE,
						null,
						null,
						null,
						null,
						null,
						null,
						List.of(),
						null,
						List.of(
								new Rule.FileExtensionRestriction(
										new Rule.FileExtensionRestriction.Parameters(
												List.of("*.exe")
										)
								),
								new Rule.MaxFileSize(
										new Rule.MaxFileSize.Parameters(5)
								)
						)
				)
		);
		var desired = Desired.repository("repo")
				.withRulesets(Map.of("no-binaries", wanted));

		assertThat(
				new RulesetDriftGroup(
						desired.rulesets,
						List.of(matching),
						client,
						new RepoRef("owner", "repo")
				).detect()
		).isEmpty();

		var result = new RulesetDriftGroup(
				desired.rulesets,
				List.of(),
				client,
				new RepoRef("owner", "repo")
		).detect().getFirst().fix().execute();

		assertThat(result.unfixedItems()).isEmpty();
		verify(
				postRequestedFor(urlEqualTo("/repos/owner/repo/rulesets"))
						.withRequestBody(
								equalToJson(
										"""
												{
													"name": "no-binaries",
													"target": "push",
													"enforcement": "active",
													"bypass_actors": [],
													"rules": [
														{"type": "file_extension_restriction",
														 "parameters": {"restricted_file_extensions": ["*.exe"]}},
														{"type": "max_file_size",
														 "parameters": {"max_file_size": 5, "ignored_file_paths": []}}
													]
												}
												""",
										true,
										false
								)
						)
		);
	}

	private static ActualRuleset responseWith(
			String name,
			List<RulesetDetailsResponse.BypassActor> bypassActors,
			List<Rule> rules
	) {
		return ActualTypes.ruleset(
				new RulesetDetailsResponse(
						1L,
						name,
						RulesetTarget.BRANCH,
						RulesetEnforcement.ACTIVE,
						null,
						null,
						null,
						null,
						null,
						null,
						bypassActors,
						new RulesetDetailsResponse.Conditions(
								new RulesetDetailsResponse.Conditions.RefName(
										List.of(),
										List.of()
								),
								null,
								null,
								null
						),
						rules
				)
		);
	}

	@Test
	void noDrift_whenUpdateAllowsFetchAndMergeMatches() {
		var desired = Desired.repository("repo")
				.withRulesets(
						Map.of(
								"ci",
								Desired.ruleset()
										.withUpdate(true)
										.withUpdateAllowsFetchAndMerge(true)
						)
				);
		var group = new RulesetDriftGroup(
				desired.rulesets,
				List.of(
						responseWith(
								"ci",
								List.of(),
								List.of(
										new Rule.Update(
												new Rule.Update.Parameters(true)
										)
								)
						)
				),
				null,
				new RepoRef("owner", "repo")
		);

		assertThat(group.detect()).isEmpty();
	}

	@Test
	void detectsUpdateAllowsFetchAndMergeDrift() {
		var desired = Desired.repository("repo")
				.withRulesets(
						Map.of(
								"ci",
								Desired.ruleset()
										.withUpdate(true)
										.withUpdateAllowsFetchAndMerge(true)
						)
				);
		var group = new RulesetDriftGroup(
				desired.rulesets,
				List.of(
						responseWith(
								"ci",
								List.of(),
								List.of(
										new Rule.Update(
												new Rule.Update.Parameters(
														false
												)
										)
								)
						)
				),
				null,
				new RepoRef("owner", "repo")
		);

		var items = group.detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();

		assertThat(items).singleElement()
				.satisfies(
						item -> assertThat(item.message()).contains(
								"rulesets.ci.update_allows_fetch_and_merge"
						)
				);
	}

	/**
	 * An Update rule with no parameters block reads as "fetch and merge not
	 * allowed" rather than as a null the comparison would choke on.
	 */
	@Test
	void updateRuleWithoutParameters_readsAsNotAllowed() {
		var desired = Desired.repository("repo")
				.withRulesets(
						Map.of(
								"ci",
								Desired.ruleset()
										.withUpdate(true)
										.withUpdateAllowsFetchAndMerge(false)
						)
				);
		var group = new RulesetDriftGroup(
				desired.rulesets,
				List.of(
						responseWith(
								"ci",
								List.of(),
								List.of(new Rule.Update(null))
						)
				),
				null,
				new RepoRef("owner", "repo")
		);

		assertThat(group.detect()).isEmpty();
	}

	@Test
	void noDrift_whenBypassActorsMatch() {
		var desired = Desired.repository("repo")
				.withRulesets(
						Map.of(
								"ci",
								Desired.ruleset()
										.withBypassActors(
												List.of(
														Desired.bypassActor(
																5L,
																Drifty.ActorType.TEAM,
																Drifty.BypassMode.ALWAYS
														)
												)
										)
						)
				);
		var group = new RulesetDriftGroup(
				desired.rulesets,
				List.of(
						responseWith(
								"ci",
								List.of(
										new RulesetDetailsResponse.BypassActor(
												5L,
												"Team",
												RulesetDetailsResponse.BypassActor.BypassMode.ALWAYS
										)
								),
								List.of()
						)
				),
				null,
				new RepoRef("owner", "repo")
		);

		assertThat(group.detect()).isEmpty();
	}

	@Test
	void detectsBypassActorDrift_whenActualHasNone() {
		var desired = Desired.repository("repo")
				.withRulesets(
						Map.of(
								"ci",
								Desired.ruleset()
										.withBypassActors(
												List.of(
														Desired.bypassActor(
																5L,
																Drifty.ActorType.TEAM,
																Drifty.BypassMode.ALWAYS
														)
												)
										)
						)
				);
		var group = new RulesetDriftGroup(
				desired.rulesets,
				List.of(responseWith("ci", List.of(), List.of())),
				null,
				new RepoRef("owner", "repo")
		);

		var items = group.detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();

		assertThat(items).singleElement()
				.satisfies(
						item -> assertThat(item.message())
								.contains("rulesets.ci.bypass_actors")
				);
	}

	@Test
	void noDrift_whenBothEmpty() {
		var desired = Desired.repository("repo");
		var group = new RulesetDriftGroup(
				desired.rulesets,
				List.of(),
				null,
				new RepoRef("owner", "repo")
		);

		assertThat(group.detect()).isEmpty();
	}

	@Test
	void detectsExtraRuleset() {
		var desired = Desired.repository("repo");
		var group = new RulesetDriftGroup(
				desired.rulesets,
				List.of(matchingResponse("ci")),
				null,
				new RepoRef("owner", "repo")
		);

		var items = group.detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();

		assertThat(items).hasSize(1);
		assertThat(items.getFirst()).isInstanceOf(DriftItem.SectionExtra.class);
		assertThat(items.getFirst().message())
				.isEqualTo("rulesets.ci: extra (should not exist)");
	}

	@Test
	void detectsMissingRuleset() {
		var desired = Desired.repository("repo")
				.withRulesets(Map.of("ci", Desired.ruleset()));
		var group = new RulesetDriftGroup(
				desired.rulesets,
				List.of(),
				null,
				new RepoRef("owner", "repo")
		);

		var items = group.detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();

		assertThat(items).hasSize(1);
		assertThat(items.getFirst())
				.isInstanceOf(DriftItem.SectionMissing.class);
		assertThat(items.getFirst().message())
				.isEqualTo("rulesets.ci: missing");
	}

	@Test
	void noDrift_whenRulesetsMatch() {
		var desired = Desired.repository("repo")
				.withRulesets(Map.of("ci", Desired.ruleset()));
		var group = new RulesetDriftGroup(
				desired.rulesets,
				List.of(matchingResponse("ci")),
				null,
				new RepoRef("owner", "repo")
		);

		assertThat(group.detect()).isEmpty();
	}

	@Test
	void detectsMissingIncludePattern() {
		var desired = Desired.repository("repo")
				.withRulesets(
						Map.of(
								"ci",
								Desired.ruleset()
										.withIncludePatterns(
												List.of("refs/heads/main")
										)
						)
				);
		var group = new RulesetDriftGroup(
				desired.rulesets,
				List.of(matchingResponse("ci")),
				null,
				new RepoRef("owner", "repo")
		);

		var items = group.detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();

		assertThat(items).hasSize(1);
		assertThat(items.getFirst()).isInstanceOf(DriftItem.SetDrift.class);
		var drift = (DriftItem.SetDrift) items.getFirst();
		assertThat(drift.path()).isEqualTo("rulesets.ci.include_patterns");
		assertThat(drift.missing()).hasSize(1);
		assertThat(drift.message()).contains("refs/heads/main");
	}

	@Test
	void detectsRequiredLinearHistoryDrift() {
		var desired = Desired.repository("repo")
				.withRulesets(
						Map.of(
								"ci",
								Desired.ruleset()
										.withRequiredLinearHistory(true)
						)
				);
		var group = new RulesetDriftGroup(
				desired.rulesets,
				List.of(matchingResponse("ci")),
				null,
				new RepoRef("owner", "repo")
		);

		var items = group.detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();

		assertThat(items).hasSize(1);
		assertThat(items.getFirst())
				.isInstanceOf(DriftItem.FieldMismatch.class);
		assertThat(items.getFirst().message()).isEqualTo(
				"rulesets.ci.required_linear_history: want=true got=false"
		);
	}

	@Test
	void noDrift_whenRequiredLinearHistoryMatches() {
		var desired = Desired.repository("repo")
				.withRulesets(
						Map.of(
								"ci",
								Desired.ruleset()
										.withRequiredLinearHistory(true)
						)
				);
		var actual = new RulesetDetailsResponse(
				1L,
				"ci",
				RulesetTarget.BRANCH,
				RulesetEnforcement.ACTIVE,
				null,
				null,
				null,
				null,
				null,
				null,
				List.of(),
				new RulesetDetailsResponse.Conditions(
						new RulesetDetailsResponse.Conditions.RefName(
								List.of(),
								List.of()
						),
						null,
						null,
						null
				),
				List.of(new Rule.RequiredLinearHistory())
		);
		var group = new RulesetDriftGroup(
				desired.rulesets,
				List.of(ActualTypes.ruleset(actual)),
				null,
				new RepoRef("owner", "repo")
		);

		assertThat(group.detect()).isEmpty();
	}

	@Test
	void detectsMissingStatusCheck() {
		var check = Desired.statusCheck("build");
		var desired = Desired.repository("repo")
				.withRulesets(
						Map.of(
								"ci",
								Desired.ruleset()
										.withRequiredStatusChecks(
												List.of(check)
										)
						)
				);
		var group = new RulesetDriftGroup(
				desired.rulesets,
				List.of(matchingResponse("ci")),
				null,
				new RepoRef("owner", "repo")
		);

		var items = group.detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();

		assertThat(items).hasSize(1);
		assertThat(items.getFirst()).isInstanceOf(DriftItem.SetDrift.class);
		var drift = (DriftItem.SetDrift) items.getFirst();
		assertThat(drift.path())
				.isEqualTo("rulesets.ci.required_status_checks");
		assertThat(drift.missing()).hasSize(1);
	}

	@Test
	void detectsExtraAndMissingRuleset() {
		var desired = Desired.repository("repo")
				.withRulesets(Map.of("new-ruleset", Desired.ruleset()));
		var group = new RulesetDriftGroup(
				desired.rulesets,
				List.of(matchingResponse("old-ruleset")),
				null,
				new RepoRef("owner", "repo")
		);

		var items = group.detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();

		assertThat(items).hasSize(2);
		assertThat(items).anyMatch(i -> i instanceof DriftItem.SectionMissing);
		assertThat(items).anyMatch(i -> i instanceof DriftItem.SectionExtra);
	}

	/**
	 * A merge queue on GitHub's side with every field at its schema default.
	 */
	private static ActualRuleset withMergeQueueDefaults() {
		return responseWith(
				"rs",
				List.of(),
				List.of(
						new Rule.MergeQueue(
								new Rule.MergeQueue.Parameters(
										60,
										"ALLGREEN",
										5,
										5,
										"MERGE",
										1,
										5
								)
						)
				)
		);
	}

	/** A pull request rule on GitHub's side, every field at its default. */
	private static ActualRuleset withPullRequestDefaults() {
		return withPullRequestDefaults(null, null);
	}

	private static ActualRuleset withPullRequestDefaults(
			Rule.PullRequest.DismissalRestriction dismissalRestriction,
			List<Rule.PullRequest.RequiredReviewer> requiredReviewers
	) {
		return responseWith(
				"rs",
				List.of(),
				List.of(
						new Rule.PullRequest(
								new Rule.PullRequest.Parameters(
										0,
										false,
										false,
										false,
										null,
										false,
										List.of("merge", "squash", "rebase"),
										dismissalRestriction,
										requiredReviewers
								)
						)
				)
		);
	}

	/**
	 * One case per ruleset field: the config differs from GitHub in that field
	 * alone, and the run has to report that field and nothing else.
	 * <p>
	 * Written as a table because the failure it guards against is silent. Every
	 * comparison here is a
	 * {@code DriftGroup.ocompare(...).ifPresent(items::add)}, and dropping the
	 * {@code ifPresent} from any one of them compares the field, builds the
	 * drift item and throws it away — no error, no failed request, a setting
	 * drifty quietly stops reporting. Mutation testing found fifteen fields
	 * where exactly that change broke no test: the comparisons ran under
	 * fixtures that happened to match, so line coverage was full and nothing
	 * asserted the result.
	 * <p>
	 * The single-element assertion is the load-bearing half. Asserting only
	 * that the path is present would still pass if a comparison leaked a second
	 * item, and comparing one field at a time is what says which comparison
	 * produced which path.
	 */
	@ParameterizedTest(name = "{0}")
	@MethodSource
	void driftInOneFieldIsReportedAsThatField(
			String path,
			Drifty.Ruleset wanted,
			ActualRuleset actual
	) {
		assertThat(paths(wanted, actual)).containsExactly(path);
	}

	static Stream<Arguments> driftInOneFieldIsReportedAsThatField() {
		var matching = matchingResponse("rs");
		var mergeQueue = withMergeQueueDefaults();
		var pullRequest = withPullRequestDefaults();
		var wantedQueue = Desired.ruleset()
				.withMergeQueue(Desired.mergeQueueRule());
		var wantedPr = Desired.ruleset()
				.withPullRequest(Desired.pullRequestRule());
		var wantedPattern = Desired.ruleset()
				.withCommitMessagePattern(
						Desired.rulePattern(
								Drifty.PatternOperator.STARTS_WITH,
								"feat:"
						).withName("feat")
				);
		var wantedWorkflow = Desired.ruleset()
				.withWorkflows(
						List.of(
								Desired.workflowRule("ci.yml", 7).withSha("new")
						)
				);
		return Stream.of(
				Arguments.of(
						"rulesets.rs.workflows",
						wantedWorkflow,
						withWorkflow("old", null)
				),
				Arguments.of(
						"rulesets.rs.workflows",
						wantedWorkflow,
						withWorkflow(null, null)
				),
				Arguments.of(
						"rulesets.rs.workflows.do_not_enforce_on_create",
						wantedWorkflow.withDoNotEnforceWorkflowsOnCreate(true),
						withWorkflow("new", null)
				),
				Arguments.of(
						"rulesets.rs.workflows.do_not_enforce_on_create",
						wantedWorkflow.withDoNotEnforceWorkflowsOnCreate(false),
						withWorkflow("new", true)
				),
				// Top-level booleans and listings.
				Arguments.of(
						"rulesets.rs.creation",
						Desired.ruleset().withCreation(true),
						matching
				),
				Arguments.of(
						"rulesets.rs.required_signatures",
						Desired.ruleset().withRequiredSignatures(true),
						matching
				),
				Arguments.of(
						"rulesets.rs.update",
						Desired.ruleset().withUpdate(true),
						matching
				),
				Arguments.of(
						"rulesets.rs.required_deployments",
						Desired.ruleset()
								.withRequiredDeployments(List.of("production")),
						matching
				),
				Arguments.of(
						"rulesets.rs.max_file_size",
						Desired.ruleset().withMaxFileSize(50L),
						matching
				),
				// The two file rules' exemptions, against the rule itself
				// already in place.
				Arguments.of(
						"rulesets.rs.file_path_restrictions.ignored_file_paths",
						Desired.ruleset()
								.withFilePathRestrictions(List.of("secrets/*"))
								.withFilePathRestrictionsIgnoredPaths(
										List.of("secrets/README.md")
								),
						responseWith(
								"rs",
								List.of(),
								List.of(
										new Rule.FilePathRestriction(
												new Rule.FilePathRestriction.Parameters(
														List.of("secrets/*")
												)
										)
								)
						)
				),
				Arguments.of(
						"rulesets.rs.max_file_size.ignored_file_paths",
						Desired.ruleset()
								.withMaxFileSize(50L)
								.withMaxFileSizeIgnoredPaths(
										List.of("assets/**")
								),
						responseWith(
								"rs",
								List.of(),
								List.of(
										new Rule.MaxFileSize(
												new Rule.MaxFileSize.Parameters(
														50
												)
										)
								)
						)
				),
				// The five pattern rules, each reached by its own
				// checkPatternRule call.
				Arguments.of(
						"rulesets.rs.commit_message_pattern",
						Desired.ruleset()
								.withCommitMessagePattern(
										Desired.rulePattern(
												Drifty.PatternOperator.STARTS_WITH,
												"feat:"
										)
								),
						matching
				),
				Arguments.of(
						"rulesets.rs.commit_author_email_pattern",
						Desired.ruleset()
								.withCommitAuthorEmailPattern(
										Desired.rulePattern(
												Drifty.PatternOperator.ENDS_WITH,
												"@example.com"
										)
								),
						matching
				),
				Arguments.of(
						"rulesets.rs.committer_email_pattern",
						Desired.ruleset()
								.withCommitterEmailPattern(
										Desired.rulePattern(
												Drifty.PatternOperator.CONTAINS,
												"@"
										)
								),
						matching
				),
				Arguments.of(
						"rulesets.rs.branch_name_pattern",
						Desired.ruleset()
								.withBranchNamePattern(
										Desired.rulePattern(
												Drifty.PatternOperator.REGEX,
												"^feature/"
										)
								),
						matching
				),
				Arguments.of(
						"rulesets.rs.tag_name_pattern",
						Desired.ruleset()
								.withTagNamePattern(
										Desired.rulePattern(
												Drifty.PatternOperator.STARTS_WITH,
												"v"
										)
								),
						matching
				),
				// The merge queue's seven fields, against a queue GitHub
				// already has: a config with no queue at all reports the
				// section, not the field.
				Arguments.of(
						"rulesets.rs.merge_queue.check_response_timeout_minutes",
						wantedQueue.withMergeQueue(
								Desired.mergeQueueRule()
										.withCheckResponseTimeoutMinutes(30L)
						),
						mergeQueue
				),
				Arguments.of(
						"rulesets.rs.merge_queue.grouping_strategy",
						wantedQueue.withMergeQueue(
								Desired.mergeQueueRule()
										.withGroupingStrategy(
												Drifty.MergeQueueGroupingStrategy.HEADGREEN
										)
						),
						mergeQueue
				),
				Arguments.of(
						"rulesets.rs.merge_queue.max_entries_to_build",
						wantedQueue.withMergeQueue(
								Desired.mergeQueueRule()
										.withMaxEntriesToBuild(10L)
						),
						mergeQueue
				),
				Arguments.of(
						"rulesets.rs.merge_queue.merge_method",
						wantedQueue.withMergeQueue(
								Desired.mergeQueueRule()
										.withMergeMethod(
												Drifty.MergeQueueMergeMethod.SQUASH
										)
						),
						mergeQueue
				),
				Arguments.of(
						"rulesets.rs.merge_queue.min_entries_to_merge",
						wantedQueue.withMergeQueue(
								Desired.mergeQueueRule()
										.withMinEntriesToMerge(2L)
						),
						mergeQueue
				),
				Arguments.of(
						"rulesets.rs.merge_queue.min_entries_to_merge_wait_minutes",
						wantedQueue.withMergeQueue(
								Desired.mergeQueueRule()
										.withMinEntriesToMergeWaitMinutes(10L)
						),
						mergeQueue
				),
				Arguments.of(
						"rulesets.rs.required_status_checks.do_not_enforce_on_create",
						Desired.ruleset()
								.withRequiredStatusChecks(
										List.of(Desired.statusCheck("build"))
								)
								.withDoNotEnforceStatusChecksOnCreate(true),
						responseWith(
								"rs",
								List.of(),
								List.of(
										new Rule.RequiredStatusChecks(
												new Rule.RequiredStatusChecks.Parameters(
														List.of(
																new Rule.StatusCheck(
																		"build",
																		null
																)
														),
														false
												)
										)
								)
						)
				),
				Arguments.of(
						"rulesets.rs.pull_request.dismissal_restriction.enabled",
						wantedPr.withPullRequest(
								Desired.pullRequestRule()
										.withRestrictReviewDismissals(true)
						),
						pullRequest
				),
				Arguments.of(
						"rulesets.rs.pull_request.dismissal_restriction.allowed_actors",
						wantedPr.withPullRequest(
								Desired.pullRequestRule()
										.withRestrictReviewDismissals(true)
										.withReviewDismissalActors(
												List.of(
														Desired.dismissalActor(
																3L,
																Drifty.DismissalActorType.TEAM
														)
												)
										)
						),
						withPullRequestDefaults(
								new Rule.PullRequest.DismissalRestriction(
										true,
										List.of()
								),
								null
						)
				),
				Arguments.of(
						"rulesets.rs.pull_request.required_reviewers",
						wantedPr.withPullRequest(
								Desired.pullRequestRule()
										.withRequiredReviewers(
												List.of(
														Desired.requiredReviewer(
																4L,
																List.of(
																		"src/**"
																)
														)
												)
										)
						),
						pullRequest
				),
				// The review rules.
				Arguments.of(
						"rulesets.rs.code_quality.severity",
						Desired.ruleset()
								.withCodeQualitySeverity(
										Drifty.CodeQualitySeverity.ERRORS
								),
						matching
				),
				Arguments.of(
						"rulesets.rs.license_compliance_scanning",
						Desired.ruleset().withLicenseComplianceScanning(true),
						matching
				),
				Arguments.of(
						"rulesets.rs.code_coverage",
						Desired.ruleset()
								.withCodeCoverage(Desired.codeCoverageRule()),
						matching
				),
				Arguments.of(
						"rulesets.rs.code_coverage.max_coverage_drop",
						Desired.ruleset()
								.withCodeCoverage(
										Desired.codeCoverageRule()
												.withMaxCoverageDrop(2.5)
								),
						responseWith(
								"rs",
								List.of(),
								List.of(
										new Rule.CodeCoverage(
												new Rule.CodeCoverage.Parameters(
														null,
														null
												)
										)
								)
						)
				),
				Arguments.of(
						"rulesets.rs.code_coverage.minimum_coverage",
						Desired.ruleset()
								.withCodeCoverage(
										Desired.codeCoverageRule()
												.withMinimumCoverage(80.0)
								),
						responseWith(
								"rs",
								List.of(),
								List.of(
										new Rule.CodeCoverage(
												new Rule.CodeCoverage.Parameters(
														null,
														null
												)
										)
								)
						)
				),
				Arguments.of(
						"rulesets.rs.copilot_code_review",
						Desired.ruleset()
								.withCopilotCodeReview(
										Desired.copilotCodeReviewRule()
								),
						matching
				),
				Arguments.of(
						"rulesets.rs.copilot_code_review.review_on_push",
						Desired.ruleset()
								.withCopilotCodeReview(
										Desired.copilotCodeReviewRule()
												.withReviewOnPush(true)
								),
						responseWith(
								"rs",
								List.of(),
								List.of(
										new Rule.CopilotCodeReview(
												new Rule.CopilotCodeReview.Parameters(
														false,
														false
												)
										)
								)
						)
				),
				Arguments.of(
						"rulesets.rs.copilot_code_review.review_draft_pull_requests",
						Desired.ruleset()
								.withCopilotCodeReview(
										Desired.copilotCodeReviewRule()
												.withReviewDraftPullRequests(
														true
												)
								),
						responseWith(
								"rs",
								List.of(),
								List.of(
										new Rule.CopilotCodeReview(
												new Rule.CopilotCodeReview.Parameters(
														false,
														false
												)
										)
								)
						)
				),
				// The pull request fields nothing reached.
				Arguments.of(
						"rulesets.rs.pull_request.require_extra_approval_for_unattributed_changes",
						wantedPr.withPullRequest(
								Desired.pullRequestRule()
										.withRequireExtraApprovalForUnattributedChanges(
												false
										)
						),
						pullRequest
				),
				Arguments.of(
						"rulesets.rs.pull_request.require_last_push_approval",
						wantedPr.withPullRequest(
								Desired.pullRequestRule()
										.withRequireLastPushApproval(true)
						),
						pullRequest
				),
				Arguments.of(
						"rulesets.rs.pull_request.allowed_merge_methods",
						wantedPr.withPullRequest(
								Desired.pullRequestRule()
										.withAllowedMergeMethods(
												List.of(
														Drifty.MergeMethod.SQUASH
												)
										)
						),
						pullRequest
				),
				// The schema's empty list is every method, so GitHub allowing
				// fewer is drift.
				Arguments.of(
						"rulesets.rs.pull_request.allowed_merge_methods",
						wantedPr,
						withAllowedMergeMethods(List.of("squash"))
				),
				Arguments.of(
						"rulesets.rs.required_code_scanning",
						Desired.ruleset()
								.withRequiredCodeScanning(
										List.of(
												Desired.codeScanningTool(
														"CodeQL"
												)
										)
								),
						withCodeScanning(
								Rule.AlertsThreshold.NONE,
								Rule.SecurityAlertsThreshold.HIGH_OR_HIGHER
						)
				),
				Arguments.of(
						"rulesets.rs.required_code_scanning",
						Desired.ruleset()
								.withRequiredCodeScanning(
										List.of(
												Desired.codeScanningTool(
														"CodeQL"
												)
										)
								),
						withCodeScanning(
								Rule.AlertsThreshold.ERRORS,
								Rule.SecurityAlertsThreshold.CRITICAL
						)
				),
				Arguments.of(
						"rulesets.rs.commit_message_pattern.operator",
						wantedPattern,
						withCommitMessagePattern(
								"feat",
								false,
								RulePatternOperator.CONTAINS
						)
				),
				Arguments.of(
						"rulesets.rs.commit_message_pattern.negate",
						wantedPattern,
						withCommitMessagePattern(
								"feat",
								true,
								RulePatternOperator.STARTS_WITH
						)
				),
				Arguments.of(
						"rulesets.rs.commit_message_pattern.name",
						wantedPattern,
						withCommitMessagePattern(
								"other",
								false,
								RulePatternOperator.STARTS_WITH
						)
				),
				Arguments.of(
						"rulesets.rs.bypass_actors",
						Desired.ruleset(),
						responseWith("rs", List.of(TEAM_FIVE), List.of())
				)
		);
	}

	private static final RulesetDetailsResponse.BypassActor TEAM_FIVE = new RulesetDetailsResponse.BypassActor(
			5L,
			"Team",
			RulesetDetailsResponse.BypassActor.BypassMode.ALWAYS
	);

	private static ActualRuleset withWorkflow(
			String sha,
			Boolean doNotEnforceOnCreate
	) {
		return responseWith(
				"rs",
				List.of(),
				List.of(
						new Rule.Workflows(
								new Rule.Workflows.Parameters(
										doNotEnforceOnCreate,
										List.of(
												new Rule.Workflows.Workflow(
														"ci.yml",
														7L,
														null,
														sha
												)
										)
								)
						)
				)
		);
	}

	/**
	 * GitHub documents no default for the flag, so a config that says nothing
	 * about it is not compared, and "off" matches a flag GitHub leaves out.
	 */
	@Test
	void theWorkflowsFlagIsComparedOnlyWhenDeclared() {
		var wanted = Desired.ruleset()
				.withWorkflows(List.of(Desired.workflowRule("ci.yml", 7)));

		assertThat(paths(wanted, withWorkflow(null, true))).isEmpty();
		assertThat(paths(wanted, withWorkflow(null, false))).isEmpty();
		assertThat(
				paths(
						wanted.withDoNotEnforceWorkflowsOnCreate(false),
						withWorkflow(null, null)
				)
		).isEmpty();
	}

	private static ActualRuleset withAllowedMergeMethods(List<String> methods) {
		return responseWith(
				"rs",
				List.of(),
				List.of(
						new Rule.PullRequest(
								new Rule.PullRequest.Parameters(
										0,
										false,
										false,
										false,
										null,
										false,
										methods
								)
						)
				)
		);
	}

	private static ActualRuleset withCodeScanning(
			Rule.AlertsThreshold alerts,
			Rule.SecurityAlertsThreshold securityAlerts
	) {
		return responseWith(
				"rs",
				List.of(),
				List.of(
						new Rule.CodeScanning(
								new Rule.CodeScanning.Parameters(
										List.of(
												new Rule.CodeScanningTool(
														"CodeQL",
														alerts,
														securityAlerts
												)
										)
								)
						)
				)
		);
	}

	private static ActualRuleset withCommitMessagePattern(
			String name,
			boolean negate,
			RulePatternOperator operator
	) {
		return responseWith(
				"rs",
				List.of(),
				List.of(
						new Rule.CommitMessagePattern(
								new Rule.PatternParameters(
										name,
										negate,
										operator,
										"feat:"
								)
						)
				)
		);
	}

	/**
	 * GitHub's docs: "enabled by default, for both new and existing rulesets".
	 */
	@Test
	void theExtraApprovalForUnattributedChangesIsOnByDefault() {
		var wanted = Desired.ruleset()
				.withPullRequest(Desired.pullRequestRule());

		assertThat(paths(wanted, withExtraApproval(true))).isEmpty();
		assertThat(paths(wanted, withExtraApproval(false))).containsExactly(
				"rulesets.rs.pull_request.require_extra_approval_for_unattributed_changes"
		);
	}

	private static ActualRuleset withExtraApproval(boolean required) {
		return responseWith(
				"rs",
				List.of(),
				List.of(
						new Rule.PullRequest(
								new Rule.PullRequest.Parameters(
										0,
										false,
										false,
										false,
										required,
										false,
										null
								)
						)
				)
		);
	}

	/** GitHub leaving a rule's optional parameters out says nothing drifted. */
	@Test
	void whatGitHubLeavesUnsaidReadsAsItsDefault() {
		assertThat(
				paths(
						Desired.ruleset()
								.withPullRequest(Desired.pullRequestRule()),
						withAllowedMergeMethods(null)
				)
		).isEmpty();
		assertThat(
				paths(
						Desired.ruleset()
								.withCommitMessagePattern(
										Desired.rulePattern(
												Drifty.PatternOperator.STARTS_WITH,
												"feat:"
										)
								),
						withCommitMessagePattern(
								"",
								false,
								RulePatternOperator.STARTS_WITH
						)
				)
		).isEmpty();
	}

	/**
	 * A bypass list GitHub withholds is not an empty one: it is reported as
	 * unreadable whatever the config wants, no fix is offered for it, and a fix
	 * of another field leaves the list out of the PUT rather than write over
	 * actors nobody saw.
	 */
	@Test
	void aWithheldBypassListIsReportedAndNeverWritten() {
		stubFor(
				put(urlEqualTo("/repos/owner/repo/rulesets/1"))
						.willReturn(PatchResponse.applying("{\"id\": 1}"))
		);
		var withheld = responseWith("rs", null, List.of());

		var untouched = group(Desired.ruleset(), withheld).detect();
		assertThat(untouched).singleElement().satisfies(fix -> {
			assertThat(fix.actionable()).isFalse();
			assertThat(fix.items()).singleElement()
					.isInstanceOf(DriftItem.Unavailable.class)
					.extracting(DriftItem::path)
					.isEqualTo("rulesets.rs.bypass_actors");
			assertThat(fix.fix().execute().unfixedItems()).hasSize(1);
		});

		var drifted = group(
				Desired.ruleset()
						.withDeletion(true)
						.withBypassActors(
								List.of(
										Desired.bypassActor(
												5L,
												Drifty.ActorType.TEAM,
												Drifty.BypassMode.ALWAYS
										)
								)
						),
				withheld
		).detect();
		assertThat(drifted).hasSize(2);
		assertThat(drifted.getFirst().items()).extracting(DriftItem::path)
				.containsExactly("rulesets.rs.deletion");
		drifted.forEach(fix -> fix.fix().execute());
		verify(
				1,
				putRequestedFor(urlEqualTo("/repos/owner/repo/rulesets/1"))
						.withRequestBody(equalToJson("""
								{
								  "name": "rs",
								  "target": "branch",
								  "enforcement": "active",
								  "conditions": {
								    "ref_name": {"include": [], "exclude": []}
								  },
								  "rules": [{"type": "deletion"}]
								}
								"""))
		);
	}

	/**
	 * The PUT replaces every rule, so a ruleset holding one drifty cannot send
	 * back is reported and never written, whatever else drifted in it. The
	 * other rulesets are created and deleted as usual, except an undeclared one
	 * with such a rule.
	 */
	@Test
	void aRulesetWithAnUnknownRuleIsReportedAndNeverWritten() {
		var actual = responseWith(
				"rs",
				List.of(),
				List.of(new Rule.Unknown("secret_scanning"))
		);

		var untouched = group(Desired.ruleset(), actual).detect();
		assertThat(untouched).singleElement().satisfies(fix -> {
			assertThat(fix.actionable()).isFalse();
			assertThat(fix.items()).extracting(DriftItem::message)
					.containsExactly(
							"rulesets.rs.rules extra: [secret_scanning]"
					);
		});

		var drifted = group(Desired.ruleset().withDeletion(true), actual)
				.detect();
		assertThat(drifted).singleElement().satisfies(fix -> {
			assertThat(fix.actionable()).isFalse();
			var unfixed = fix.fix().execute().unfixedItems();
			assertThat(unfixed).extracting(u -> u.item().path())
					.containsExactly(
							"rulesets.rs.deletion",
							"rulesets.rs.rules"
					);
			assertThat(unfixed).allSatisfy(u -> {
				assertThat(u.reason()).contains("secret_scanning");
				assertThat(u.outcome())
						.isEqualTo(CheckResult.Outcome.LEFT_ALONE);
			});
		});
		verify(0, putRequestedFor(anyUrl()));
	}

	@Test
	void anUnknownRuleDoesNotKeepTheOtherRulesetsFromBeingFixed() {
		stubFor(
				post(urlEqualTo("/repos/owner/repo/rulesets")).willReturn(
						PatchResponse.applying("{\"id\": 2}").withStatus(201)
				)
		);
		stubFor(delete(anyUrl()).willReturn(aResponse().withStatus(204)));
		var group = new RulesetDriftGroup(
				Map.of("new", Desired.ruleset()),
				List.of(
						responseWith(
								"undeclared",
								List.of(),
								List.of(new Rule.Unknown("secret_scanning"))
						),
						matchingResponse("old")
				),
				client,
				new RepoRef("owner", "repo")
		);

		var outcome = DriftFixer.applyFixes(Map.of(group, group.detect()));

		assertThat(outcome.fixed()).extracting(DriftItem::path)
				.containsExactly("rulesets.new", "rulesets.old");
		assertThat(outcome.unfixedItems()).extracting(DriftItem::path)
				.containsExactly("rulesets.undeclared");
		verify(postRequestedFor(urlEqualTo("/repos/owner/repo/rulesets")));
		verify(
				1,
				deleteRequestedFor(urlEqualTo("/repos/owner/repo/rulesets/1"))
		);
	}

	/** A deletion would discard what no config can bring back. */
	@Test
	void anExtraRulesetNoConfigCouldRecreateStays() {
		var enterpriseOwner = new RulesetDetailsResponse.BypassActor(
				null,
				"EnterpriseOwner",
				RulesetDetailsResponse.BypassActor.BypassMode.ALWAYS
		);
		var unknownRule = List.<Rule>of(new Rule.Unknown("secret_scanning"));
		assertStays(
				responseWith("old", List.of(), unknownRule),
				"no config could recreate it: drifty does not know its rule secret_scanning; delete it in its settings on GitHub"
		);
		assertStays(
				responseWith("old", List.of(enterpriseOwner), List.of()),
				"no config could recreate it: drifty cannot declare its bypass actor EnterpriseOwner:null:always; delete it in its settings on GitHub"
		);
		assertStays(
				responseWith("old", List.of(enterpriseOwner), unknownRule),
				"no config could recreate it: drifty does not know its rule secret_scanning, and drifty cannot declare its bypass actor EnterpriseOwner:null:always; delete it in its settings on GitHub"
		);
		assertStays(
				responseWith("old", null, unknownRule),
				"no config could recreate it: drifty does not know its rule secret_scanning; delete it in its settings on GitHub"
		);
	}

	/** Whoever is on the list could be of a kind no config can declare. */
	@Test
	void anExtraRulesetWithAWithheldBypassListStays() {
		assertStays(
				responseWith("old", null, List.of()),
				"drifty cannot tell whether a config could recreate it: GitHub withholds the bypass list from a token that cannot edit the ruleset; use a token that can, or delete it in its settings on GitHub"
		);
	}

	@Test
	void anExtraRulesetWithAnActorGitHubDoesNotNameStays() {
		var unnamed = new RulesetDetailsResponse.BypassActor(
				null,
				null,
				RulesetDetailsResponse.BypassActor.BypassMode.ALWAYS
		);
		var enterpriseOwner = new RulesetDetailsResponse.BypassActor(
				null,
				"EnterpriseOwner",
				RulesetDetailsResponse.BypassActor.BypassMode.ALWAYS
		);
		assertStays(
				responseWith("old", List.of(TEAM_FIVE, unnamed), List.of()),
				"drifty cannot tell whether a config could recreate it: GitHub does not name an actor on its bypass list; remove that actor or delete the ruleset in its settings on GitHub"
		);
		assertStays(
				responseWith(
						"old",
						List.of(unnamed, enterpriseOwner),
						List.of()
				),
				"no config could recreate it: drifty cannot declare its bypass actor EnterpriseOwner:null:always; delete it in its settings on GitHub"
		);
	}

	@ParameterizedTest
	@CsvSource({ "5, RepositoryRole", "15368, Integration" })
	void anExtraRulesetWithAKnownBypassActorIsDeleted(long id, String type) {
		stubFor(delete(anyUrl()).willReturn(aResponse().withStatus(204)));
		var actor = new RulesetDetailsResponse.BypassActor(
				id,
				type,
				RulesetDetailsResponse.BypassActor.BypassMode.ALWAYS
		);
		var group = new RulesetDriftGroup(
				Map.of(),
				List.of(responseWith("old", List.of(actor), List.of())),
				client,
				new RepoRef("owner", "repo")
		);
		var drifts = Map.of(group, group.detect());

		assertThat(DriftFixer.fixPreview(drifts)).containsExactly("rulesets");
		var outcome = DriftFixer.applyFixes(drifts);

		assertThat(outcome.unfixed()).isEmpty();
		assertThat(outcome.fixed()).extracting(DriftItem::message)
				.containsExactly("rulesets.old: extra (should not exist)");
		verify(deleteRequestedFor(urlEqualTo("/repos/owner/repo/rulesets/1")));
	}

	private void assertStays(ActualRuleset extra, String reason) {
		var group = new RulesetDriftGroup(
				Map.of(),
				List.of(extra),
				client,
				new RepoRef("owner", "repo")
		);
		var drifts = Map.of(group, group.detect());

		assertThat(DriftFixer.fixPreview(drifts)).isEmpty();
		var outcome = DriftFixer.applyFixes(drifts);
		assertThat(outcome.fixed()).isEmpty();
		assertThat(outcome.unfixed()).singleElement().satisfies(u -> {
			assertThat(u.item().message()).isEqualTo(
					"rulesets.old: extra (should not exist), left alone by --fix ("
							+ reason + ")"
			);
			assertThat(u.reason()).isEqualTo(reason);
			assertThat(u.outcome()).isEqualTo(CheckResult.Outcome.LEFT_ALONE);
		});
		verify(0, anyRequestedFor(anyUrl()));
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

	private static List<DriftItem> items(
			Drifty.Ruleset wanted,
			ActualRuleset actual
	) {
		return new RulesetDriftGroup(
				Map.of("rs", wanted),
				List.of(actual),
				null,
				new RepoRef("owner", "repo")
		).detect().stream().flatMap(f -> f.items().stream()).toList();
	}

	private static List<String> paths(
			Drifty.Ruleset wanted,
			ActualRuleset actual
	) {
		return items(wanted, actual).stream().map(DriftItem::path).toList();
	}

	@Test
	void detectsTargetEnforcementAndExcludePatterns() {
		var wanted = Desired.ruleset()
				.withTarget(Drifty.RulesetTarget.TAG)
				.withEnforcement(Drifty.RulesetEnforcement.EVALUATE)
				.withExcludePatterns(List.of("refs/tags/v0*"));

		assertThat(paths(wanted, matchingResponse("rs")))
				.containsExactlyInAnyOrder(
						"rulesets.rs.target",
						"rulesets.rs.enforcement",
						"rulesets.rs.exclude_patterns"
				);
	}

	@Test
	void aPullRequestRuleOnlyOneSideHasIsMissingOrExtra() {
		var withRule = responseWith(
				"rs",
				List.of(),
				List.of(
						new Rule.PullRequest(
								new Rule.PullRequest.Parameters(
										1,
										true,
										false,
										false,
										null,
										true,
										List.of("squash")
								)
						)
				)
		);

		assertThat(items(Desired.ruleset(), withRule)).singleElement()
				.isInstanceOf(DriftItem.SectionExtra.class)
				.extracting(DriftItem::path)
				.isEqualTo("rulesets.rs.pull_request");
		assertThat(
				items(
						Desired.ruleset()
								.withPullRequest(Desired.pullRequestRule()),
						matchingResponse("rs")
				)
		).singleElement()
				.isInstanceOf(DriftItem.SectionMissing.class)
				.extracting(DriftItem::path)
				.isEqualTo("rulesets.rs.pull_request");

		var wanted = Desired.ruleset()
				.withPullRequest(
						Desired.pullRequestRule()
								.withRequiredApprovingReviewCount(2L)
								.withRequireCodeOwnerReview(true)
								.withAllowedMergeMethods(
										List.of(Drifty.MergeMethod.SQUASH)
								)
				);
		assertThat(paths(wanted, withRule)).containsExactlyInAnyOrder(
				"rulesets.rs.pull_request.required_approving_review_count",
				"rulesets.rs.pull_request.dismiss_stale_reviews_on_push",
				"rulesets.rs.pull_request.require_code_owner_review",
				"rulesets.rs.pull_request.required_review_thread_resolution"
		);
	}

	@Test
	void mergeQueueWorkflowsAndFileRulesAreComparedWhenEitherSideHasThem() {
		var wanted = Desired.ruleset()
				.withMergeQueue(
						Desired.mergeQueueRule().withMaxEntriesToMerge(10L)
				)
				.withWorkflows(
						List.of(
								Desired.workflowRule(
										".github/workflows/ci.yml",
										7
								)
						)
				)
				.withFilePathRestrictions(List.of("secrets/*"))
				.withFileExtensionRestrictions(List.of("*.exe"))
				.withMaxFilePathLength(200L)
				.withMaxFileSize(50L);
		var actual = responseWith(
				"rs",
				List.of(),
				List.of(
						new Rule.MergeQueue(
								new Rule.MergeQueue.Parameters(
										60,
										"ALLGREEN",
										5,
										5,
										"MERGE",
										1,
										5
								)
						),
						new Rule.MaxFileSize(
								new Rule.MaxFileSize.Parameters(50)
						)
				)
		);

		assertThat(paths(wanted, actual)).containsExactlyInAnyOrder(
				"rulesets.rs.merge_queue.max_entries_to_merge",
				"rulesets.rs.workflows",
				"rulesets.rs.file_path_restrictions",
				"rulesets.rs.file_extension_restrictions",
				"rulesets.rs.max_file_path_length"
		);
		assertThat(paths(Desired.ruleset(), matchingResponse("rs"))).isEmpty();
	}

	@Test
	void strictStatusChecksAreComparedOnlyWithChecks() {
		var wanted = Desired.ruleset().withStrictRequiredStatusChecks(true);
		assertThat(paths(wanted, matchingResponse("rs"))).isEmpty();

		var withChecks = wanted.withRequiredStatusChecks(
				List.of(Desired.statusCheck("build"))
		);
		assertThat(paths(withChecks, matchingResponse("rs")))
				.containsExactlyInAnyOrder(
						"rulesets.rs.required_status_checks",
						"rulesets.rs.required_status_checks.strict"
				);
	}

	/**
	 * GitHub refuses "main" beside "Main". The create failed, "Main" was
	 * deleted as an extra, and the repository had no ruleset left.
	 */
	@ParameterizedTest
	@CsvSource({ "main, Main", "cafe, Café" })
	void aRulesetInAnotherSpellingIsRenamedAndNeverDeleted(
			String declared,
			String onGitHub
	) {
		stubFor(
				post(urlEqualTo("/repos/owner/repo/rulesets")).willReturn(
						aResponse().withStatus(422)
								.withBody(
										"""
												{"message": "Validation Failed", "errors": ["Name must be unique"]}
												"""
								)
				)
		);
		stubFor(
				put(urlEqualTo("/repos/owner/repo/rulesets/1"))
						.willReturn(PatchResponse.applying("{\"id\": 1}"))
		);
		stubFor(delete(anyUrl()).willReturn(aResponse().withStatus(204)));
		var group = new RulesetDriftGroup(
				Map.of(declared, Desired.ruleset()),
				List.of(matchingResponse(onGitHub)),
				client,
				new RepoRef("owner", "repo")
		);

		var drifts = group.detect();
		var outcome = DriftFixer.applyFixes(Map.of(group, drifts));

		assertThat(drifts).flatExtracting(DriftFix::items)
				.extracting(DriftItem::message)
				.containsExactly(
						"rulesets." + declared + ".name: want=" + declared
								+ " got=" + onGitHub
				);
		assertThat(outcome.unfixed()).isEmpty();
		verify(0, deleteRequestedFor(anyUrl()));
		verify(
				putRequestedFor(urlEqualTo("/repos/owner/repo/rulesets/1"))
						.withRequestBody(
								equalToJson(
										"{\"name\": \"" + declared + "\"}",
										true,
										true
								)
						)
		);
	}

	@Test
	void anExtraRulesetStaysWhenACreateFailed() {
		stubFor(
				post(urlEqualTo("/repos/owner/repo/rulesets"))
						.willReturn(aResponse().withStatus(422))
		);
		stubFor(delete(anyUrl()).willReturn(aResponse().withStatus(204)));
		var group = new RulesetDriftGroup(
				Map.of("new", Desired.ruleset()),
				List.of(matchingResponse("old")),
				client,
				new RepoRef("owner", "repo")
		);

		var outcome = DriftFixer.applyFixes(Map.of(group, group.detect()));

		assertThat(outcome.fixed()).isEmpty();
		assertThat(outcome.unfixed()).hasSize(2);
		assertThat(outcome.unfixed().getLast().item().message())
				.isEqualTo("rulesets.old: extra (should not exist)");
		assertThat(outcome.unfixed().getLast().reason()).startsWith(
				"not deleted while these differ from the config: rulesets.new ("
		);
		verify(0, deleteRequestedFor(anyUrl()));
	}

	@Test
	void anExtraRulesetStaysWhileClassicProtectionIsUnavailable() {
		var group = new RulesetDriftGroup(
				Map.of(),
				List.of(matchingResponse("old")),
				client,
				new RepoRef("owner", "repo")
		);
		var unavailable = new UnavailableDriftGroup<>(
				Drifty.GroupName.BRANCH_PROTECTION,
				List.of("main"),
				"not on this plan"
		);

		var outcome = DriftFixer.applyFixes(
				Map.of(group, group.detect(), unavailable, unavailable.detect())
		);

		assertThat(outcome.fixed()).isEmpty();
		assertThat(outcome.unfixed().getLast().reason())
				.contains("branch_protection.main");
		verify(0, deleteRequestedFor(anyUrl()));
	}

	/**
	 * A check does not compare the parameter while the rule is missing, so the
	 * rule's own line has to say that GitHub dropped it. The other lines stay
	 * FIXED.
	 */
	@Test
	void aParameterDroppedWithItsRuleFailsTheLineOfTheRule() {
		stubFor(
				put(urlEqualTo("/repos/owner/repo/rulesets/1")).willReturn(
						okJson(
								"""
										{"id": 1, "name": "rs", "target": "branch", "enforcement": "active",
										 "rules": [{"type": "update"}, {"type": "deletion"}]}
										"""
						)
				)
		);
		var group = group(
				Desired.ruleset()
						.withDeletion(true)
						.withUpdate(true)
						.withUpdateAllowsFetchAndMerge(true),
				matchingResponse("rs")
		);

		var outcome = DriftFixer.applyFixes(Map.of(group, group.detect()));

		assertThat(outcome.fixed()).extracting(DriftItem::path)
				.containsExactly("rulesets.rs.deletion");
		assertThat(outcome.unfixed()).singleElement().satisfies(u -> {
			assertThat(u.item().path()).isEqualTo("rulesets.rs.update");
			assertThat(u.outcome()).isEqualTo(CheckResult.Outcome.FAILED);
			assertThat(u.reason()).isEqualTo(
					"GitHub accepted the change but did not apply it: rs.update_allows_fetch_and_merge: want=true got=false"
			);
		});
	}

	/** What was in line has no line of its own, so all of them say so. */
	@Test
	void aFieldTheWriteChangedFailsEveryLineOfTheRuleset() {
		stubFor(
				put(urlEqualTo("/repos/owner/repo/rulesets/1")).willReturn(
						okJson(
								"""
										{"id": 1, "name": "rs", "target": "branch", "enforcement": "disabled",
										 "rules": [{"type": "deletion"}]}
										"""
						)
				)
		);
		var group = group(
				Desired.ruleset().withDeletion(true),
				matchingResponse("rs")
		);

		var outcome = DriftFixer.applyFixes(Map.of(group, group.detect()));

		assertThat(outcome.fixed()).isEmpty();
		assertThat(outcome.unfixed()).singleElement().satisfies(u -> {
			assertThat(u.item().path()).isEqualTo("rulesets.rs.deletion");
			assertThat(u.reason())
					.endsWith("rs.enforcement: want=active got=disabled");
		});
	}

	/**
	 * The PUT leaves out a list drifty cannot write, so whatever the answer
	 * shows of it is not a change GitHub dropped. The list has its own line.
	 */
	@Test
	void aBypassListTheUpdateLeftOutDoesNotFailTheOtherFields() {
		stubFor(
				put(urlEqualTo("/repos/owner/repo/rulesets/1")).willReturn(
						PatchResponse
								.applying("{\"id\": 1, \"bypass_actors\": []}")
				)
		);
		var enterpriseOwner = new RulesetDetailsResponse.BypassActor(
				null,
				"EnterpriseOwner",
				RulesetDetailsResponse.BypassActor.BypassMode.ALWAYS
		);
		var wanted = Desired.ruleset()
				.withDeletion(true)
				.withBypassActors(
						List.of(
								Desired.bypassActor(
										5L,
										Drifty.ActorType.TEAM,
										Drifty.BypassMode.ALWAYS
								)
						)
				);

		for (var got : List.of(
				responseWith("rs", List.of(enterpriseOwner), List.of()),
				responseWith("rs", null, List.of())
		)) {
			var group = group(wanted, got);

			var outcome = DriftFixer.applyFixes(Map.of(group, group.detect()));

			assertThat(outcome.fixed()).extracting(DriftItem::path)
					.containsExactly("rulesets.rs.deletion");
			assertThat(outcome.unfixed()).singleElement()
					.extracting(u -> u.item().path())
					.isEqualTo("rulesets.rs.bypass_actors");
		}
	}

}
