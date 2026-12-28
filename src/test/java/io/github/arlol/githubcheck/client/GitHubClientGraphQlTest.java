package io.github.arlol.githubcheck.client;

import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.testsupport.GraphQlStub;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

/**
 * The one query that answers what four REST reads answered — a repository's
 * rulesets and their rules, its branch protections, its direct collaborators
 * and whether vulnerability alerts are on — and names its workflow files.
 * <p>
 * Each of the five is its own aliased {@code repository} selection, so a token
 * that may not read one of them loses that section and keeps the rest — which
 * is the granularity four separate requests had. GitHub nulls the whole
 * {@code repository} object when a field inside it is forbidden.
 */
@ExtendWith(LoopbackWireMock.class)
class GitHubClientGraphQlTest {

	private GitHubClient client;

	@BeforeEach
	void setUp(WireMockRuntimeInfo wm) {
		client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
	}

	@Test
	void readsEverySectionFromOneRequest() {
		stubFor(
				post(urlPathEqualTo("/graphql")).willReturn(
						okJson(
								GraphQlStub.withRuleFlags(
										"""
												{"data": {
												  "rs": {"rulesets": {"nodes": [{
												      "databaseId": 42, "name": "main-rules",
												      "target": "BRANCH", "enforcement": "ACTIVE",
												      "conditions": {"refName": {"include": ["refs/heads/main"], "exclude": []}},
												      "bypassActors": {"nodes": []},
												      "rules": {"nodes": [{"type": "REQUIRED_LINEAR_HISTORY", "parameters": null}]}
												  }]}},
												  "bp": {"branchProtectionRules": {"nodes": [{
												      "pattern": "main",
												      "matchingRefs": {"nodes": [{"name": "main"}]},
												      "isAdminEnforced": true, "requiresLinearHistory": true,
												      "requiresStatusChecks": false, "requiresApprovingReviews": false,
												      "restrictsPushes": false
												  }]}},
												  "co": {"collaborators": {"edges": [
												      {"permission": "WRITE", "node": {"login": "alice"}}
												  ]}},
												  "va": {"hasVulnerabilityAlertsEnabled": true},
												  "wf": {"object": {"entries": [{"name": "main.yaml"}, {"name": "scripts"}]}}
												}}
												"""
								)
						)
				)
		);

		GraphQlRepositoryResponse response = client
				.graphqlRepository("owner", "repo", Set.of());

		assertThat(response.rulesets()).singleElement().satisfies(ruleset -> {
			assertThat(ruleset.id()).isEqualTo(42);
			assertThat(ruleset.target()).isEqualTo(RulesetTarget.BRANCH);
		});
		assertThat(response.branchProtections()).containsOnlyKeys("main");
		assertThat(
				response.branchProtections()
						.get("main")
						.enforceAdmins()
						.enabled()
		).isTrue();
		assertThat(response.collaborators()).singleElement()
				.satisfies(collaborator -> {
					assertThat(collaborator.login()).isEqualTo("alice");
					assertThat(collaborator.permissions().level())
							.isEqualTo("push");
				});
		assertThat(response.vulnerabilityAlerts()).isTrue();
		assertThat(response.workflowFiles())
				.containsExactlyInAnyOrder("main.yaml", "scripts");
		verify(1, postRequestedFor(urlPathEqualTo("/graphql")));
		verify(
				1,
				postRequestedFor(urlPathEqualTo("/graphql")).withRequestBody(
						containing(
								"enterpriseOwner enterpriseRole enterpriseRoleDatabaseId"
						)
				)
		);
	}

	/** GitHub cuts a list at a hundred and says so only when asked. */
	@Test
	void everyListAsksWhetherItWasCutOff() {
		String query = GraphQlQuery.repository("owner", "repo", Set.of());

		assertThat(query.split("first: ", -1)).hasSize(13);
		assertThat(
				query.split(
						"first: 100[^)]*\\) \\{\\s+pageInfo \\{ hasNextPage \\}",
						-1
				)
		).hasSize(13);
	}

	/** Unasked, they would be missing from every real answer. */
	@Test
	void theQueryAsksForWhatRestLacksOfAProtection() {
		assertThat(GraphQlQuery.repository("owner", "repo", Set.of())).contains(
				"requiresDeployments",
				"requiredDeploymentEnvironments",
				"bypassForcePushAllowances { totalCount }",
				"mergeQueue { id }",
				"nodes { type }"
		);
	}

