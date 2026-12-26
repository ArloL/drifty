package io.github.arlol.githubcheck.client;

import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

@ExtendWith(LoopbackWireMock.class)
class GitHubClientTest {

	private GitHubClient client;
	private String baseUrl;

	@BeforeEach
	void setUp(WireMockRuntimeInfo wm) {
		baseUrl = wm.getHttpBaseUrl();
		client = new GitHubClient(baseUrl, "test-token");
	}

	// ─── An answer drifty cannot read
	// ───────────────────────────────────────────────────────────

	static Stream<Arguments> unreadableAnswers() {
		return Stream.of(
				unreadable(
						"GET /repos/owner/my%20repo: private: ",
						"{\"id\": 1, \"name\": \"repo\"}",
						client -> client.getRepo("owner", "my repo")
				),
				unreadable(
						"GET /orgs/acme/repos: archived: ",
						"[{\"name\": \"repo\"}]",
						client -> client.listOrgRepos("acme")
				),
				unreadable(
						"GET /user/repos: archived: ",
						"[{\"name\": \"repo\"}]",
						client -> client.listUserRepos("me")
				),
				unreadable(
						"GET /repos/owner/repo/rulesets/7: rules[0].type: ",
						"{\"id\": 7, \"rules\": [{\"type\": []}]}",
						client -> client.getRuleset("owner", "repo", 7)
				),
				unreadable(
						"POST /orgs/acme/teams: id: ",
						"{\"id\": {}}",
						client -> client.createTeam("acme", null)
				),
				unreadable(
						"GET /repos/owner/repo/branches: it is not valid JSON",
						"[{\"name\": s3cret",
						client -> client.getBranches("owner", "repo")
				),
				unreadable(
						"GET /repos/owner/repo: it is not valid JSON",
						"{\"name\": s3cret",
						client -> client.getRepo("owner", "repo")
				),
				unreadable(
						"POST /graphql: it is not valid JSON",
						"{\"data\": s3cret",
						client -> client.getWorkflowFiles("owner", "repo")
				)
		);
	}

