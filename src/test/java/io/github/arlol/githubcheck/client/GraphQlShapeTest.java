package io.github.arlol.githubcheck.client;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Locale;
import java.util.TreeSet;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;

import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.GraphQlStub;

/**
 * What GraphQL answers, rewritten as the REST shape the response records
 * already parse.
 * <p>
 * The account this was developed against exercises four of the twenty rule
 * types, one target and no bypass actor at all, so a live run agreeing with the
 * REST route is necessary and nowhere near sufficient. These are the rest of
 * them: each case is a GraphQL rule and the field it has to land in, and a
 * spelling guessed wrong here is a wrong answer rather than an error.
 */
class GraphQlShapeTest {

	private static final ObjectMapper MAPPER = new ObjectMapper()
			.setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
			.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
			.configure(
					DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
					true
			);

	// ─── Rulesets
	// ──────────────────────────────────────────────────────────

	@Test
	void aRulesetKeepsItsIdentityAndItsRefConditions() {
		RulesetDetailsResponse ruleset = ruleset("""
				"databaseId": 42, "name": "main-rules",
				"target": "BRANCH", "enforcement": "EVALUATE",
				"source": {"__typename": "Repository"},
				"conditions": {"refName": {
				  "include": ["refs/heads/main"], "exclude": ["refs/heads/wip"]
				}},
				"bypassActors": {"nodes": []},
				"rules": {"nodes": []}
				""");

		assertThat(ruleset.id()).isEqualTo(42);
		assertThat(ruleset.name()).isEqualTo("main-rules");
		assertThat(ruleset.target()).isEqualTo(RulesetTarget.BRANCH);
		assertThat(ruleset.enforcement())
				.isEqualTo(RulesetEnforcement.EVALUATE);
		assertThat(ruleset.sourceType())
				.isEqualTo(RulesetSourceType.REPOSITORY);
		assertThat(ruleset.conditions().refName().include())
				.containsExactly("refs/heads/main");
		assertThat(ruleset.conditions().refName().exclude())
				.containsExactly("refs/heads/wip");
	}

	/**
	 * An organization's ruleset reaches a repository's listing and is not the
	 * repository's to reconcile — {@code RepositoryChecker} drops it by this
	 * field, so assuming {@code Repository} would produce a fix that always
	 * fails.
	 */
	@ParameterizedTest
	@CsvSource({ "Repository,REPOSITORY", "Organization,ORGANIZATION" })
	void aRulesetSaysWhereItCameFrom(String typename, String expected) {
		RulesetDetailsResponse ruleset = ruleset("""
				"databaseId": 1, "name": "r", "target": "BRANCH",
				"enforcement": "ACTIVE",
				"source": {"__typename": "%s"},
				"bypassActors": {"nodes": []}, "rules": {"nodes": []}
				""".formatted(typename));

		assertThat(ruleset.sourceType())
				.isEqualTo(RulesetSourceType.valueOf(expected));
	}

	@ParameterizedTest
	@CsvSource(
		{ "CREATION,CREATION", "DELETION,DELETION",
				"REQUIRED_SIGNATURES,REQUIRED_SIGNATURES",
				"REQUIRED_LINEAR_HISTORY,REQUIRED_LINEAR_HISTORY",
				"NON_FAST_FORWARD,NON_FAST_FORWARD",
				"LICENSE_COMPLIANCE_SCANNING,LICENSE_COMPLIANCE_SCANNING" }
	)
	void aRuleWithNoParametersIsItsTypeAlone(String type, String expected) {
		assertThat(rules("""
				{"type": "%s", "parameters": null}
				""".formatted(type))).extracting(Rule::type)
				.containsExactly(RulesetRuleType.valueOf(expected));
	}

	@Test
	void theReviewRulesKeepTheirParameters() {
		var rules = rules(
				"""
						{"type": "CODE_QUALITY", "parameters": {
						  "__typename": "CodeQualityParameters", "severity": "WARNINGS"}},
						{"type": "CODE_COVERAGE", "parameters": {
						  "__typename": "CodeCoverageParameters",
						  "maxCoverageDrop": 2.5, "minimumCoverage": 80.0}},
						{"type": "COPILOT_CODE_REVIEW", "parameters": {
						  "__typename": "CopilotCodeReviewParameters",
						  "reviewOnPush": true, "reviewDraftPullRequests": false}}
						"""
		);

		assertThat(rules).containsExactly(
				new Rule.CodeQuality(
						new Rule.CodeQuality.Parameters(
								Rule.CodeQuality.Severity.WARNINGS
						)
				),
				new Rule.CodeCoverage(
						new Rule.CodeCoverage.Parameters(2.5, 80.0)
				),
				new Rule.CopilotCodeReview(
						new Rule.CopilotCodeReview.Parameters(true, false)
				)
		);
	}