	/** By GitHub's table a mutation costs five points, and a query one. */
	@Test
	void aMutationIsPacedAsAWrite(WireMockRuntimeInfo wm) {
		stubFor(
				post(urlPathEqualTo("/graphql")).willReturn(
						okJson(
								"{\"data\": {\"updateRepository\": {\"repository\": {\"issueCreationPolicy\": \"ALL\"}}}}"
						)
				)
		);
		var now = new AtomicLong(1_000_000);
		var slept = new ArrayList<Long>();
		var paced = new GitHubClient(
				wm.getHttpBaseUrl(),
				"test-token",
				1,
				ResponseCache.NONE,
				new RequestPacer(6, Duration.ofMinutes(1), now::get, millis -> {
					slept.add(millis);
					now.addAndGet(millis);
				})
		);

		paced.updateIssueCreationPolicy(
				new RepoRef("owner", "repo"),
				"R_1",
				IssueCreationPolicy.ALL
		);
		paced.graphqlRepository("owner", "repo", Set.of());
		assertThat(slept).isEmpty();

		paced.graphqlRepository("owner", "repo", Set.of());
		assertThat(slept).containsExactly(60_000L);
	}

	@Test
	void aSectionTheTokenMayNotReadFailsOnItsOwn() {
		stubFor(
				post(urlPathEqualTo("/graphql")).willReturn(
						okJson(
								"""
										{
										  "data": {
										    "rs": {"rulesets": {"nodes": []}},
										    "bp": null,
										    "co": {"collaborators": {"edges": []}},
										    "va": {"hasVulnerabilityAlertsEnabled": false}
										  },
										  "errors": [{
										    "type": "FORBIDDEN",
										    "path": ["bp", "branchProtectionRules"],
										    "message": "Resource not accessible by personal access token"
										  }]
										}
										"""
						)
				)
		);

		GraphQlRepositoryResponse response = client
				.graphqlRepository("owner", "repo", Set.of());

		assertThat(response.rulesets()).isEmpty();
		assertThat(response.vulnerabilityAlerts()).isFalse();
		assertThatThrownBy(response::branchProtections)
				.isInstanceOf(GitHubApiException.class)
				.hasMessageContaining("not accessible");
	}

	/**
	 * The protections stay, and so does the null that says there are no
	 * workflow files.
	 */
	@ParameterizedTest
	@ValueSource(strings = { "bx", "mq" })
	void whatRestLacksOfAProtectionFailsOnItsOwn(String alias) {
		stubFor(
				GraphQlStub.answering(
						GraphQlStub.sections(
								null,
								"{\"pattern\": \"main\", \"matchingRefs\": {\"nodes\": []}}",
								null,
								false
						)
								.replace(
										"\"" + alias + "\": {",
										"\"" + alias + "\": null, \"_\": {"
								)
								.replaceFirst(
										"\\{\"data\"",
										"{\"errors\": [{\"type\": \"FORBIDDEN\", \"path\": [\""
												+ alias
												+ "\"], \"message\": \"Not for you\"}], \"data\""
								)
				)
		);

		var response = client.graphqlRepository("owner", "repo", Set.of());

		assertThat(response.branchProtections()).containsOnlyKeys("main");
		assertThat(response.workflowFiles()).isEmpty();
		assertThatThrownBy(
				"bx".equals(alias) ? response::protectionsBeyondRest
						: response::classicMergeQueue
		).isInstanceOf(GitHubApiException.class).hasMessage("Not for you");
	}

	/** Null without an error is GitHub's answer where nothing is there. */
	@Test
	void noWorkflowDirectoryReadsAsNoFiles() {
		stubFor(
				post(urlPathEqualTo("/graphql")).willReturn(
						okJson("{\"data\": {\"wf\": {\"object\": null}}}")
				)
		);

		assertThat(client.getWorkflowFiles("owner", "repo")).isEmpty();
	}