	private static Arguments unreadable(
			String expected,
			String answer,
			Consumer<GitHubClient> call
	) {
		return Arguments.of(expected, answer, call);
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("unreadableAnswers")
	void anUnreadableAnswerIsNamedByItsRequest(
			String expected,
			String answer,
			Consumer<GitHubClient> call
	) {
		stubFor(any(anyUrl()).willReturn(okJson(answer)));
		stubFor(
				post(urlPathEqualTo("/orgs/acme/teams"))
						.willReturn(okJson(answer).withStatus(201))
		);

		assertThatThrownBy(() -> call.accept(client))
				.hasMessageStartingWith(
						"drifty cannot read GitHub's answer to " + expected
				)
				.message()
				.doesNotContain("s3cret", "per_page", "test-token", "\n");
	}

	// ─── getCodeScanningDefaultSetup
	// ───────────────────────────────────────────────────────────

	/**
	 * The 403 a private repository of a Free account answers (issue #202):
	 * GitHub's own words, which say the repository cannot have code scanning.
	 */
	@Test
	void getCodeScanningDefaultSetup_unavailableIsItsOwnException() {
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/owner/repo/code-scanning/default-setup"
						)
				).willReturn(
						aResponse().withStatus(403)
								.withBody(
										"""
												{
												  "message": "Code scanning is not enabled for this repository. Please enable code scanning in the repository settings.",
												  "documentation_url": "https://docs.github.com/rest",
												  "status": "403"
												}
												"""
								)
				)
		);

		assertThatThrownBy(
				() -> client.getCodeScanningDefaultSetup("owner", "repo")
		).isInstanceOf(FeatureUnavailableException.class)
				.hasMessage(
						"Code scanning is not enabled for this repository. Please enable code scanning in the repository settings."
				);
	}

	@Test
	void getCodeScanningDefaultSetup_unlicensedOrganizationIsUnavailableToo() {
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/owner/repo/code-scanning/default-setup"
						)
				).willReturn(
						aResponse().withStatus(403)
								.withBody(
										"""
												{"message": "Advanced Security must be enabled for this repository to use code scanning."}
												"""
								)
				)
		);

		assertThatThrownBy(
				() -> client.getCodeScanningDefaultSetup("owner", "repo")
		).isInstanceOf(FeatureUnavailableException.class);
	}

	/** A 403 over the token's scope is not the repository's to answer for. */
	@Test
	void getCodeScanningDefaultSetup_aScope403StaysAnError() {
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/owner/repo/code-scanning/default-setup"
						)
				).willReturn(
						aResponse().withStatus(403)
								.withBody(
										"""
												{"message": "Resource not accessible by personal access token"}
												"""
								)
				)
		);

		assertThatThrownBy(
				() -> client.getCodeScanningDefaultSetup("owner", "repo")
		).isInstanceOf(GitHubApiException.class)
				.isNotInstanceOf(FeatureUnavailableException.class)
				.hasMessageContaining("403");
	}

	@Test
	void getCodeScanningDefaultSetup_aNonJson403StaysAnError() {
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/owner/repo/code-scanning/default-setup"
						)
				).willReturn(aResponse().withStatus(403).withBody("nope"))
		);

		assertThatThrownBy(
				() -> client.getCodeScanningDefaultSetup("owner", "repo")
		).isNotInstanceOf(FeatureUnavailableException.class)
				.hasMessageContaining("403");
	}

	// ─── listOrgRepos
	// ───────────────────────────────────────────────────────────

	@Test
	void listOrgRepos_singlePage() throws Exception {
		stubFor(get(urlPathEqualTo("/orgs/owner/repos")).willReturn(okJson("""
				[
				  {"name": "repo-a", "archived": false, "visibility": "public"},
				  {"name": "repo-b", "archived": true,  "visibility": "private"}
				]
				""")));

		List<RepositorySummaryResponse> repos = client.listOrgRepos("owner")
				.orElseThrow();

		assertThat(repos).hasSize(2);
		assertThat(repos.get(0).name()).isEqualTo("repo-a");
		assertThat(repos.get(0).archived()).isFalse();
		assertThat(repos.get(0).visibility())
				.isEqualTo(RepositoryVisibility.PUBLIC);
		assertThat(repos.get(1).name()).isEqualTo("repo-b");
		assertThat(repos.get(1).archived()).isTrue();
		assertThat(repos.get(1).visibility())
				.isEqualTo(RepositoryVisibility.PRIVATE);
	}

	@Test
	void listOrgRepos_multiPage() throws Exception {
		stubFor(
				get(urlPathEqualTo("/orgs/owner/repos"))
						.withQueryParam("page", absent())
						.willReturn(
								okJson(
										"""
												[{"name": "repo-page1", "archived": false, "visibility": "public"}]
												"""
								).withHeader(
										"Link",
										"<" + baseUrl
												+ "/orgs/owner/repos?page=2>; rel=\"next\", <"
												+ baseUrl
												+ "/orgs/owner/repos?page=2>; rel=\"last\""
								)
						)
		);

		stubFor(
				get(urlPathEqualTo("/orgs/owner/repos"))
						.withQueryParam("page", equalTo("2"))
						.willReturn(
								okJson(
										"""
												[{"name": "repo-page2", "archived": false, "visibility": "public"}]
												"""
								)
						)
		);

		List<RepositorySummaryResponse> repos = client.listOrgRepos("owner")
				.orElseThrow();

		assertThat(repos).hasSize(2);
		assertThat(repos.get(0).name()).isEqualTo("repo-page1");
		assertThat(repos.get(1).name()).isEqualTo("repo-page2");
	}

	@Test
	void listOrgRepos_emptyOrg() throws Exception {
		stubFor(
				get(urlPathEqualTo("/orgs/owner/repos"))
						.willReturn(okJson("[]"))
		);

		List<RepositorySummaryResponse> repos = client.listOrgRepos("owner")
				.orElseThrow();
		assertThat(repos).isEmpty();
	}

	/**
	 * An unknown organization reads as empty, not as the token owner's own
	 * repositories: the 404 used to fall back to {@code /user/repos}, which
	 * silently checked the wrong account.
	 */
	@Test
	void listOrgRepos_unknownOrgIsEmpty() throws Exception {
		stubFor(
				get(urlPathEqualTo("/orgs/owner/repos")).willReturn(
						aResponse().withStatus(404)
								.withHeader("Content-Type", "application/json")
								.withBody(
										"""
												{"message":"Not Found","documentation_url":"https://docs.github.com/rest","status":"404"}
												"""
								)
				)
		);

		assertThat(client.listOrgRepos("owner")).isEmpty();
	}

	// ─── listUserRepos
	// ──────────────────────────────────────────────────────────

	@Test
	void listUserRepos_readsTheAuthenticatedUsersRepositories()
			throws Exception {
		stubFor(get(urlPathEqualTo("/user/repos")).willReturn(okJson("""
				[
				  {"name": "repo-a", "archived": false, "visibility": "public"},
				  {"name": "repo-b", "archived": true,  "visibility": "private"}
				]
				""")));

		List<RepositorySummaryResponse> repos = client.listUserRepos("owner");

		assertThat(repos).hasSize(2);
		assertThat(repos.get(0).name()).isEqualTo("repo-a");
		assertThat(repos.get(1).name()).isEqualTo("repo-b");
		assertThat(repos.get(1).archived()).isTrue();
	}

	@Test
	void listUserRepos_errorThrows() {
		stubFor(
				get(urlPathEqualTo("/user/repos")).willReturn(
						aResponse().withStatus(403)
								.withHeader("Content-Type", "application/json")
								.withBody("""
										{"message":"Forbidden"}
										""")
				)
		);

		assertThatThrownBy(() -> client.listUserRepos("owner"))
				.isInstanceOf(RuntimeException.class)
				.hasMessageContaining("HTTP 403");
	}

	@Test
	void listOrgRepos_errorThrows() {
		stubFor(
				get(urlPathEqualTo("/orgs/owner/repos")).willReturn(
						aResponse().withStatus(403)
								.withHeader("Content-Type", "application/json")
								.withBody("""
										{"message":"Forbidden"}
										""")
				)
		);

		assertThatThrownBy(() -> client.listOrgRepos("owner"))
				.isInstanceOf(RuntimeException.class)
				.hasMessageContaining("HTTP 403");
	}

	// ─── getRepo
	// ────────────────────────────────────────────────────────────────

	/** Full real-shaped JSON for a repo response. Reused across tests. */
	private static final String REPO_BASE_JSON = """
			{
			  "id": 1,
			  "node_id": "R_1",
			  "name": "my-repo",
			  "full_name": "owner/my-repo",
			  "private": false,
			  "fork": false,
			  "archived": false,
			  "disabled": false,
			  "is_template": false,
			  "visibility": "public",
			  "default_branch": "main",
			  "topics": [],
			  "has_issues": true,
			  "has_projects": true,
			  "has_wiki": true,
			  "has_discussions": false,
			  "has_pages": false,
			  "allow_forking": true,
			  "web_commit_signoff_required": false,
			  "allow_squash_merge": true,
			  "allow_merge_commit": true,
			  "allow_rebase_merge": true,
			  "allow_auto_merge": false,
			  "delete_branch_on_merge": false,
			  "allow_update_branch": false,
			  "squash_merge_commit_title": "COMMIT_OR_PR_TITLE",
			  "squash_merge_commit_message": "COMMIT_MESSAGES",
			  "merge_commit_title": "MERGE_MESSAGE",
			  "merge_commit_message": "PR_TITLE"
			}
			""";

	@Test
	void getRepo_parsesAllFields() throws Exception {
		stubFor(
				get(urlEqualTo("/repos/owner/my-repo")).willReturn(
						okJson(
								"""
										{
										  "id": 1,
										  "node_id": "R_1",
										  "name": "my-repo",
										  "full_name": "owner/my-repo",
										  "owner": {
										    "login": "owner",
										    "id": 123,
										    "node_id": "U_123",
										    "avatar_url": "https://avatars.githubusercontent.com/u/123?v=4",
										    "gravatar_id": "",
										    "url": "https://api.github.com/users/owner",
										    "html_url": "https://github.com/owner",
										    "type": "User",
										    "site_admin": false
										  },
										  "private": false,
										  "html_url": "https://github.com/owner/my-repo",
										  "description": "My repo",
										  "fork": false,
										  "url": "https://api.github.com/repos/owner/my-repo",
										  "git_url": "git://github.com/owner/my-repo.git",
										  "ssh_url": "git@github.com:owner/my-repo.git",
										  "clone_url": "https://github.com/owner/my-repo.git",
										  "svn_url": "https://svn.github.com/owner/my-repo",
										  "mirror_url": null,
										  "hooks_url": "https://api.github.com/repos/owner/my-repo/hooks",
										  "homepage": "https://example.com",
										  "language": "Java",
										  "archived": false,
										  "disabled": false,
										  "is_template": false,
										  "visibility": "public",
										  "default_branch": "main",
										  "topics": ["java", "github"],
										  "forks_count": 5,
										  "stargazers_count": 10,
										  "watchers_count": 10,
										  "size": 100,
										  "open_issues_count": 3,
										  "has_issues": true,
										  "has_projects": true,
										  "has_wiki": true,
										  "has_discussions": false,
										  "has_pages": false,
										  "allow_forking": true,
										  "web_commit_signoff_required": false,
										  "allow_squash_merge": false,
										  "allow_merge_commit": false,
										  "allow_rebase_merge": true,
										  "allow_auto_merge": true,
										  "delete_branch_on_merge": true,
										  "allow_update_branch": false,
										  "squash_merge_commit_title": "PR_TITLE",
										  "squash_merge_commit_message": "PR_BODY",
										  "merge_commit_title": "PR_TITLE",
										  "merge_commit_message": "PR_BODY",
										  "pushed_at": "2024-01-15T10:00:00Z",
										  "created_at": "2020-06-01T00:00:00Z",
										  "updated_at": "2024-01-15T10:00:00Z",
										  "permissions": {"admin": true, "maintain": true, "push": true, "triage": true, "pull": true},
										  "subscribers_count": 5,
										  "network_count": 1,
										  "license": {
										    "key": "mit",
										    "name": "MIT License",
										    "url": "https://api.github.com/licenses/mit",
										    "spdx_id": "MIT",
										    "node_id": "MDc6TGljZW5zZTEz"
										  },
										  "forks": 5,
										  "open_issues": 3,
										  "watchers": 10,
										  "security_and_analysis": {
										    "secret_scanning": {"status": "enabled"},
										    "secret_scanning_push_protection": {"status": "enabled"},
										    "advanced_security": {"status": "enabled"},
										    "dependabot_security_updates": {"status": "enabled"},
										    "code_security": {"status": "enabled"}
										  }
										}
										"""
						)
				)
		);

		RepositoryDetailsResponse details = client.getRepo("owner", "my-repo");

		assertThat(details.owner().login()).isEqualTo("owner");
		assertThat(details.owner().id()).isEqualTo(123L);
		assertThat(details.owner().type()).isEqualTo(SimpleUser.UserType.USER);
		assertThat(details.htmlUrl())
				.isEqualTo("https://github.com/owner/my-repo");
		assertThat(details.description()).isEqualTo("My repo");
		assertThat(details.url())
				.isEqualTo("https://api.github.com/repos/owner/my-repo");
		assertThat(details.gitUrl())
				.isEqualTo("git://github.com/owner/my-repo.git");
		assertThat(details.sshUrl())
				.isEqualTo("git@github.com:owner/my-repo.git");
		assertThat(details.cloneUrl())
				.isEqualTo("https://github.com/owner/my-repo.git");
		assertThat(details.mirrorUrl()).isNull();
		assertThat(details.language()).isEqualTo("Java");
		assertThat(details.homepage()).isEqualTo("https://example.com");
		assertThat(details.hasIssues()).isTrue();
		assertThat(details.hasProjects()).isTrue();
		assertThat(details.hasWiki()).isTrue();
		assertThat(details.defaultBranch()).isEqualTo("main");
		assertThat(details.forksCount()).isEqualTo(5);
		assertThat(details.stargazersCount()).isEqualTo(10);
		assertThat(details.openIssuesCount()).isEqualTo(3);
		assertThat(details.allowMergeCommit()).isFalse();
		assertThat(details.allowSquashMerge()).isFalse();
		assertThat(details.allowAutoMerge()).isTrue();
		assertThat(details.deleteBranchOnMerge()).isTrue();
		assertThat(details.allowRebaseMerge()).isTrue();
		assertThat(details.allowUpdateBranch()).isFalse();
		assertThat(details.webCommitSignoffRequired()).isFalse();
		assertThat(details.squashMergeCommitTitle())
				.isEqualTo(SquashMergeCommitTitle.PR_TITLE);
		assertThat(details.mergeCommitTitle())
				.isEqualTo(MergeCommitTitle.PR_TITLE);
		assertThat(details.topics())
				.containsExactlyInAnyOrder("java", "github");
		assertThat(details.pushedAt()).isEqualTo("2024-01-15T10:00:00Z");
		assertThat(details.createdAt()).isEqualTo("2020-06-01T00:00:00Z");
		assertThat(details.permissions().admin()).isTrue();
		assertThat(details.subscribersCount()).isEqualTo(5);
		assertThat(details.networkCount()).isEqualTo(1);
		assertThat(details.license().key()).isEqualTo("mit");
		assertThat(details.license().spdxId()).isEqualTo("MIT");
		assertThat(details.forks()).isEqualTo(5);
		assertThat(details.securityAndAnalysis().secretScanning().status())
				.isEqualTo(SecurityAndAnalysis.StatusObject.Status.ENABLED);
		assertThat(
				details.securityAndAnalysis()
						.secretScanningPushProtection()
						.status()
		).isEqualTo(SecurityAndAnalysis.StatusObject.Status.ENABLED);
		assertThat(details.securityAndAnalysis().advancedSecurity().status())
				.isEqualTo(SecurityAndAnalysis.StatusObject.Status.ENABLED);
		assertThat(details.securityAndAnalysis().codeSecurity().status())
				.isEqualTo(SecurityAndAnalysis.StatusObject.Status.ENABLED);
	}

	@Test
	void getRepo_disabledSecurityAnalysis() throws Exception {
		stubFor(get(urlEqualTo("/repos/owner/my-repo")).willReturn(okJson("""
				{
				  "id": 1,
				  "node_id": "R_1",
				  "name": "my-repo",
				  "full_name": "owner/my-repo",
				  "private": false,
				  "fork": false,
				  "archived": false,
				  "disabled": false,
				  "is_template": false,
				  "visibility": "public",
				  "default_branch": "main",
				  "description": null,
				  "homepage": null,
				  "topics": [],
				  "has_issues": true,
				  "has_projects": true,
				  "has_wiki": true,
				  "has_discussions": false,
				  "has_pages": false,
				  "allow_forking": true,
				  "web_commit_signoff_required": false,
				  "allow_squash_merge": true,
				  "allow_merge_commit": true,
				  "allow_rebase_merge": true,
				  "allow_auto_merge": false,
				  "delete_branch_on_merge": false,
				  "allow_update_branch": false,
				  "squash_merge_commit_title": "COMMIT_OR_PR_TITLE",
				  "squash_merge_commit_message": "COMMIT_MESSAGES",
				  "merge_commit_title": "MERGE_MESSAGE",
				  "merge_commit_message": "PR_TITLE",
				  "security_and_analysis": {
				    "secret_scanning": {"status": "disabled"},
				    "secret_scanning_push_protection": {"status": "disabled"}
				  }
				}
				""")));

		RepositoryDetailsResponse details = client.getRepo("owner", "my-repo");

		assertThat(details.securityAndAnalysis().secretScanning().status())
				.isEqualTo(SecurityAndAnalysis.StatusObject.Status.DISABLED);
		assertThat(
				details.securityAndAnalysis()
						.secretScanningPushProtection()
						.status()
		).isEqualTo(SecurityAndAnalysis.StatusObject.Status.DISABLED);
	}

	// ─── getActionSecretNames
	// ───────────────────────────────────────────────────

	@Test
	void getActionSecretNames_parsesNames() throws Exception {
		stubFor(
				get(urlPathEqualTo("/repos/owner/my-repo/actions/secrets"))
						.willReturn(
								okJson(
										"""
												{
												  "total_count": 2,
												  "secrets": [
												    {"name": "PAT", "created_at": "2023-01-01T00:00:00Z", "updated_at": "2024-01-01T00:00:00Z"},
												    {"name": "DEPLOY_KEY", "created_at": "2023-02-01T00:00:00Z", "updated_at": "2024-02-01T00:00:00Z"}
												  ]
												}
												"""
								)
						)
		);

		var secrets = client.getActionSecrets("owner", "my-repo");
		assertThat(secrets).extracting(Secret::name)
				.containsExactlyInAnyOrder("PAT", "DEPLOY_KEY");
	}

	@Test
	void getActionSecretNames_empty() throws Exception {
		stubFor(
				get(urlPathEqualTo("/repos/owner/my-repo/actions/secrets"))
						.willReturn(okJson("""
								{"total_count": 0, "secrets": []}
								"""))
		);

		assertThat(client.getActionSecrets("owner", "my-repo")).isEmpty();
	}

	// ─── getEnvironments
	// ────────────────────────────────────────────────────────

	@Test
	void getEnvironments_parsesNames() throws Exception {
		stubFor(
				get(urlPathEqualTo("/repos/owner/my-repo/environments"))
						.willReturn(okJson("""
								{
								  "total_count": 2,
								  "environments": [
								    {"name": "production"},
								    {"name": "staging"}
								  ]
								}
								"""))
		);

		var envs = client.getEnvironments("owner", "my-repo");
		assertThat(envs).extracting(EnvironmentDetailsResponse::name)
				.containsExactlyInAnyOrder("production", "staging");
	}

	@Test
	void getEnvironments_empty() throws Exception {
		stubFor(
				get(urlPathEqualTo("/repos/owner/my-repo/environments"))
						.willReturn(okJson("""
								{"total_count": 0, "environments": []}
								"""))
		);

		assertThat(client.getEnvironments("owner", "my-repo")).isEmpty();
	}

	@Test
	void getActionSecretNames_multiPage() throws Exception {
		stubFor(
				get(urlPathEqualTo("/repos/owner/my-repo/actions/secrets"))
						.withQueryParam("page", absent())
						.willReturn(
								okJson(
										"""
												{"total_count": 3, "secrets": [{"name": "SECRET_1"}, {"name": "SECRET_2"}]}
												"""
								).withHeader(
										"Link",
										"<" + baseUrl
												+ "/repos/owner/my-repo/actions/secrets?page=2>; rel=\"next\""
								)
						)
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/my-repo/actions/secrets"))
						.withQueryParam("page", equalTo("2"))
						.willReturn(
								okJson(
										"""
												{"total_count": 3, "secrets": [{"name": "SECRET_3"}]}
												"""
								)
						)
		);

		var secrets = client.getActionSecrets("owner", "my-repo");
		assertThat(secrets).extracting(Secret::name)
				.containsExactlyInAnyOrder("SECRET_1", "SECRET_2", "SECRET_3");
	}

	@Test
	void getPullRequestBypassList_multiPage() {
		String path = "/repos/owner/my-repo/interaction-limits/pulls/bypass-list";
		stubFor(
				get(urlPathEqualTo(path)).withQueryParam("page", absent())
						.willReturn(
								okJson("[{\"login\": \"octocat\"}]").withHeader(
										"Link",
										"<" + baseUrl + path
												+ "?page=2>; rel=\"next\""
								)
						)
		);
		stubFor(
				get(urlPathEqualTo(path)).withQueryParam("page", equalTo("2"))
						.willReturn(okJson("[{\"login\": \"hubot\"}]"))
		);

		assertThat(
				client.getPullRequestBypassList(new RepoRef("owner", "my-repo"))
		).containsExactly("octocat", "hubot");
	}

	@Test
	void getEnvironments_multiPage() throws Exception {
		stubFor(
				get(urlPathEqualTo("/repos/owner/my-repo/environments"))
						.withQueryParam("page", absent())
						.willReturn(
								okJson(
										"""
												{"total_count": 3, "environments": [{"name": "production"}, {"name": "staging"}]}
												"""
								).withHeader(
										"Link",
										"<" + baseUrl
												+ "/repos/owner/my-repo/environments?page=2>; rel=\"next\""
								)
						)
		);
		stubFor(
				get(urlPathEqualTo("/repos/owner/my-repo/environments"))
						.withQueryParam("page", equalTo("2"))
						.willReturn(
								okJson(
										"""
												{"total_count": 3, "environments": [{"name": "dev"}]}
												"""
								)
						)
		);

		var envs = client.getEnvironments("owner", "my-repo");
		assertThat(envs).extracting(EnvironmentDetailsResponse::name)
				.containsExactlyInAnyOrder("production", "staging", "dev");
	}

	// ─── getEnvironmentSecretNames
	// ──────────────────────────────────────────────

	@Test
	void getEnvironmentSecretNames_parsesNames() throws Exception {
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/owner/my-repo/environments/production/secrets"
						)
				).willReturn(okJson("""
						{
						  "total_count": 1,
						  "secrets": [{"name": "TF_GITHUB_TOKEN"}]
						}
						"""))
		);

		var secrets = client
				.getEnvironmentSecrets("owner", "my-repo", "production");
		assertThat(secrets).extracting(Secret::name)
				.containsExactly("TF_GITHUB_TOKEN");
	}

	@Test
	void getEnvironmentSecretNames_multiPage() throws Exception {
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/owner/my-repo/environments/production/secrets"
						)
				).withQueryParam("page", absent())
						.willReturn(
								okJson(
										"""
												{"total_count": 2, "secrets": [{"name": "SECRET_A"}]}
												"""
								).withHeader(
										"Link",
										"<" + baseUrl
												+ "/repos/owner/my-repo/environments/production/secrets?page=2>; rel=\"next\""
								)
						)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/owner/my-repo/environments/production/secrets"
						)
				).withQueryParam("page", equalTo("2")).willReturn(okJson("""
						{"total_count": 2, "secrets": [{"name": "SECRET_B"}]}
						"""))
		);

		var secrets = client
				.getEnvironmentSecrets("owner", "my-repo", "production");
		assertThat(secrets).extracting(Secret::name)
				.containsExactlyInAnyOrder("SECRET_A", "SECRET_B");
	}

	// ─── getWorkflowPermissions
	// ─────────────────────────────────────────────────

	@Test
	void getWorkflowPermissions_parsesFields() throws Exception {
		stubFor(
				get(
						urlEqualTo(
								"/repos/owner/my-repo/actions/permissions/workflow"
						)
				).willReturn(okJson("""
						{
						  "default_workflow_permissions": "read",
						  "can_approve_pull_request_reviews": true
						}
						"""))
		);

		WorkflowPermissions perms = client
				.getWorkflowPermissions("owner", "my-repo");
		assertThat(perms.defaultWorkflowPermissions())
				.isEqualTo(WorkflowPermissions.DefaultWorkflowPermissions.READ);
		assertThat(perms.canApprovePullRequestReviews()).isTrue();
	}

	@Test
	void getWorkflowPermissions_403_throws() {
		stubFor(
				get(
						urlEqualTo(
								"/repos/owner/my-repo/actions/permissions/workflow"
						)
				).willReturn(aResponse().withStatus(403))
		);

		assertThatThrownBy(
				() -> client.getWorkflowPermissions("owner", "my-repo")
		).isInstanceOf(RuntimeException.class).hasMessageContaining("403");
	}

	/** Without the body nobody learns that the organization forbids it. */
	@Test
	void updateWorkflowPermissions_409_namesGitHubsReason() {
		stubFor(
				put(
						urlEqualTo(
								"/repos/owner/my-repo/actions/permissions/workflow"
						)
				).willReturn(
						aResponse().withStatus(409)
								.withBody("prevented by the organization")
				)
		);

		assertThatThrownBy(
				() -> client.updateWorkflowPermissions(
						"owner",
						"my-repo",
						new WorkflowPermissions(
								WorkflowPermissions.DefaultWorkflowPermissions.WRITE,
								true
						)
				)
		).hasMessageContaining("409")
				.hasMessageContaining("prevented by the organization");
	}

	// ─── workflows
	// ─────────────────────────────────────────────────

	@Test
	void getWorkflows_readsEveryPage(WireMockRuntimeInfo wm) {
		String path = "/repos/owner/my-repo/actions/workflows";
		stubFor(
				get(urlEqualTo(path + "?per_page=100")).willReturn(
						okJson(
								"""
										{"total_count": 2, "workflows": [
										  {"id": 1, "path": ".github/workflows/a.yaml", "state": "active"}]}
										"""
						).withHeader(
								"Link",
								"<" + wm.getHttpBaseUrl() + path
										+ "?per_page=100&page=2>; rel=\"last\""
						)
				)
		);
		stubFor(
				get(urlEqualTo(path + "?per_page=100&page=2")).willReturn(
						okJson(
								"""
										{"total_count": 2, "workflows": [
										  {"id": 2, "path": ".github/workflows/b.yaml", "state": "disabled_inactivity"}]}
										"""
						)
				)
		);

		assertThat(client.getWorkflows("owner", "my-repo")).containsExactly(
				new WorkflowResponse(
						1L,
						".github/workflows/a.yaml",
						WorkflowState.ACTIVE
				),
				new WorkflowResponse(
						2L,
						".github/workflows/b.yaml",
						WorkflowState.DISABLED_INACTIVITY
				)
		);
	}

	@Test
	void getWorkflows_404_readsAsNone() {
		stubFor(
				get(urlPathEqualTo("/repos/owner/my-repo/actions/workflows"))
						.willReturn(aResponse().withStatus(404))
		);

		assertThat(client.getWorkflows("owner", "my-repo")).isEmpty();
	}

	@Test
	void getWorkflows_403_throws() {
		stubFor(
				get(urlPathEqualTo("/repos/owner/my-repo/actions/workflows"))
						.willReturn(aResponse().withStatus(403))
		);

		assertThatThrownBy(() -> client.getWorkflows("owner", "my-repo"))
				.isInstanceOf(GitHubApiException.class)
				.hasMessageContaining("HTTP 403");
	}

	/** GitHub's own reason is the only clue to why it refused. */
	@Test
	void enableAndDisableWorkflow_refused_throwWithGitHubsReason() {
		stubFor(
				put(
						urlEqualTo(
								"/repos/owner/my-repo/actions/workflows/7/enable"
						)
				).willReturn(aResponse().withStatus(422).withBody("no enable"))
		);
		stubFor(
				put(
						urlEqualTo(
								"/repos/owner/my-repo/actions/workflows/7/disable"
						)
				).willReturn(aResponse().withStatus(403).withBody("no disable"))
		);

		assertThatThrownBy(() -> client.enableWorkflow("owner", "my-repo", 7))
				.isInstanceOf(GitHubApiException.class)
				.hasMessageContaining("HTTP 422")
				.hasMessageContaining("no enable");
		assertThatThrownBy(() -> client.disableWorkflow("owner", "my-repo", 7))
				.isInstanceOf(GitHubApiException.class)
				.hasMessageContaining("HTTP 403")
				.hasMessageContaining("no disable");
	}

	// ─── Authorization header
	// ────────────────────────────────────────────────────

	@Test
	void sendsAuthorizationHeader() throws Exception {
		stubFor(
				get(urlPathEqualTo("/repos/owner/my-repo/environments"))
						.withHeader(
								"Authorization",
								equalTo("Bearer test-token")
						)
						.willReturn(okJson("""
								{"total_count": 0, "environments": []}
								"""))
		);

		// If the header doesn't match, WireMock returns 404 — so successful
		// response confirms header was sent
		client.getEnvironments("owner", "my-repo");

		verify(
				getRequestedFor(
						urlPathEqualTo("/repos/owner/my-repo/environments")
				).withHeader("Authorization", equalTo("Bearer test-token"))
		);
	}

	@Test
	void pages_exampleResponse() throws Exception {
		stubFor(
				get(urlPathEqualTo("/repos/github/developer.github.com/pages"))
						.willReturn(
								okJson(
										"""
												{
												   "url": "https://api.github.com/repos/github/developer.github.com/pages",
												   "status": "built",
												   "cname": "developer.github.com",
												   "custom_404": false,
												   "html_url": "https://developer.github.com",
												   "source": {
												     "branch": "master",
												     "path": "/"
												   },
												   "public": true,
												   "pending_domain_unverified_at": "2024-04-30T19:33:31Z",
												   "protected_domain_state": "verified",
												   "https_certificate": {
												     "state": "approved",
												     "description": "Certificate is approved",
												     "domains": [
												       "developer.github.com"
												     ],
												     "expires_at": "2021-05-22"
												   },
												   "https_enforced": true
												 }
												"""
								)
						)
		);

		var pages = client.getPages("github", "developer.github.com")
				.orElseThrow();

		assertThat(pages.url()).isEqualTo(
				"https://api.github.com/repos/github/developer.github.com/pages"
		);
		assertThat(pages.status()).isEqualTo(PagesResponse.Status.BUILT);
		assertThat(pages.cname()).isEqualTo("developer.github.com");
		assertThat(pages.custom404()).isFalse();
		assertThat(pages.htmlUrl()).isEqualTo("https://developer.github.com");
		assertThat(pages.buildType()).isNull();
		assertThat(pages.source().branch()).isEqualTo("master");
		assertThat(pages.source().path()).isEqualTo("/");
		assertThat(pages.isPublic()).isTrue();
		assertThat(pages.pendingDomainUnverifiedAt())
				.isEqualTo("2024-04-30T19:33:31Z");
		assertThat(pages.protectedDomainState())
				.isEqualTo(PagesResponse.ProtectedDomainState.VERIFIED);
		assertThat(pages.httpsCertificate().state())
				.isEqualTo(PagesResponse.HttpsCertificate.State.APPROVED);
		assertThat(pages.httpsCertificate().domains())
				.containsExactly("developer.github.com");
		assertThat(pages.httpsEnforced()).isTrue();
	}

	@Test
	void pages_notFound() throws Exception {
		stubFor(
				get(urlPathEqualTo("/repos/owner/dotfiles/pages")).willReturn(
						aResponse().withStatus(404)
								.withHeader("Content-Type", "application/json")
								.withBody(
										"""
												{
												  "message": "Not Found",
												  "documentation_url": "https://docs.github.com/rest/pages/pages#get-a-apiname-pages-site",
												  "status": "404"
												}
												"""
								)
				)
		);

		var pages = client.getPages("owner", "dotfiles");

		assertThat(pages).isEmpty();
	}

	@Test
	void pages_realResponse() throws Exception {
		stubFor(
				get(urlPathEqualTo("/repos/owner/eclipse-projects/pages"))
						.willReturn(
								okJson(
										"""
												{
												  "url": "https://api.github.com/repos/owner/eclipse-projects/pages",
												  "status": "built",
												  "cname": null,
												  "custom_404": false,
												  "html_url": "https://arlol.github.io/eclipse-projects/",
												  "build_type": "workflow",
												  "source": {
												    "branch": "main",
												    "path": "/"
												  },
												  "public": true,
												  "protected_domain_state": null,
												  "pending_domain_unverified_at": null,
												  "https_enforced": true
												}
												"""
								)
						)
		);

		var pages = client.getPages("owner", "eclipse-projects").orElseThrow();

		assertThat(pages.buildType()).isEqualTo(PagesBuildType.WORKFLOW);
		assertThat(pages.cname()).isNull();
		assertThat(pages.protectedDomainState()).isNull();
		assertThat(pages.pendingDomainUnverifiedAt()).isNull();
		assertThat(pages.httpsCertificate()).isNull();
		assertThat(pages.httpsEnforced()).isTrue();
	}

	// ─── environments
	// ───────────────────────────────────────────────────────────

	@Test
	void createOrUpdateEnvironment_201() throws Exception {
		stubFor(
				put(
						urlEqualTo("/repos/owner/my-repo/environments/prod")
				).willReturn(
						aResponse().withStatus(201)
								.withHeader("Content-Type", "application/json")
								.withBody("""
										{"name": "prod", "wait_timer": 5}
										""")
				)
		);

		var env = client.createOrUpdateEnvironment(
				"owner",
				"my-repo",
				"prod",
				new EnvironmentUpdateRequest(5, null, null, null, null)
		);

		assertThat(env.name()).isEqualTo("prod");
		verify(
				putRequestedFor(
						urlEqualTo("/repos/owner/my-repo/environments/prod")
				).withRequestBody(
						equalToJson(
								"{\"wait_timer\":5, \"deployment_branch_policy\": null}"
						)
				)
		);
	}

	@Test
	void createOrUpdateEnvironment_errorStatus() {
		stubFor(
				put(urlEqualTo("/repos/owner/my-repo/environments/prod"))
						.willReturn(aResponse().withStatus(422))
		);

		assertThatThrownBy(
				() -> client.createOrUpdateEnvironment(
						"owner",
						"my-repo",
						"prod",
						new EnvironmentUpdateRequest(5, null, null, null, null)
				)
		).isInstanceOf(GitHubApiException.class)
				.hasMessageContaining("HTTP 422");
	}

	// ─── deleteRuleset
	// ──────────────────────────────────────────────────────────

	@Test
	void deleteRuleset_204() throws Exception {
		stubFor(
				delete(urlEqualTo("/repos/owner/my-repo/rulesets/7"))
						.willReturn(aResponse().withStatus(204))
		);

		client.deleteRuleset("owner", "my-repo", 7L);

		verify(
				deleteRequestedFor(
						urlEqualTo("/repos/owner/my-repo/rulesets/7")
				)
		);
	}

	@Test
	void deleteRuleset_errorStatus() {
		stubFor(
				delete(urlEqualTo("/repos/owner/my-repo/rulesets/7"))
						.willReturn(aResponse().withStatus(404))
		);

		assertThatThrownBy(() -> client.deleteRuleset("owner", "my-repo", 7L))
				.isInstanceOf(GitHubApiException.class)
				.hasMessageContaining("deleting ruleset 7");
	}

	// ─── updateRepository
	// ──────────────────────────────────────────────────

	@Test
	void updateRepository_singleField() throws Exception {
		stubFor(
				patch(urlEqualTo("/repos/owner/my-repo"))
						.willReturn(okJson(REPO_BASE_JSON))
		);

		client.updateRepository(
				"owner",
				"my-repo",
				RepositoryUpdateRequest.builder()
						.description("New description")
						.build()
		);

		verify(
				patchRequestedFor(urlEqualTo("/repos/owner/my-repo"))
						.withRequestBody(
								equalToJson(
										"{\"description\":\"New description\"}"
								)
						)
		);
	}

	@Test
	void updateRepository_multipleFields() throws Exception {
		stubFor(
				patch(urlEqualTo("/repos/owner/my-repo"))
						.willReturn(okJson(REPO_BASE_JSON))
		);

		client.updateRepository(
				"owner",
				"my-repo",
				RepositoryUpdateRequest.builder()
						.description("New description")
						.hasWiki(true)
						.allowMergeCommit(false)
						.build()
		);

		verify(
				patchRequestedFor(urlEqualTo("/repos/owner/my-repo"))
						.withRequestBody(equalToJson("""
								{
								  "description": "New description",
								  "has_wiki": true,
								  "allow_merge_commit": false
								}
								"""))
		);
	}

	@Test
	void updateRepository_emptyDescription() throws Exception {
		stubFor(
				patch(urlEqualTo("/repos/owner/my-repo"))
						.willReturn(okJson(REPO_BASE_JSON))
		);

		client.updateRepository(
				"owner",
				"my-repo",
				RepositoryUpdateRequest.builder().description("").build()
		);

		verify(
				patchRequestedFor(urlEqualTo("/repos/owner/my-repo"))
						.withRequestBody(equalToJson("{\"description\":\"\"}"))
		);
	}

	@Test
	void updateRepository_errorThrows() {
		stubFor(
				patch(urlEqualTo("/repos/owner/my-repo")).willReturn(
						aResponse().withStatus(422)
								.withHeader("Content-Type", "application/json")
								.withBody("{\"message\":\"Validation Failed\"}")
				)
		);

		assertThatThrownBy(
				() -> client.updateRepository(
						"owner",
						"my-repo",
						RepositoryUpdateRequest.builder()
								.description("desc")
								.build()
				)
		).isInstanceOf(RuntimeException.class).hasMessageContaining("HTTP 422");
	}

	// ─── replaceTopics
	// ──────────────────────────────────────────────────

	@Test
	void replaceTopics_success() throws Exception {
		stubFor(
				put(urlEqualTo("/repos/owner/my-repo/topics"))
						.willReturn(okJson("{\"names\":[\"java\",\"maven\"]}"))
		);

		client.replaceTopics("owner", "my-repo", List.of("java", "maven"));

		verify(
				putRequestedFor(urlEqualTo("/repos/owner/my-repo/topics"))
						.withRequestBody(
								equalToJson("{\"names\":[\"java\",\"maven\"]}")
						)
		);
	}

	@Test
	void replaceTopics_errorThrows() {
		stubFor(
				put(urlEqualTo("/repos/owner/my-repo/topics")).willReturn(
						aResponse().withStatus(422)
								.withHeader("Content-Type", "application/json")
								.withBody("{\"message\":\"Validation Failed\"}")
				)
		);

		assertThatThrownBy(
				() -> client.replaceTopics("owner", "my-repo", List.of("bad"))
		).isInstanceOf(RuntimeException.class).hasMessageContaining("HTTP 422");
	}

	// ─── Organizations
	// ──────────────────────────────────────────────────

	@Test
	void getOrganization_parsesSettings() {
		stubFor(get(urlPathEqualTo("/orgs/my-org")).willReturn(okJson("""
				{
				  "login": "my-org",
				  "description": null,
				  "blog": "https://example.com",
				  "default_repository_permission": "read",
				  "members_can_create_repositories": true,
				  "members_can_fork_private_repositories": false,
				  "web_commit_signoff_required": true,
				  "two_factor_requirement_enabled": true
				}
				""")));

		OrganizationResponse org = client.getOrganization("my-org")
				.orElseThrow();

		assertThat(org.login()).isEqualTo("my-org");
		assertThat(org.description()).isNull();
		assertThat(org.blog()).isEqualTo("https://example.com");
		assertThat(org.webCommitSignoffRequired()).isTrue();
		assertThat(org.twoFactorRequirementEnabled()).isTrue();
	}

	@Test
	void getOrganization_missingIsEmpty() {
		stubFor(
				get(urlPathEqualTo("/orgs/nope"))
						.willReturn(aResponse().withStatus(404))
		);

		assertThat(client.getOrganization("nope")).isEmpty();
	}

	@Test
	void updateOrganization_sendsOnlySetFields() {
		stubFor(
				patch(urlPathEqualTo("/orgs/my-org"))
						.willReturn(PatchResponse.applyingToOrganization())
		);

		client.updateOrganization(
				"my-org",
				OrganizationUpdateRequest.builder()
						.description("new")
						.membersCanCreatePages(false)
						.build()
		);

		verify(
				patchRequestedFor(urlPathEqualTo("/orgs/my-org"))
						.withRequestBody(
								equalToJson(
										"""
												{"description":"new","members_can_create_pages":false}"""
								)
						)
		);
	}

	@Test
	void getOrgActionsPermissions_parses() {
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/actions/permissions"))
						.willReturn(okJson("""
								{
								  "enabled_repositories": "all",
								  "allowed_actions": "selected",
								  "sha_pinning_required": false
								}
								"""))
		);

		OrgActionsPermissionsResponse permissions = client
				.getOrgActionsPermissions("my-org");

		assertThat(permissions.enabledRepositories())
				.isEqualTo(ActionsEnabledRepositories.ALL);
		assertThat(permissions.allowedActions())
				.isEqualTo(AllowedActions.SELECTED);
		assertThat(permissions.shaPinningRequired()).isFalse();
	}

	@Test
	void getOrgSelectedActions_parses() {
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/my-org/actions/permissions/selected-actions"
						)
				).willReturn(okJson("""
						{
						  "github_owned_allowed": true,
						  "verified_allowed": false,
						  "patterns_allowed": ["my-org/*"]
						}
						"""))
		);

		SelectedActions selected = client.getOrgSelectedActions("my-org");

		assertThat(selected.githubOwnedAllowed()).isTrue();
		assertThat(selected.verifiedAllowed()).isFalse();
		assertThat(selected.patternsAllowed()).containsExactly("my-org/*");
	}

	@Test
	void getOrgWorkflowPermissions_parses() {
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/actions/permissions/workflow"))
						.willReturn(okJson("""
								{
								  "default_workflow_permissions": "read",
								  "can_approve_pull_request_reviews": false
								}
								"""))
		);

		WorkflowPermissions permissions = client
				.getOrgWorkflowPermissions("my-org");

		assertThat(permissions.defaultWorkflowPermissions())
				.isEqualTo(WorkflowPermissions.DefaultWorkflowPermissions.READ);
		assertThat(permissions.canApprovePullRequestReviews()).isFalse();
	}

	@Test
	void getOrgSecrets_parsesVisibility() {
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/actions/secrets")).willReturn(
						okJson(
								"""
										{
										  "total_count": 2,
										  "secrets": [
										    {"name":"PAT","created_at":"2026-01-01T00:00:00Z","updated_at":"2026-01-02T00:00:00Z","visibility":"selected"},
										    {"name":"NPM","created_at":"2026-01-01T00:00:00Z","updated_at":"2026-01-02T00:00:00Z","visibility":"all"}
										  ]
										}
										"""
						)
				)
		);

		List<OrgSecretResponse> secrets = client
				.getOrgSecrets("my-org", SecretStore.ACTIONS);

		assertThat(secrets).extracting(OrgSecretResponse::name)
				.containsExactly("PAT", "NPM");
		assertThat(secrets.getFirst().visibility())
				.isEqualTo(SecretVisibility.SELECTED);
	}

	@Test
	void createOrUpdateOrgSecret_sendsVisibilityAndRepositoryIds() {
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/actions/secrets/public-key"))
						.willReturn(
								okJson(
										"""
												{"key_id":"1","key":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="}
												"""
								)
						)
		);
		stubFor(
				put(urlPathEqualTo("/orgs/my-org/actions/secrets/PAT"))
						.willReturn(aResponse().withStatus(204))
		);

		client.createOrUpdateOrgSecret(
				"my-org",
				SecretStore.ACTIONS,
				"PAT",
				"value",
				SecretVisibility.SELECTED,
				List.of(1L, 2L)
		);

		verify(
				putRequestedFor(
						urlPathEqualTo("/orgs/my-org/actions/secrets/PAT")
				).withRequestBody(
						matchingJsonPath("$.visibility", equalTo("selected"))
				)
						.withRequestBody(
								matchingJsonPath(
										"$.selected_repository_ids[1]",
										equalTo("2")
								)
						)
		);
	}

	// ─── Deployment branch policies, users and teams
	// ────────────────────────────────────────────────────────

	@Test
	void getDeploymentBranchPolicies_parsesTypeAndName() {
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/owner/my-repo/environments/prod/deployment-branch-policies"
						)
				).willReturn(okJson("""
						{"total_count": 2, "branch_policies": [
						  {"id": 1, "name": "release/*", "type": "branch"},
						  {"id": 2, "name": "v*", "type": "tag"}
						]}
						"""))
		);

		var policies = client
				.getDeploymentBranchPolicies("owner", "my-repo", "prod");

		assertThat(policies).extracting(DeploymentBranchPolicyResponse::type)
				.containsExactly(BranchPolicyType.BRANCH, BranchPolicyType.TAG);
		assertThat(policies).extracting(DeploymentBranchPolicyResponse::id)
				.containsExactly(1L, 2L);
	}

	@Test
	void createDeploymentBranchPolicy_postsNameAndType() {
		stubFor(
				post(
						urlPathEqualTo(
								"/repos/owner/my-repo/environments/prod/deployment-branch-policies"
						)
				).willReturn(okJson("""
						{"id": 3, "name": "v*", "type": "tag"}
						"""))
		);

		var created = client.createDeploymentBranchPolicy(
				"owner",
				"my-repo",
				"prod",
				new DeploymentBranchPolicyRequest("v*", BranchPolicyType.TAG)
		);

		assertThat(created.id()).isEqualTo(3L);
		verify(
				postRequestedFor(
						urlPathEqualTo(
								"/repos/owner/my-repo/environments/prod/deployment-branch-policies"
						)
				).withRequestBody(equalToJson("""
						{"name": "v*", "type": "tag"}
						"""))
		);
	}

	@Test
	void deleteDeploymentBranchPolicy_expects204() {
		stubFor(
				delete(
						urlPathEqualTo(
								"/repos/owner/my-repo/environments/prod/deployment-branch-policies/3"
						)
				).willReturn(aResponse().withStatus(204))
		);

		assertThatCode(
				() -> client.deleteDeploymentBranchPolicy(
						"owner",
						"my-repo",
						"prod",
						3
				)
		).doesNotThrowAnyException();
		verify(
				deleteRequestedFor(
						urlPathEqualTo(
								"/repos/owner/my-repo/environments/prod/deployment-branch-policies/3"
						)
				)
		);
	}

	@Test
	void getUserId_readsTheId_andNamesAMissingUser() {
		stubFor(
				get(urlPathEqualTo("/users/alice")).willReturn(
						okJson("{\"login\": \"alice\", \"id\": 42}")
				)
		);
		stubFor(
				get(urlPathEqualTo("/users/nobody"))
						.willReturn(aResponse().withStatus(404))
		);

		assertThat(client.getUserId("alice")).isEqualTo(42L);
		assertThatThrownBy(() -> client.getUserId("nobody"))
				.isInstanceOf(GitHubApiException.class)
				.hasMessage("no user nobody");
	}

	@Test
	void getTeam_readsTheTeam_andIsEmptyWhenMissing() {
		stubFor(
				get(urlPathEqualTo("/orgs/owner/teams/ops")).willReturn(
						okJson(
								"""
										{"id": 7, "name": "Ops", "slug": "ops", "privacy": "closed",
										 "notification_setting": "notifications_enabled",
										 "permission": "pull", "parent": null}
										"""
						)
				)
		);
		stubFor(
				get(urlPathEqualTo("/orgs/owner/teams/none"))
						.willReturn(aResponse().withStatus(404))
		);

		assertThat(client.getTeam("owner", "ops")).get()
				.extracting(TeamResponse::privacy)
				.isEqualTo(TeamResponse.Privacy.CLOSED);
		assertThat(client.getTeamId("owner", "ops")).isEqualTo(7L);
		assertThat(client.getTeam("owner", "none")).isEmpty();
		assertThatThrownBy(() -> client.getTeamId("owner", "none"))
				.hasMessage("no team none in owner");
	}

	@Test
	void updateEnvironment_writesANullPolicyAndEveryReviewer() {
		stubFor(
				put(urlPathEqualTo("/repos/owner/my-repo/environments/prod"))
						.willReturn(okJson("{\"name\": \"prod\"}"))
		);

		client.updateEnvironment(
				"owner",
				"my-repo",
				"prod",
				new EnvironmentUpdateRequest(
						0,
						true,
						null,
						List.of(
								new EnvironmentUpdateRequest.Reviewer(
										EnvironmentReviewerType.USER,
										42
								)
						),
						null
				)
		);

		verify(
				putRequestedFor(
						urlPathEqualTo("/repos/owner/my-repo/environments/prod")
				).withRequestBody(equalToJson("""
						{"wait_timer": 0, "prevent_self_review": true,
						 "reviewers": [{"type": "User", "id": 42}],
						 "deployment_branch_policy": null}
						"""))
		);
	}

	// ─── Autolinks
	// ──────────────────────────────────────────────────────────

	/**
	 * GitHub documents no pages for this listing; if it has any, they count.
	 */
	@Test
	void getAutolinks_followsTheNextPage() {
		String path = "/repos/owner/repo/autolinks";
		stubFor(
				get(urlEqualTo(path)).willReturn(
						okJson(
								"""
										[{"id": 1, "key_prefix": "A-", "url_template": "https://a.example.com/<num>", "is_alphanumeric": true}]
										"""
						).withHeader(
								"Link",
								"<" + baseUrl + path + "?page=2>; rel=\"next\""
						)
				)
		);
		stubFor(
				get(urlEqualTo(path + "?page=2")).willReturn(
						okJson(
								"""
										[{"id": 2, "key_prefix": "B-", "url_template": "https://b.example.com/<num>", "is_alphanumeric": false}]
										"""
						)
				)
		);

		assertThat(client.getAutolinks(new RepoRef("owner", "repo")))
				.containsExactly(
						new AutolinkResponse(
								1,
								"A-",
								"https://a.example.com/<num>",
								true
						),
						new AutolinkResponse(
								2,
								"B-",
								"https://b.example.com/<num>",
								false
						)
				);
	}

	// ─── Actions policies
	// ──────────────────────────────────────────────────────────

	@Test
	void listActionsPolicies_readsPastTheFirstHundred() {
		String path = "/repos/owner/repo/actions/policies?per_page=100&has_parents=false";
		stubFor(
				get(urlEqualTo(path)).willReturn(
						okJson(
								"""
										{"total_count": 2, "policies": [{"id": 1, "name": "a", "enforcement": "active", "source_type": "Repository"}]}
										"""
						).withHeader(
								"Link",
								"<" + baseUrl + path + "&page=2>; rel=\"next\""
						)
				)
		);
		stubFor(
				get(urlEqualTo(path + "&page=2")).willReturn(
						okJson(
								"""
										{"total_count": 2, "policies": [{"id": 2, "name": "b", "enforcement": "active", "source_type": "Repository"}]}
										"""
						)
				)
		);

		assertThat(client.listActionsPolicies(new RepoRef("owner", "repo")))
				.extracting(ActionsPolicyResponse::name)
				.containsExactly("a", "b");
	}

	// ─── Labels
	// ──────────────────────────────────────────────────────────

	@Test
	void getLabels_readsPastTheFirstHundred() {
		String path = "/repos/owner/repo/labels?per_page=100";
		stubFor(
				get(urlEqualTo(path)).willReturn(
						okJson(labels(0, 100)).withHeader(
								"Link",
								"<" + baseUrl + path
										+ "&page=2>; rel=\"next\", <" + baseUrl
										+ path + "&page=2>; rel=\"last\""
						)
				)
		);
		stubFor(
				get(urlEqualTo(path + "&page=2"))
						.willReturn(okJson(labels(100, 130)))
		);

		assertThat(client.getLabels(new RepoRef("owner", "repo")))
				.extracting(LabelResponse::name)
				.hasSize(130)
				.contains("label 0", "label 129");
	}

	private static String labels(int from, int to) {
		return IntStream.range(from, to)
				.mapToObj(
						i -> "{\"name\": \"label " + i
								+ "\", \"color\": \"ededed\", \"description\": null}"
				)
				.collect(Collectors.joining(",", "[", "]"));
	}

	/** As GitHub's own {@code url} of such labels has them, slash aside. */
	@ParameterizedTest
	@CsvSource(
		{ "bug,bug", "good first issue,good%20first%20issue",
				"kind/bug,kind%2Fbug", "area: a+b,area%3A%20a%2Bb",
				"100%,100%25", "c#?,c%23%3F",
				"\uD83D\uDC1B é,%F0%9F%90%9B%20%C3%A9" }
	)
	void updateLabel_encodesTheName(String name, String inPath) {
		String path = "/repos/owner/repo/labels/" + inPath;
		stubFor(patch(urlEqualTo(path)).willReturn(okJson("""
				{"name": "any", "color": "ededed", "description": null}
				""")));

		client.updateLabel(
				new RepoRef("owner", "repo"),
				name,
				new LabelUpdateRequest(null, "ededed", null, null)
		);

		verify(
				patchRequestedFor(urlEqualTo(path))
						.withRequestBody(equalToJson("{\"color\": \"ededed\"}"))
		);
	}

	/** Whatever name a config or GitHub holds, one with a slash included. */
	@ParameterizedTest
	@MethodSource
	void aNameIsEncodedInThePath(String path, Consumer<GitHubClient> request) {
		stubFor(any(anyUrl()).willReturn(aResponse().withStatus(400)));

		assertThatThrownBy(() -> request.accept(client))
				.isInstanceOf(GitHubApiException.class);

		verify(1, anyRequestedFor(anyUrl()));
		verify(1, anyRequestedFor(urlEqualTo(path)));
	}

	static Stream<Arguments> aNameIsEncodedInThePath() {
		String name = "a b/c";
		var variable = new VariableRequest(name, "v");
		var secret = new SecretRequest("v", "1");
		var ref = new RepoRef("o", "r");
		return Stream.of(
				request(
						"/repos/a%20b%2Fc/a%20b%2Fc/branches?per_page=100&protected=false",
						c -> c.getBranches(name, name)
				),
				request(
						"/orgs/a%20b%2Fc/repos?per_page=100&type=all",
						c -> c.listOrgRepos(name)
				),
				request(
						"/orgs/a%20b%2Fc/teams?per_page=100",
						c -> c.listOrgTeams(name)
				),
				request("/users/a%20b%2Fc", c -> c.getUserId(name)),
				request(
						"/orgs/o/actions/variables/a%20b%2Fc",
						c -> c.updateOrgVariable(
								"o",
								SecretStore.ACTIONS,
								new OrgVariableRequest(
										name,
										"v",
										SecretVisibility.ALL,
										null
								)
						)
				),
				request(
						"/orgs/o/properties/schema/a%20b%2Fc",
						c -> c.putOrgCustomProperty(
								"o",
								name,
								new CustomPropertyRequest(
										"string",
										false,
										null,
										null,
										null,
										null,
										null,
										null
								)
						)
				),
				request(
						"/repos/o/r/collaborators/a%20b%2Fc",
						c -> c.addCollaborator("o", "r", name, "push")
				),
				request(
						"/repos/o/r/collaborators/a%20b%2Fc/permission",
						c -> c.getCollaboratorPermission("o", "r", name)
				),
				request(
						"/orgs/a%20b%2Fc/teams/a%20b%2Fc/repos/a%20b%2Fc/a%20b%2Fc",
						c -> c.setTeamRepositoryPermission(
								name,
								name,
								name,
								name,
								"push"
						)
				),
				request(
						"/orgs/a%20b%2Fc/teams/a%20b%2Fc/repos/a%20b%2Fc/a%20b%2Fc",
						c -> c.getTeamRepositoryRole(
								name,
								new RepoRef(name, name)
						)
				),
				request("/orgs/o/teams/a%20b%2Fc", c -> c.getTeam("o", name)),
				request(
						"/orgs/o/teams/a%20b%2Fc/memberships/a%20b%2Fc",
						c -> c.setTeamMembership("o", name, name, "member")
				),
				request(
						"/orgs/o/teams/a%20b%2Fc/memberships/a%20b%2Fc",
						c -> c.removeTeamMembership("o", name, name)
				),
				request(
						"/orgs/o/memberships/a%20b%2Fc",
						c -> c.setOrgMembership("o", name, "member")
				),
				request(
						"/repos/o/r/branches/a%20b%2Fc/protection",
						c -> c.deleteBranchProtection("o", "r", name)
				),
				request(
						"/repos/o/r/environments/a%20b%2Fc",
						c -> c.deleteEnvironment("o", "r", name)
				),
				request(
						"/repos/o/r/environments/a%20b%2Fc/secrets?per_page=100",
						c -> c.getEnvironmentSecrets("o", "r", name)
				),
				request(
						"/repos/o/r/environments/a%20b%2Fc/secrets/a%20b%2Fc",
						c -> c.createOrUpdateEnvironmentSecret(
								"o",
								"r",
								name,
								name,
								secret
						)
				),
				request(
						"/repos/o/r/environments/a%20b%2Fc/variables/a%20b%2Fc",
						c -> c.updateEnvironmentVariable(
								"o",
								"r",
								name,
								variable
						)
				)
		);
	}

	private static Arguments request(
			String path,
			Consumer<GitHubClient> request
	) {
		return Arguments.of(path, request);
	}

	// ─── Webhooks
	// ──────────────────────────────────────────────────────────

	@Test
	void getRepoWebhooks_readsTheConfigAndUpdatedAt() {
		stubFor(
				get(urlPathEqualTo("/repos/owner/repo/hooks")).willReturn(
						okJson(
								"""
										[
										  {
										    "id": 7,
										    "name": "web",
										    "active": false,
										    "events": ["push", "release"],
										    "config": {"url": "https://example.com/hook", "content_type": "json", "insecure_ssl": "1", "secret": "********"},
										    "updated_at": "2024-06-01T00:00:00Z"
										  }
										]
										"""
						)
				)
		);

		List<WebhookResponse> hooks = client.getRepoWebhooks("owner", "repo");

		assertThat(hooks).singleElement().satisfies(hook -> {
			assertThat(hook.id()).isEqualTo(7);
			assertThat(hook.active()).isFalse();
			assertThat(hook.events()).containsExactly("push", "release");
			assertThat(hook.config().url())
					.isEqualTo("https://example.com/hook");
			assertThat(hook.config().contentType()).isEqualTo("json");
			assertThat(hook.config().insecureSsl()).isEqualTo("1");
			assertThat(hook.config().secret()).isEqualTo("********");
			assertThat(hook.updatedAt()).isEqualTo("2024-06-01T00:00:00Z");
		});
	}

	@Test
	void getOrgWebhooks_failsWithTheStatus() {
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/hooks"))
						.willReturn(aResponse().withStatus(403))
		);

		assertThatThrownBy(() -> client.getOrgWebhooks("my-org"))
				.isInstanceOf(GitHubApiException.class)
				.hasMessageContaining("HTTP 403")
				.hasMessageContaining("webhooks on my-org");
	}

	@Test
	void createRepoWebhook_postsTheBodyAndReadsTheHookBack() {
		stubFor(
				post(urlPathEqualTo("/repos/owner/repo/hooks")).willReturn(
						aResponse().withStatus(201)
								.withBody(
										"""
												{"id": 8, "name": "web", "active": true, "events": ["push"],
												 "config": {"url": "https://example.com/hook"},
												 "updated_at": "t"}
												"""
								)
				)
		);

		WebhookResponse created = client.createRepoWebhook(
				"owner",
				"repo",
				new WebhookRequest(
						"web",
						new WebhookRequest.Config(
								"https://example.com/hook",
								"json",
								null,
								"0"
						),
						List.of("push"),
						true
				)
		);

		assertThat(created.id()).isEqualTo(8);
		verify(
				postRequestedFor(urlPathEqualTo("/repos/owner/repo/hooks"))
						.withRequestBody(
								equalToJson(
										"""
												{"name": "web",
												 "config": {"url": "https://example.com/hook", "content_type": "json", "insecure_ssl": "0"},
												 "events": ["push"], "active": true}
												"""
								)
						)
		);
	}

	@Test
	void updateOrgWebhook_failsWithTheStatus() {
		stubFor(
				patch(urlPathEqualTo("/orgs/my-org/hooks/9")).willReturn(
						aResponse().withStatus(422).withBody("nope")
				)
		);

		assertThatThrownBy(
				() -> client.updateOrgWebhook(
						"my-org",
						9,
						new WebhookRequest(
								null,
								new WebhookRequest.Config(
										"https://example.com/hook",
										"form",
										null,
										"0"
								),
								List.of("push"),
								true
						)
				)
		).isInstanceOf(GitHubApiException.class)
				.hasMessageContaining("HTTP 422 updating webhook 9 on my-org");
	}

	@Test
	void deleteRepoWebhook_acceptsOnly204() {
		stubFor(
				delete(urlPathEqualTo("/repos/owner/repo/hooks/7"))
						.willReturn(aResponse().withStatus(204))
		);
		stubFor(
				delete(urlPathEqualTo("/orgs/my-org/hooks/9"))
						.willReturn(aResponse().withStatus(404))
		);

		assertThatCode(() -> client.deleteRepoWebhook("owner", "repo", 7))
				.doesNotThrowAnyException();
		verify(deleteRequestedFor(urlPathEqualTo("/repos/owner/repo/hooks/7")));
		assertThatThrownBy(() -> client.deleteOrgWebhook("my-org", 9))
				.isInstanceOf(GitHubApiException.class)
				.hasMessageContaining("HTTP 404 deleting webhook 9 on my-org");
	}

	@Test
	void deleteSecrets_acceptOnly204() {
		stubFor(
				delete(urlPathEqualTo("/repos/owner/repo/actions/secrets/A"))
						.willReturn(aResponse().withStatus(204))
		);
		stubFor(
				delete(
						urlPathEqualTo(
								"/repos/owner/repo/environments/prod/secrets/B"
						)
				).willReturn(aResponse().withStatus(204))
		);
		stubFor(
				delete(urlPathEqualTo("/orgs/my-org/actions/secrets/C"))
						.willReturn(aResponse().withStatus(404))
		);

		assertThatCode(() -> client.deleteActionSecret("owner", "repo", "A"))
				.doesNotThrowAnyException();
		assertThatCode(
				() -> client
						.deleteEnvironmentSecret("owner", "repo", "prod", "B")
		).doesNotThrowAnyException();
		assertThatThrownBy(
				() -> client.deleteOrgSecret("my-org", SecretStore.ACTIONS, "C")
		).isInstanceOf(GitHubApiException.class)
				.hasMessageContaining(
						"HTTP 404 deleting org Actions secret C on my-org"
				);
	}

}