	@Test
	void aPullRequestRuleKeepsEveryReviewSetting() {
		Rule.PullRequest.Parameters p = (Rule.PullRequest.Parameters) ((Rule.PullRequest) rules(
				"""
						{"type": "PULL_REQUEST", "parameters": {
						  "__typename": "PullRequestParameters",
						  "requiredApprovingReviewCount": 2,
						  "dismissStaleReviewsOnPush": true,
						  "requireCodeOwnerReview": true,
						  "requireLastPushApproval": true,
						  "requiredReviewThreadResolution": true,
						  "allowedMergeMethods": ["SQUASH", "REBASE"]
						}}
						"""
		).getFirst()).parameters();

		assertThat(p.requiredApprovingReviewCount()).isEqualTo(2);
		assertThat(p.dismissStaleReviewsOnPush()).isTrue();
		assertThat(p.requireCodeOwnerReview()).isTrue();
		assertThat(p.requireLastPushApproval()).isTrue();
		assertThat(p.requiredReviewThreadResolution()).isTrue();
		assertThat(p.allowedMergeMethods()).containsExactly("squash", "rebase");
	}

	/**
	 * A ruleset's status checks name their app as {@code integrationId} where a
	 * branch protection rule's use {@code app { databaseId }}.
	 */
	@Test
	void aStatusCheckRuleNamesItsAppByIntegrationId() {
		Rule.RequiredStatusChecks.Parameters p = ((Rule.RequiredStatusChecks) rules(
				"""
						{"type": "REQUIRED_STATUS_CHECKS", "parameters": {
						  "__typename": "RequiredStatusChecksParameters",
						  "strictRequiredStatusChecksPolicy": true,
						  "requiredStatusChecks": [
						    {"context": "build", "integrationId": 15368}
						  ]
						}}
						"""
		).getFirst()).parameters();

		assertThat(p.strictRequiredStatusChecksPolicy()).isTrue();
		assertThat(p.requiredStatusChecks()).singleElement()
				.satisfies(check -> {
					assertThat(check.context()).isEqualTo("build");
					assertThat(check.integrationId()).isEqualTo(15368);
				});
	}

	@Test
	void anUpdateRuleKeepsWhetherItAllowsFetchAndMerge() {
		assertThat(((Rule.Update) rules("""
				{"type": "UPDATE", "parameters": {
				  "__typename": "UpdateParameters",
				  "updateAllowsFetchAndMerge": true
				}}
				""").getFirst()).parameters().updateAllowsFetchAndMerge())
				.isTrue();
	}

	@ParameterizedTest
	@CsvSource(
		{ "COMMIT_MESSAGE_PATTERN,CommitMessagePatternParameters",
				"COMMIT_AUTHOR_EMAIL_PATTERN,CommitAuthorEmailPatternParameters",
				"COMMITTER_EMAIL_PATTERN,CommitterEmailPatternParameters",
				"BRANCH_NAME_PATTERN,BranchNamePatternParameters",
				"TAG_NAME_PATTERN,TagNamePatternParameters" }
	)
	void everyPatternRuleKeepsItsOperatorInTheWireSpelling(
			String type,
			String typename
	) {
		Rule rule = rules("""
				{"type": "%s", "parameters": {
				  "__typename": "%s",
				  "name": "no fixups", "negate": true,
				  "operator": "STARTS_WITH", "pattern": "fixup!"
				}}
				""".formatted(type, typename)).getFirst();

		Rule.PatternParameters p = switch (rule) {
		case Rule.CommitMessagePattern r -> r.parameters();
		case Rule.CommitAuthorEmailPattern r -> r.parameters();
		case Rule.CommitterEmailPattern r -> r.parameters();
		case Rule.BranchNamePattern r -> r.parameters();
		case Rule.TagNamePattern r -> r.parameters();
		default -> throw new AssertionError("not a pattern rule: " + rule);
		};
		assertThat(p.name()).isEqualTo("no fixups");
		assertThat(p.negate()).isTrue();
		assertThat(p.operator()).isEqualTo(RulePatternOperator.STARTS_WITH);
		assertThat(p.pattern()).isEqualTo("fixup!");
	}

	/** GraphQL spells two of these {@code ...Minutes} and REST does not. */
	@Test
	void aMergeQueueRuleKeepsBothOfItsMinuteFields() {
		Rule.MergeQueue.Parameters p = ((Rule.MergeQueue) rules("""
				{"type": "MERGE_QUEUE", "parameters": {
				  "__typename": "MergeQueueParameters",
				  "checkResponseTimeoutMinutes": 60,
				  "groupingStrategy": "ALLGREEN",
				  "maxEntriesToBuild": 5, "maxEntriesToMerge": 5,
				  "mergeMethod": "SQUASH",
				  "minEntriesToMerge": 1,
				  "minEntriesToMergeWaitMinutes": 5
				}}
				""").getFirst()).parameters();

		assertThat(p.checkResponseTimeoutMinutes()).isEqualTo(60);
		assertThat(p.minEntriesToMergeWaitMinutes()).isEqualTo(5);
		assertThat(p.groupingStrategy()).isEqualTo("ALLGREEN");
		assertThat(p.mergeMethod()).isEqualTo("SQUASH");
		assertThat(p.maxEntriesToBuild()).isEqualTo(5);
		assertThat(p.maxEntriesToMerge()).isEqualTo(5);
		assertThat(p.minEntriesToMerge()).isEqualTo(1);
	}

