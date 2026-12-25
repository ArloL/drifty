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

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;

import io.github.arlol.githubcheck.testsupport.GraphQlStub;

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
@WireMockTest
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
		);

		GraphQlRepositoryResponse response = client
				.graphqlRepository("owner", "repo");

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
		String query = GraphQlQuery.repository("owner", "repo");

		assertThat(query.split("first: ", -1)).hasSize(10);
		assertThat(
				query.split(
						"first: 100[^)]*\\) \\{\\s+pageInfo \\{ hasNextPage \\}",
						-1
				)
		).hasSize(10);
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
				.graphqlRepository("owner", "repo");

		assertThat(response.rulesets()).isEmpty();
		assertThat(response.vulnerabilityAlerts()).isFalse();
		assertThatThrownBy(response::branchProtections)
				.isInstanceOf(GitHubApiException.class)
				.hasMessageContaining("not accessible");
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
				.graphqlRepository("owner", "repo");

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

		assertThat(client.graphqlRepository("owner", "repo").workflowFiles())
				.containsExactly("main.yaml");
	}

	/** None of these says there are no files, so none may read that way. */
	@Test
	void anAnswerThatDoesNotListTheWorkflowFilesFails() {
		for (String body : List.of(
				"{\"data\": {\"wf\": null}}",
				"{\"data\": {\"wf\": {}}}",
				"{\"data\": {\"wf\": {\"object\": {\"entries\": null}}}}",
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
								"{\"databaseId\": 1, \"name\": \"r\", \"target\": \"NEW_TARGET\", \"rules\": {\"nodes\": []}}",
								"",
								"{\"permission\": \"READ\", \"node\": {\"login\": \"alice\"}}",
								true
						)
				)
		);

		GraphQlRepositoryResponse response = client
				.graphqlRepository("owner", "repo");

		assertThatThrownBy(response::rulesets)
				.isInstanceOf(GitHubApiException.class)
				.hasMessageContaining(
						"Failed to read RulesetDetailsResponse from GraphQL"
				);
		assertThat(response.branchProtections()).isEmpty();
		assertThat(response.collaborators()).hasSize(1);
		assertThat(response.vulnerabilityAlerts()).isTrue();
	}

}