	/** A query cut short nulls what it did not reach and names one alias. */
	@Test
	void noWorkflowDirectoryBesideAnyErrorIsNotAnAnswer() {
		stubFor(post(urlPathEqualTo("/graphql")).willReturn(okJson("""
				{"data": {"rs": null, "wf": {"object": null}},
				 "errors": [{"path": ["rs", "rulesets"],
				   "message": "Resource limits exceeded"}]}
				""")));

		GraphQlRepositoryResponse response = client
				.graphqlRepository("owner", "repo", Set.of());

		assertThatThrownBy(response::workflowFiles)
				.isInstanceOf(GitHubApiException.class)
				.hasMessageContaining(".github/workflows")
				.hasMessageContaining("Resource limits exceeded");
	}

	/** A list GitHub did send is read, whatever failed beside it. */
	@Test
	void workflowFilesAreReadBesideTheErrorOfAnotherSection() {
		stubFor(post(urlPathEqualTo("/graphql")).willReturn(okJson("""
				{"data": {"rs": null,
				  "wf": {"object": {"entries": [{"name": "main.yaml"}]}}},
				 "errors": [{"path": ["rs", "rulesets"],
				   "message": "Resource limits exceeded"}]}
				""")));

		assertThat(
				client.graphqlRepository("owner", "repo", Set.of())
						.workflowFiles()
		).containsExactly("main.yaml");
	}

	/** None of these says there are no files, so none may read that way. */
	@Test
	void anAnswerThatDoesNotListTheWorkflowFilesFails() {
		for (String body : List.of(
				"{\"data\": {\"wf\": null}}",
				"{\"data\": {\"wf\": {}}}",
				"{\"data\": {\"wf\": {\"object\": {\"entries\": null}}}}",
				"{\"data\": {\"wf\": {\"object\": {\"entries\": [{\"name\": \"a.yaml\"}, null]}}}}",
				"{\"data\": {\"wf\": {\"object\": {\"entries\": [{\"name\": null}]}}}}",
				"{\"data\": null, \"errors\": [{\"message\": \"timeout\"}]}"
		)) {
			stubFor(post(urlPathEqualTo("/graphql")).willReturn(okJson(body)));

			assertThatThrownBy(() -> client.getWorkflowFiles("owner", "repo"))
					.as(body)
					.isInstanceOf(GitHubApiException.class)
					.hasMessageContaining(".github/workflows");
		}
	}

	/** Such as a ruleset target GitHub added since. */
	@Test
	void aSectionThatCannotBeReadFailsOnItsOwn() {
		stubFor(
				GraphQlStub.answering(
						GraphQlStub.sections(
								"{\"databaseId\": 1, \"name\": \"r\", \"target\": \"NEW_TARGET\", \"enforcement\": \"ACTIVE\", \"rules\": {\"nodes\": []}}",
								"",
								"{\"permission\": \"READ\", \"node\": {\"login\": \"alice\"}}",
								true
						)
				)
		);

		GraphQlRepositoryResponse response = client
				.graphqlRepository("owner", "repo", Set.of());

		assertThatThrownBy(response::rulesets)
				.isInstanceOf(GitHubApiException.class)
				.hasMessageContaining(
						"drifty cannot read GitHub's answer to POST /graphql: target: "
				);
		assertThat(response.branchProtections()).isEmpty();
		assertThat(response.collaborators()).hasSize(1);
		assertThat(response.vulnerabilityAlerts()).isTrue();
	}