	/** By REST's name for the parameter. */
	private static final Map<String, Enum<?>[]> SCHEMA_ENUMS = Map.of(
			"allowed_merge_methods",
			Drifty.MergeMethod.values(),
			"grouping_strategy",
			Drifty.MergeQueueGroupingStrategy.values(),
			"merge_method",
			Drifty.MergeQueueMergeMethod.values(),
			"severity",
			Drifty.CodeQualitySeverity.values(),
			"operator",
			Drifty.PatternOperator.values(),
			"alerts_threshold",
			Drifty.AlertsThreshold.values(),
			"security_alerts_threshold",
			Drifty.SecurityAlertsThreshold.values()
	);

	/** Actors, which {@code getRuleset} reads over REST. */
	private static final Set<String> READ_OVER_REST = Set
			.of("dismissal_restriction", "required_reviewers");

	/**
	 * Every enum REST describes among the rules' parameters: one in another
	 * spelling than the schema's is drift on every run, and an export with it
	 * does not load.
	 */
	@Test
	void everyEnumParameterComesInTheSchemasSpelling() {
		var seen = new TreeSet<String>();
		ApiContract.bundled()
				.schema(
						"GET /repos/{owner}/{repo}/rulesets/{ruleset_id}",
						"response"
				)
				.properties()
				.get("rules")
				.items()
				.oneOf()
				.forEach((type, rule) -> {
					var parameters = rule.properties().get("parameters");
					if (parameters != null) {
						assertEnums(type, "%s", "%s", parameters, seen);
					}
				});
		assertThat(seen).isEqualTo(SCHEMA_ENUMS.keySet());
	}

	/**
	 * @param graphQl the JSON around {@code node} in GraphQL's spelling, with
	 *                {@code %s} in its place
	 * @param rest    the same in REST's
	 */
	private static void assertEnums(
			String type,
			String graphQl,
			String rest,
			ApiContract.SchemaNode node,
			Set<String> seen
	) {
		node.properties().forEach((name, field) -> {
			if (READ_OVER_REST.contains(name)) {
				return;
			}
			var value = field.items() == null ? field : field.items();
			String list = field.items() == null ? "%s" : "[%s]";
			String inGraphQl = graphQl.formatted(
					"{" + quoted(camelCase(name)) + ": " + list + "}"
			);
			String inRest = rest
					.formatted("{" + quoted(name) + ": " + list + "}");
			assertEnums(type, inGraphQl, inRest, value, seen);
			if (value.enumValues().isEmpty()) {
				return;
			}
			seen.add(name);
			assertThat(SCHEMA_ENUMS.get(name)).as(name)
					.extracting(Object::toString)
					.containsExactlyInAnyOrderElementsOf(value.enumValues());
			for (String literal : value.enumValues()) {
				assertThat(
						GraphQlShape.ruleset(
								node(
										"""
												{"databaseId": 1, "name": "r", "enforcement": "ACTIVE",
												 "rules": {"nodes": [{"type": "%s", "parameters": %s}]}}
												"""
												.formatted(
														type.toUpperCase(
																Locale.ROOT
														),
														inGraphQl.formatted(
																quoted(
																		literal.toUpperCase(
																				Locale.ROOT
																		)
																)
														)
												)
								)
						).path("rules").path(0).path("parameters")
				).isEqualTo(node(inRest.formatted(quoted(literal))));
			}
		});
	}

	private static String quoted(String text) {
		return "\"" + text + "\"";
	}

	private static String camelCase(String name) {
		return Pattern.compile("_(.)")
				.matcher(name)
				.replaceAll(it -> it.group(1).toUpperCase(Locale.ROOT));
	}

	@Test
	void theRemainingParameterisedRulesKeepTheirValues() {
		assertThat(((Rule.RequiredDeployments) rules("""
				{"type": "REQUIRED_DEPLOYMENTS", "parameters": {
				  "__typename": "RequiredDeploymentsParameters",
				  "requiredDeploymentEnvironments": ["prod"]
				}}
				""").getFirst()).parameters().requiredDeploymentEnvironments())
				.containsExactly("prod");

		assertThat(((Rule.CodeScanning) rules("""
				{"type": "CODE_SCANNING", "parameters": {
				  "__typename": "CodeScanningParameters",
				  "codeScanningTools": [{"tool": "CodeQL",
				    "alertsThreshold": "ERRORS",
				    "securityAlertsThreshold": "HIGH_OR_HIGHER"}]
				}}
				""").getFirst()).parameters().codeScanningTools())
				.singleElement()
				.isEqualTo(
						new Rule.CodeScanningTool(
								"CodeQL",
								Rule.AlertsThreshold.ERRORS,
								Rule.SecurityAlertsThreshold.HIGH_OR_HIGHER
						)
				);

		assertThat(((Rule.Workflows) rules("""
				{"type": "WORKFLOWS", "parameters": {
				  "__typename": "WorkflowsParameters",
				  "doNotEnforceOnCreate": false,
				  "workflows": [{"path": ".github/workflows/ci.yaml",
				    "ref": "refs/heads/main", "repositoryId": 7,
				    "sha": null}]
				}}
				""").getFirst()).parameters().workflows()).singleElement()
				.satisfies(w -> {
					assertThat(w.path()).isEqualTo(".github/workflows/ci.yaml");
					assertThat(w.repositoryId()).isEqualTo(7);
					assertThat(w.ref()).isEqualTo("refs/heads/main");
				});

		assertThat(((Rule.FilePathRestriction) rules("""
				{"type": "FILE_PATH_RESTRICTION", "parameters": {
				  "__typename": "FilePathRestrictionParameters",
				  "restrictedFilePaths": ["secrets/**"]
				}}
				""").getFirst()).parameters().restrictedFilePaths())
				.containsExactly("secrets/**");

		assertThat(((Rule.MaxFilePathLength) rules("""
				{"type": "MAX_FILE_PATH_LENGTH", "parameters": {
				  "__typename": "MaxFilePathLengthParameters",
				  "maxFilePathLength": 255
				}}
				""").getFirst()).parameters().maxFilePathLength())
				.isEqualTo(255);

		assertThat(((Rule.FileExtensionRestriction) rules("""
				{"type": "FILE_EXTENSION_RESTRICTION", "parameters": {
				  "__typename": "FileExtensionRestrictionParameters",
				  "restrictedFileExtensions": [".exe"]
				}}
				""").getFirst()).parameters().restrictedFileExtensions())
				.containsExactly(".exe");

		assertThat(((Rule.MaxFileSize) rules("""
				{"type": "MAX_FILE_SIZE", "parameters": {
				  "__typename": "MaxFileSizeParameters",
				  "maxFileSize": 100
				}}
				""").getFirst()).parameters().maxFileSize()).isEqualTo(100);
	}

	/**
	 * A token that cannot edit the ruleset is answered one null per actor, seen
	 * on public repositories 2026-12-25; REST leaves the list out. An empty
	 * list is only what GitHub says is one.
	 */
	@Test
	void aWithheldBypassListIsNotAnEmptyOne() {
		String ruleset = """
				"databaseId": 1, "name": "r", "target": "BRANCH",
				"enforcement": "ACTIVE",
				"source": {"__typename": "Repository"},
				"rules": {"nodes": []},
				"bypassActors": %s
				""";

		assertThat(ruleset(ruleset.formatted("{\"nodes\": []}")).bypassActors())
				.isEmpty();
		assertThat(
				ruleset(ruleset.formatted("{\"nodes\": [null]}")).bypassActors()
		).isNull();
		assertThat(ruleset(ruleset.formatted("null")).bypassActors()).isNull();
	}

	/**
	 * An actor GitHub answers is not a withheld one, whatever kind it is of.
	 * REST's description has none of these.
	 */
	@ParameterizedTest
	@CsvSource(
			delimiter = '|',
			quoteCharacter = '`',
			nullValues = "null",
			textBlock = """
					"enterpriseOwner": true                                  | EnterpriseOwner | null
					"enterpriseRole": true, "enterpriseRoleDatabaseId": "42" | EnterpriseRole  | 42
					"actor": {"__typename": "EnterpriseTeam"}                | EnterpriseTeam  | null
					"actor": null                                            | null            | null
					"""
	)
	void anActorOfAnUnknownKindIsAnsweredAsOne(
			String node,
			String type,
			Long id
	) {
		assertThat(ruleset("""
				"databaseId": 1, "name": "r", "target": "BRANCH",
				"enforcement": "ACTIVE",
				"source": {"__typename": "Repository"},
				"rules": {"nodes": []},
				"bypassActors": {"nodes": [{"bypassMode": "ALWAYS",
				  "organizationAdmin": false, "deployKey": false,
				  "repositoryRoleDatabaseId": null, %s}]}
				""".formatted(node)).bypassActors()).containsExactly(
				new RulesetDetailsResponse.BypassActor(
						id,
						type,
						RulesetDetailsResponse.BypassActor.BypassMode.ALWAYS
				)
		);
	}