	/**
	 * An entry the answer lost would read as one the repository does not have.
	 */
	@ParameterizedTest
	@ValueSource(
			strings = { "null", "{}", "{\"rulesets\": null}",
					"{\"rulesets\": {\"nodes\": null}}",
					"{\"rulesets\": {\"nodes\": [null]}}",
					"{\"rulesets\": {\"nodes\": [{\"databaseId\": null, \"name\": \"r\", \"rules\": {\"nodes\": []}}]}}",
					"{\"rulesets\": {\"nodes\": [{\"databaseId\": 1, \"name\": \"r\", \"rules\": null}]}}",
					"{\"rulesets\": {\"nodes\": [{\"databaseId\": 1, \"name\": \"r\", \"rules\": {\"nodes\": [null]}}]}}" }
	)
	void incompleteRulesetsAreNotAnEmptyList(String section) {
		var response = readWith("rs", section);

		assertIncomplete(response::rulesets);
		assertThat(response.branchProtections()).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(
			strings = { "null", "{}", "{\"branchProtectionRules\": null}",
					"{\"branchProtectionRules\": {\"nodes\": null}}",
					"{\"branchProtectionRules\": {\"nodes\": [null]}}",
					"{\"branchProtectionRules\": {\"nodes\": [{\"pattern\": null, \"matchingRefs\": {\"nodes\": []}}]}}",
					"{\"branchProtectionRules\": {\"nodes\": [{\"pattern\": \"main\", \"matchingRefs\": null}]}}",
					"{\"branchProtectionRules\": {\"nodes\": [{\"pattern\": \"main\", \"matchingRefs\": {\"nodes\": null}}]}}",
					"{\"branchProtectionRules\": {\"nodes\": [{\"pattern\": \"main\", \"matchingRefs\": {\"nodes\": [null]}}]}}",
					"{\"branchProtectionRules\": {\"nodes\": [{\"pattern\": \"main\", \"matchingRefs\": {\"nodes\": [{\"name\": null}]}}]}}" }
	)
	void incompleteProtectionRulesAreNotAnEmptyList(String section) {
		var response = readWith("bp", section);

		assertIncomplete(response::branchProtections);
		assertThat(response.rulesets()).isEmpty();
	}

	/** Whether GitHub withholds a rule is then not known. */
	@ParameterizedTest
	@ValueSource(
			strings = { "null", "{}", "{\"refs\": {\"nodes\": []}}",
					"{\"defaultBranchRef\": null, \"refs\": null}",
					"{\"defaultBranchRef\": null, \"refs\": {\"nodes\": [null]}}",
					"{\"defaultBranchRef\": null, \"refs\": {\"nodes\": [{\"name\": \"main\"}]}}",
					"{\"defaultBranchRef\": {\"name\": \"main\"}, \"refs\": {\"nodes\": []}}" }
	)
	void noRulesBesideAnIncompleteBranchListIsNoAnswer(String section) {
		var response = readWith("br", section);

		assertIncomplete(response::branchProtections);
		assertThat(response.rulesets()).isEmpty();
	}

	/** Read as empty, each would be written back as such. */
	@ParameterizedTest
	@ValueSource(
			strings = {
					"\"requiresStatusChecks\": true, \"requiredStatusChecks\": null",
					"\"restrictsPushes\": true, \"pushAllowances\": {\"nodes\": null}",
					"\"requiresApprovingReviews\": true, \"bypassPullRequestAllowances\": {\"nodes\": null}",
					"\"requiresApprovingReviews\": true, \"bypassPullRequestAllowances\": {\"nodes\": []}, \"restrictsReviewDismissals\": true, \"reviewDismissalAllowances\": {\"nodes\": null}" }
	)
	void anIncompleteListInAProtectionRuleIsNotAnEmptyOne(String fields) {
		assertIncomplete(
				readWith(
						"bp",
						GraphQlStub.withRuleFlags(
								"{\"branchProtectionRules\": {\"nodes\": [{\"pattern\": \"main\", \"matchingRefs\": {\"nodes\": []}, "
										+ fields + "}]}}"
						)
				)::branchProtections
		);
	}

	@ParameterizedTest
	@ValueSource(
			strings = { "null", "{}", "{\"collaborators\": null}",
					"{\"collaborators\": {\"edges\": null}}",
					"{\"collaborators\": {\"edges\": [null]}}",
					"{\"collaborators\": {\"edges\": [{\"permission\": \"READ\", \"node\": null}]}}",
					"{\"collaborators\": {\"edges\": [{\"permission\": null, \"node\": {\"login\": \"alice\"}}]}}" }
	)
	void incompleteCollaboratorsAreNotAnEmptyList(String section) {
		assertIncomplete(readWith("co", section)::collaborators);
	}

	@ParameterizedTest
	@ValueSource(
			strings = { "null", "{}",
					"{\"hasVulnerabilityAlertsEnabled\": null}" }
	)
	void anUnansweredFlagIsNotOff(String section) {
		assertIncomplete(readWith("va", section)::vulnerabilityAlerts);
	}

	/** GitHub leaves these null where there is nothing to say. */
	@Test
	void aNullTheSchemaAllowsIsNotIncomplete() {
		stubFor(GraphQlStub.answering(GraphQlStub.sections("""
				{"databaseId": 1, "name": "r", "target": "BRANCH",
				 "enforcement": "ACTIVE", "conditions": {"refName": null},
				 "bypassActors": {"nodes": [null]},
				 "rules": {"nodes": [{"type": "DELETION", "parameters": null}]}}
				""", """
				{"pattern": "main", "matchingRefs": {"nodes": []},
				 "requiresStatusChecks": true,
				 "requiredStatusChecks": [{"context": "ci", "app": null}],
				 "requiresApprovingReviews": true,
				 "requiredApprovingReviewCount": null,
				 "bypassPullRequestAllowances": {"nodes": [{"actor": null}]}},
				{"pattern": "dev", "matchingRefs": {"nodes": []},
				 "requiresStatusChecks": false,
				 "requiredStatusChecks": null}
				""", null, true)));

		var response = client.graphqlRepository("owner", "repo", Set.of());

		assertThat(response.rulesets()).singleElement()
				.satisfies(
						ruleset -> assertThat(ruleset.bypassActors()).isNull()
				);
		assertThat(response.branchProtections())
				.containsOnlyKeys("main", "dev");
	}

	/** An error without a path belongs to every section that has no answer. */
	@ParameterizedTest
	@ValueSource(
			strings = { "", "\"data\": null, ",
					"\"data\": {\"rs\": null, \"va\": null}, " }
	)
	void anErrorWithoutAPathIsTheReason(String data) {
		stubFor(
				GraphQlStub.answering(
						"{" + data
								+ "\"errors\": [{\"type\": \"RATE_LIMITED\", \"message\": \"API rate limit exceeded\"}]}"
				)
		);

		var response = client.graphqlRepository("owner", "repo", Set.of());

		for (ThrowingCallable read : List.<ThrowingCallable>of(
				response::rulesets,
				response::branchProtections,
				response::collaborators,
				response::vulnerabilityAlerts,
				response::workflowFiles
		)) {
			assertThatThrownBy(read).isInstanceOf(GitHubApiException.class)
					.hasMessageContaining("API rate limit exceeded");
		}
	}

	@ParameterizedTest
	@ValueSource(
			strings = { "{}", "{\"data\": null}",
					"{\"data\": {\"repository\": null}}",
					"{\"data\": {\"repository\": {}}}",
					"{\"data\": {\"repository\": {\"b0\": null}}}",
					"{\"data\": {\"repository\": {\"b0\": null, \"b1\": {}}}}",
					"{\"data\": {\"repository\": {\"b0\": null, \"b1\": {\"branchProtectionRule\": null}}}}",
					"{\"data\": {\"repository\": {\"b0\": null, \"b1\": {\"branchProtectionRule\": {}}}}}",
					"{\"data\": {\"repository\": {\"b0\": null, \"b1\": {\"branchProtectionRule\": {\"pattern\": null}}}}}" }
	)
	void anUnansweredQuestionAboutABranchIsNoAnswer(String body) {
		stubFor(GraphQlStub.answering(body));

		assertIncomplete(
				() -> client.graphqlBranchRules(
						"owner",
						"repo",
						List.of("gone", "main")
				)
		);
	}

	private static void assertIncomplete(ThrowingCallable read) {
		assertThatThrownBy(read).isInstanceOf(GitHubApiException.class)
				.hasMessageStartingWith("GitHub's GraphQL answer lacks ");
	}

	/** Everything empty but the section of that alias. */
	private GraphQlRepositoryResponse readWith(String alias, String section) {
		var sections = new LinkedHashMap<String, String>();
		sections.put("rs", "{\"rulesets\": {\"nodes\": []}}");
		sections.put("bp", "{\"branchProtectionRules\": {\"nodes\": []}}");
		sections.put(
				"br",
				"{\"defaultBranchRef\": null, \"refs\": {\"nodes\": []}}"
		);
		sections.put("co", "{\"collaborators\": {\"edges\": []}}");
		sections.put("va", "{\"hasVulnerabilityAlertsEnabled\": true}");
		sections.put("wf", "{\"object\": null}");
		sections.put(alias, section);
		stubFor(
				GraphQlStub.answering(
						sections.entrySet()
								.stream()
								.map(
										e -> "\"%s\": %s".formatted(
												e.getKey(),
												e.getValue()
										)
								)
								.collect(
										Collectors.joining(
												", ",
												"{\"data\": {",
												"}}"
										)
								)
				)
		);
		return client.graphqlRepository("owner", "repo", Set.of());
	}

}