	/**
	 * Every text a person chooses, field by field: one written in capitals
	 * looks exactly like an enum value and is not one. Each row is a rule's
	 * parameters with {@code NAME_1} where the text goes.
	 */
	@ParameterizedTest
	@CsvSource(
			delimiter = '|',
			quoteCharacter = '`',
			textBlock = """
					REQUIRED_STATUS_CHECKS     | "strictRequiredStatusChecksPolicy": true, "requiredStatusChecks": [{"context": "NAME_1", "integrationId": null}]
					REQUIRED_DEPLOYMENTS       | "requiredDeploymentEnvironments": ["prod", "NAME_1"]
					CODE_SCANNING              | "codeScanningTools": [{"tool": "NAME_1", "alertsThreshold": "ALL", "securityAlertsThreshold": "ALL"}]
					COMMIT_MESSAGE_PATTERN     | "name": "NAME_1", "operator": "REGEX", "pattern": "x"
					COMMIT_MESSAGE_PATTERN     | "name": "x", "operator": "REGEX", "pattern": "NAME_1"
					COMMIT_AUTHOR_EMAIL_PATTERN | "name": "x", "operator": "REGEX", "pattern": "NAME_1"
					COMMITTER_EMAIL_PATTERN    | "name": "x", "operator": "REGEX", "pattern": "NAME_1"
					BRANCH_NAME_PATTERN        | "name": "x", "operator": "REGEX", "pattern": "NAME_1"
					TAG_NAME_PATTERN           | "name": "x", "operator": "REGEX", "pattern": "NAME_1"
					WORKFLOWS                  | "workflows": [{"path": "NAME_1", "ref": "main", "repositoryId": 7, "sha": null}]
					WORKFLOWS                  | "workflows": [{"path": "ci.yaml", "ref": "NAME_1", "repositoryId": 7, "sha": null}]
					WORKFLOWS                  | "workflows": [{"path": "ci.yaml", "ref": "main", "repositoryId": 7, "sha": "NAME_1"}]
					FILE_PATH_RESTRICTION      | "restrictedFilePaths": ["NAME_1"], "ignoredFilePaths": []
					FILE_PATH_RESTRICTION      | "restrictedFilePaths": ["x"], "ignoredFilePaths": ["NAME_1"]
					FILE_EXTENSION_RESTRICTION | "restrictedFileExtensions": ["NAME_1"]
					MAX_FILE_SIZE              | "maxFileSize": 1, "ignoredFilePaths": ["NAME_1"]
					"""
	)
	void aRuleKeepsTheSpellingOfANameInCapitals(
			String type,
			String parameters
	) {
		JsonNode rule = node(
				"{\"type\": \"%s\", \"parameters\": {%s}}"
						.formatted(type, parameters)
		);

		JsonNode rewritten = MAPPER.valueToTree(rules(rule.toString()));

		assertThat(rewritten.toString()).contains("\"NAME_1\"");
	}

	/** A field drifty learns to read later is free text until it is listed. */
	@Test
	void anUnknownParameterIsTakenAsItIs() {
		JsonNode parameters = GraphQlShape.ruleset(node("""
				{"databaseId": 1, "name": "r", "enforcement": "ACTIVE",
				 "rules": {"nodes": [{"type": "NEW_RULE", "parameters": {
				  "someNewField": "PROD", "someNewList": [{"label": "CI"}]}}]}}
				""")).path("rules").path(0).path("parameters");

		assertThat(parameters).isEqualTo(node("""
				{"some_new_field": "PROD", "some_new_list": [{"label": "CI"}]}
				"""));
	}

	@Test
	void aRulesetKeepsTheSpellingOfItsNameAndRefs() {
		RulesetDetailsResponse ruleset = ruleset("""
				"databaseId": 1, "name": "MAIN", "target": "BRANCH",
				"enforcement": "ACTIVE",
				"source": {"__typename": "Repository"},
				"conditions": {"refName": {
				  "include": ["PROD", "~DEFAULT_BRANCH"], "exclude": ["WIP"]
				}},
				"bypassActors": {"nodes": []}, "rules": {"nodes": []}
				""");

		assertThat(ruleset.name()).isEqualTo("MAIN");
		assertThat(ruleset.conditions().refName().include())
				.containsExactly("PROD", "~DEFAULT_BRANCH");
		assertThat(ruleset.conditions().refName().exclude())
				.containsExactly("WIP");
	}

	@Test
	void aBranchProtectionKeepsTheSpellingOfEveryName() {
		GraphQlRepositoryResponse answer = GraphQlQuery.read(
				node(
						GraphQlStub.withRuleFlags(
								"""
										{"data": {
										  "co": {"collaborators": {"edges": [
										    {"permission": "ADMIN", "node": {"login": "ALICE"}}]}},
										  "bp": {"branchProtectionRules": {"nodes": [{
										    "pattern": "PROD",
										    "matchingRefs": {"nodes": [{"name": "PROD"}]},
										    "requiresStatusChecks": true,
										    "requiredStatusChecks": [{"context": "CI", "app": null}],
										    "restrictsPushes": true,
										    "pushAllowances": {"nodes": [
										      {"actor": {"__typename": "User", "login": "ALICE"}},
										      {"actor": {"__typename": "Team", "slug": "OPS"}},
										      {"actor": {"__typename": "App", "slug": "BOT"}}]}
										  }]}}
										}}
										"""
						)
				),
				Set.of(),
				Map.of()
		);

		assertThat(answer.collaborators())
				.extracting(CollaboratorResponse::login)
				.containsExactly("ALICE");
		assertThat(answer.branchProtections()).containsOnlyKeys("PROD");
		BranchProtectionResponse protection = answer.branchProtections()
				.get("PROD");
		assertThat(protection.requiredStatusChecks().checks()).extracting(
				BranchProtectionResponse.RequiredStatusChecks.StatusCheck::context
		).containsExactly("CI");
		assertThat(protection.restrictions().users())
				.extracting(BranchProtectionResponse.User::login)
				.containsExactly("ALICE");
		assertThat(protection.restrictions().teams())
				.extracting(BranchProtectionResponse.Restrictions.Team::slug)
				.containsExactly("OPS");
		assertThat(protection.restrictions().apps())
				.extracting(BranchProtectionResponse.Restrictions.App::slug)
				.containsExactly("BOT");
	}

	/**
	 * REST names a bypass actor with an {@code actor_type} string and an id;
	 * GraphQL uses a union for three of the six and a boolean for the others.
	 */
	@Test
	void everyShapeOfBypassActorKeepsItsTypeAndId() {
		List<RulesetDetailsResponse.BypassActor> actors = ruleset("""
				"databaseId": 1, "name": "r", "target": "BRANCH",
				"enforcement": "ACTIVE",
				"source": {"__typename": "Repository"},
				"rules": {"nodes": []},
				"bypassActors": {"nodes": [
				  {"bypassMode": "ALWAYS", "organizationAdmin": true,
				   "deployKey": false, "repositoryRoleDatabaseId": null,
				   "actor": null},
				  {"bypassMode": "PULL_REQUEST", "organizationAdmin": false,
				   "deployKey": false, "repositoryRoleDatabaseId": 5,
				   "actor": null},
				  {"bypassMode": "ALWAYS", "organizationAdmin": false,
				   "deployKey": false, "repositoryRoleDatabaseId": null,
				   "actor": {"__typename": "Team", "databaseId": 11}},
				  {"bypassMode": "ALWAYS", "organizationAdmin": false,
				   "deployKey": false, "repositoryRoleDatabaseId": null,
				   "actor": {"__typename": "App", "databaseId": 22}},
				  {"bypassMode": "EXEMPT", "organizationAdmin": false,
				   "deployKey": false, "repositoryRoleDatabaseId": null,
				   "actor": {"__typename": "User", "databaseId": 33}},
				  {"bypassMode": "ALWAYS", "organizationAdmin": false,
				   "deployKey": true, "repositoryRoleDatabaseId": null,
				   "actor": null}
				]}
				""").bypassActors();

		assertThat(actors)
				.extracting(
						RulesetDetailsResponse.BypassActor::actorType,
						RulesetDetailsResponse.BypassActor::actorId,
						RulesetDetailsResponse.BypassActor::bypassMode
				)
				.containsExactly(
						org.assertj.core.groups.Tuple.tuple(
								"OrganizationAdmin",
								null,
								RulesetDetailsResponse.BypassActor.BypassMode.ALWAYS
						),
						org.assertj.core.groups.Tuple.tuple(
								"RepositoryRole",
								5L,
								RulesetDetailsResponse.BypassActor.BypassMode.PULL_REQUEST
						),
						org.assertj.core.groups.Tuple.tuple(
								"Team",
								11L,
								RulesetDetailsResponse.BypassActor.BypassMode.ALWAYS
						),
						org.assertj.core.groups.Tuple.tuple(
								"Integration",
								22L,
								RulesetDetailsResponse.BypassActor.BypassMode.ALWAYS
						),
						org.assertj.core.groups.Tuple.tuple(
								"User",
								33L,
								RulesetDetailsResponse.BypassActor.BypassMode.EXEMPT
						),
						org.assertj.core.groups.Tuple.tuple(
								"DeployKey",
								null,
								RulesetDetailsResponse.BypassActor.BypassMode.ALWAYS
						)
				);
	}

	// ─── Branch protection
	// ─────────────────────────────────────────────────

	/**
	 * GitHub omits a section rather than returning it disabled, and
	 * {@code ActualTypes} reads the omission as false — so a setting that is
	 * off has to produce no section at all.
	 */
	@Test
	void everyToggleBecomesItsOwnEnabledSection() {
		BranchProtectionResponse on = protection(
				"""
						"isAdminEnforced": true, "requiresLinearHistory": true,
						"allowsForcePushes": true, "allowsDeletions": true,
						"blocksCreations": true, "requiresConversationResolution": true,
						"requiresCommitSignatures": true, "lockBranch": true,
						"lockAllowsFetchAndMerge": true,
						"requiresStatusChecks": false, "requiresApprovingReviews": false,
						"restrictsPushes": false
						"""
		);

		assertThat(on.enforceAdmins().enabled()).isTrue();
		assertThat(on.requiredLinearHistory().enabled()).isTrue();
		assertThat(on.allowForcePushes().enabled()).isTrue();
		assertThat(on.allowDeletions().enabled()).isTrue();
		assertThat(on.blockCreations().enabled()).isTrue();
		assertThat(on.requiredConversationResolution().enabled()).isTrue();
		assertThat(on.requiredSignatures().enabled()).isTrue();
		assertThat(on.lockBranch().enabled()).isTrue();
		// lockAllowsFetchAndMerge is REST's allow_fork_syncing.
		assertThat(on.allowForkSyncing().enabled()).isTrue();

		BranchProtectionResponse off = protection(
				"""
						"isAdminEnforced": false, "requiresLinearHistory": false,
						"allowsForcePushes": false, "allowsDeletions": false,
						"blocksCreations": false, "requiresConversationResolution": false,
						"requiresCommitSignatures": false, "lockBranch": false,
						"lockAllowsFetchAndMerge": false,
						"requiresStatusChecks": false, "requiresApprovingReviews": false,
						"restrictsPushes": false
						"""
		);

		assertThat(off.enforceAdmins()).isNull();
		assertThat(off.lockBranch()).isNull();
		assertThat(off.allowForkSyncing()).isNull();
		assertThat(off.requiredStatusChecks()).isNull();
		assertThat(off.requiredPullRequestReviews()).isNull();
		assertThat(off.restrictions()).isNull();
	}

	/**
	 * {@code lockAllowsFetchAndMerge} is REST's {@code allow_fork_syncing} and
	 * sits next to {@code lockBranch}, which is the one it would be confused
	 * with. They are set apart here so that confusing them fails.
	 */
	@Test
	void forkSyncingComesFromLockAllowsFetchAndMergeNotLockBranch() {
		BranchProtectionResponse syncing = protection(
				"""
						"lockBranch": false, "lockAllowsFetchAndMerge": true,
						"requiresStatusChecks": false, "requiresApprovingReviews": false,
						"restrictsPushes": false
						"""
		);

		assertThat(syncing.allowForkSyncing().enabled()).isTrue();
		assertThat(syncing.lockBranch()).isNull();

		BranchProtectionResponse locked = protection(
				"""
						"lockBranch": true, "lockAllowsFetchAndMerge": false,
						"requiresStatusChecks": false, "requiresApprovingReviews": false,
						"restrictsPushes": false
						"""
		);

		assertThat(locked.lockBranch().enabled()).isTrue();
		assertThat(locked.allowForkSyncing()).isNull();
	}

	/**
	 * A branch protection rule names its app as {@code app { databaseId }},
	 * where the ruleset rule of the same name uses {@code integrationId}.
	 */
	@Test
	void statusChecksNameTheirAppByDatabaseId() {
		BranchProtectionResponse.RequiredStatusChecks checks = protection(
				"""
						"requiresStatusChecks": true, "requiresStrictStatusChecks": true,
						"requiredStatusChecks": [
						  {"context": "build", "app": {"databaseId": 15368}},
						  {"context": "manual", "app": null}
						],
						"requiresApprovingReviews": false, "restrictsPushes": false
						"""
		).requiredStatusChecks();

		assertThat(checks.strict()).isTrue();
		assertThat(checks.checks()).extracting(
				BranchProtectionResponse.RequiredStatusChecks.StatusCheck::context,
				BranchProtectionResponse.RequiredStatusChecks.StatusCheck::appId
		)
				.containsExactly(
						org.assertj.core.groups.Tuple.tuple("build", 15368),
						org.assertj.core.groups.Tuple.tuple("manual", null)
				);
	}

	@Test
	void reviewSettingsAndTheirActorListsSurvive() {
		BranchProtectionResponse.RequiredPullRequestReviews reviews = protection(
				"""
						"requiresStatusChecks": false, "restrictsPushes": false,
						"requiresApprovingReviews": true,
						"requiredApprovingReviewCount": 2,
						"dismissesStaleReviews": true,
						"requiresCodeOwnerReviews": true,
						"requireLastPushApproval": true,
						"restrictsReviewDismissals": true,
						"reviewDismissalAllowances": {"nodes": [
						  {"actor": {"__typename": "User", "login": "alice"}}
						]},
						"bypassPullRequestAllowances": {"nodes": [
						  {"actor": {"__typename": "Team", "slug": "platform"}},
						  {"actor": {"__typename": "App", "slug": "dependabot"}}
						]}
						"""
		).requiredPullRequestReviews();

		assertThat(reviews.requiredApprovingReviewCount()).isEqualTo(2);
		assertThat(reviews.dismissStaleReviews()).isTrue();
		assertThat(reviews.requireCodeOwnerReviews()).isTrue();
		assertThat(reviews.requireLastPushApproval()).isTrue();
		assertThat(reviews.dismissalRestrictions().users())
				.extracting(BranchProtectionResponse.User::login)
				.containsExactly("alice");
		assertThat(reviews.bypassPullRequestAllowances().teams())
				.extracting(BranchProtectionResponse.Restrictions.Team::slug)
				.containsExactly("platform");
		assertThat(reviews.bypassPullRequestAllowances().apps())
				.extracting(BranchProtectionResponse.Restrictions.App::slug)
				.containsExactly("dependabot");
	}

	@Test
	void pushRestrictionsBecomeTheUsersTeamsAndAppsTriple() {
		BranchProtectionResponse.Restrictions restrictions = protection(
				"""
						"requiresStatusChecks": false, "requiresApprovingReviews": false,
						"restrictsPushes": true,
						"pushAllowances": {"nodes": [
						  {"actor": {"__typename": "User", "login": "alice"}},
						  {"actor": {"__typename": "Team", "slug": "platform"}},
						  {"actor": {"__typename": "App", "slug": "dependabot"}},
						  {"actor": {"__typename": "Mannequin"}}
						]}
						"""
		).restrictions();

		assertThat(restrictions.users())
				.extracting(BranchProtectionResponse.User::login)
				.containsExactly("alice", null);
		assertThat(restrictions.teams())
				.extracting(BranchProtectionResponse.Restrictions.Team::slug)
				.containsExactly("platform");
		assertThat(restrictions.apps())
				.extracting(BranchProtectionResponse.Restrictions.App::slug)
				.containsExactly("dependabot");
	}

	// ─── Collaborators
	// ─────────────────────────────────────────────────────

	/**
	 * GraphQL names the level; {@code Permissions.level()} reads the highest
	 * boolean that is on, so only the one named is set.
	 */
	@ParameterizedTest
	@CsvSource(
		{ "ADMIN,admin", "MAINTAIN,maintain", "WRITE,push", "TRIAGE,triage",
				"READ,pull" }
	)
	void everyCollaboratorPermissionBecomesItsLevel(
			String permission,
			String expected
	) {
		CollaboratorResponse collaborator = read(
				GraphQlShape.collaborator(node("""
						{"permission": "%s", "node": {"login": "alice"}}
						""".formatted(permission))),
				CollaboratorResponse.class
		);

		assertThat(collaborator.login()).isEqualTo("alice");
		assertThat(collaborator.permissions().level()).isEqualTo(expected);
	}

	/**
	 * REST has no boolean for either. GitHub's GraphQL schema lists MODERATE
	 * (introspected 2026-12-25), and may list more one day.
	 */
	@ParameterizedTest
	@ValueSource(strings = { "MODERATE", "SOMETHING_NEW" })
	void aLevelWithoutABooleanIsNamedAndNotReadAsPull(String permission) {
		CollaboratorResponse collaborator = read(
				GraphQlShape.collaborator(node("""
						{"permission": "%s", "node": {"login": "alice"}}
						""".formatted(permission))),
				CollaboratorResponse.class
		);

		assertThat(collaborator.permissions()).isNull();
		assertThat(collaborator.roleName())
				.isEqualTo(permission.toLowerCase(Locale.ROOT));
	}

	// ─── Reading the fixtures
	// ──────────────────────────────────────────

	private static RulesetDetailsResponse ruleset(String fields) {
		return read(
				GraphQlShape.ruleset(node("{" + fields + "}")),
				RulesetDetailsResponse.class
		);
	}

	private static List<Rule> rules(String rules) {
		return ruleset("""
				"databaseId": 1, "name": "r", "target": "BRANCH",
				"enforcement": "ACTIVE",
				"source": {"__typename": "Repository"},
				"bypassActors": {"nodes": []},
				"rules": {"nodes": [%s]}
				""".formatted(rules)).rules();
	}

	private static BranchProtectionResponse protection(String fields) {
		return read(
				GraphQlShape
						.branchProtection(
								node(
										GraphQlStub.withRuleFlags(
												"{\"matchingRefs\": {}, "
														+ fields + "}"
										)
								)
						),
				BranchProtectionResponse.class
		);
	}

	private static JsonNode node(String json) {
		try {
			return MAPPER.readTree(json);
		} catch (Exception e) {
			throw new AssertionError(json, e);
		}
	}

	private static <T> T read(JsonNode rewritten, Class<T> type) {
		try {
			return MAPPER.treeToValue(rewritten, type);
		} catch (Exception e) {
			throw new AssertionError(rewritten.toPrettyString(), e);
		}
	}

	/**
	 * Dropping it would turn "only this actor" into "nobody", which a fix
	 * lifts.
	 */
	@Test
	void anActorGitHubDoesNotNameStillCounts() {
		for (String actor : List.of(
				"null",
				"{\"__typename\": \"Mannequin\"}",
				"{\"__typename\": \"User\", \"login\": null}"
		)) {
			String allowances = "{\"nodes\": [{\"actor\": " + actor + "}]}";
			var protection = protection("""
						"requiresStatusChecks": false,
						"restrictsPushes": true,
						"pushAllowances": %1$s,
						"requiresApprovingReviews": true,
						"restrictsReviewDismissals": true,
						"reviewDismissalAllowances": %1$s,
						"bypassPullRequestAllowances": %1$s
					""".formatted(allowances));

			var reviews = protection.requiredPullRequestReviews();
			assertThat(protection.restrictions().users()).hasSize(1);
			assertThat(reviews.dismissalRestrictions().users()).hasSize(1);
			assertThat(reviews.bypassPullRequestAllowances().users())
					.hasSize(1);
		}
	}

}
