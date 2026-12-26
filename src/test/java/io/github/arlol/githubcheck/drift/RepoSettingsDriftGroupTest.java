package io.github.arlol.githubcheck.drift;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.findAll;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.RepositoryDetailsResponse;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;

@ExtendWith(LoopbackWireMock.class)
class RepoSettingsDriftGroupTest {

	private static final ObjectMapper MAPPER = new ObjectMapper()
			.setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
			.configure(
					DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
					false
			);

	private static RepositoryDetailsResponse parseDetails(String json) {
		try {
			return MAPPER.readValue(json, RepositoryDetailsResponse.class);
		} catch (Exception e) {
			throw new RuntimeException(e);
		}
	}

	private static final String BASE_DETAILS_JSON = """
			{
				"description": "A great project",
				"homepage": "",
				"has_issues": true,
				"has_projects": true,
				"has_wiki": true,
				"has_discussions": false,
				"has_pull_requests": true,
				"pull_request_creation_policy": "all",
				"is_template": false,
				"allow_forking": true,
				"web_commit_signoff_required": false,
				"default_branch": "main",
				"topics": [],
				"allow_merge_commit": true,
				"allow_squash_merge": true,
				"allow_rebase_merge": true,
				"allow_update_branch": false,
				"allow_auto_merge": false,
				"delete_branch_on_merge": false,
				"squash_merge_commit_title": "COMMIT_OR_PR_TITLE",
				"squash_merge_commit_message": "COMMIT_MESSAGES",
				"merge_commit_title": "MERGE_MESSAGE",
				"merge_commit_message": "PR_TITLE",
				"visibility": "public",
				"archived": false
			}
			""";

	private Drifty.Repository desired(String description) {
		return Desired.repository("repo")
				.withDescription(description)
				.withVisibility(Drifty.Visibility.PUBLIC)
				.withDefaultBranch("main")
				.withHasIssues(true)
				.withHasProjects(true)
				.withHasWiki(true)
				.withHasDiscussions(false)
				.withHasPullRequests(true)
				.withPullRequestCreationPolicy(
						Drifty.PullRequestCreationPolicy.ALL
				)
				.withIsTemplate(false)
				.withAllowForking(true)
				.withWebCommitSignoffRequired(false)
				.withAllowMergeCommit(true)
				.withAllowSquashMerge(true)
				.withAllowRebaseMerge(true)
				.withAllowAutoMerge(false)
				.withAllowUpdateBranch(false)
				.withDeleteBranchOnMerge(false)
				.withSquashMergeCommitTitle(
						Drifty.SquashMergeCommitTitle.COMMIT_OR_PR_TITLE
				)
				.withSquashMergeCommitMessage(
						Drifty.SquashMergeCommitMessage.COMMIT_MESSAGES
				)
				.withMergeCommitTitle(Drifty.MergeCommitTitle.MERGE_MESSAGE)
				.withMergeCommitMessage(Drifty.MergeCommitMessage.PR_TITLE);
	}

	private Drifty.Repository desiredFull() {
		return desired("A great project");
	}

	private RepoSettingsDriftGroup group(
			Drifty.Repository desired,
			RepositoryDetailsResponse actual
	) {
		return new RepoSettingsDriftGroup(
				desired,
				ActualTypes.repository(actual),
				null,
				new RepoRef("owner", "repo")
		);
	}

	@Test
	void noDrift_allSettingsMatch() {
		var items = group(desiredFull(), parseDetails(BASE_DETAILS_JSON))
				.detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();
		assertThat(items).isEmpty();
	}

	@Test
	void detectsDescriptionMismatch() {
		var items = group(
				desired("Desired description"),
				parseDetails(BASE_DETAILS_JSON)
		).detect().stream().flatMap(f -> f.items().stream()).toList();
		assertThat(items).hasSize(1);
		assertThat(items.getFirst())
				.isInstanceOf(DriftItem.FieldMismatch.class);
		var mismatch = (DriftItem.FieldMismatch) items.getFirst();
		assertThat(mismatch.path()).isEqualTo("repo_settings.description");
		assertThat(mismatch.wanted()).isEqualTo("Desired description");
		assertThat(mismatch.got()).isEqualTo("A great project");
	}

	@Test
	void detectsVisibilityMismatch() {
		var desired = desiredFull().withVisibility(Drifty.Visibility.PRIVATE);
		var items = group(desired, parseDetails(BASE_DETAILS_JSON)).detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();
		assertThat(items).hasSize(1);
		assertThat(items.getFirst())
				.isInstanceOf(DriftItem.FieldMismatch.class);
		var mismatch = (DriftItem.FieldMismatch) items.getFirst();
		assertThat(mismatch.path()).isEqualTo("repo_settings.visibility");
	}

	@Test
	void detectsDefaultBranchMismatch() {
		var desired = desiredFull().withDefaultBranch("develop");
		var items = group(desired, parseDetails(BASE_DETAILS_JSON)).detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();
		assertThat(items).hasSize(1);
		var mismatch = (DriftItem.FieldMismatch) items.getFirst();
		assertThat(mismatch.path()).isEqualTo("repo_settings.default_branch");
	}

	@Test
	void nullDescriptionHandledAsEmpty() {
		var json = """
				{
					"description": null,
					"homepage": "",
					"has_issues": true,
					"has_projects": true,
					"has_wiki": true,
					"has_discussions": false,
					"is_template": false,
					"allow_forking": true,
					"web_commit_signoff_required": false,
					"default_branch": "main",
					"topics": [],
					"allow_merge_commit": true,
					"allow_squash_merge": true,
					"allow_rebase_merge": true,
					"allow_update_branch": false,
					"allow_auto_merge": false,
					"delete_branch_on_merge": false,
					"squash_merge_commit_title": "COMMIT_OR_PR_TITLE",
					"squash_merge_commit_message": "COMMIT_MESSAGES",
					"merge_commit_title": "MERGE_MESSAGE",
					"merge_commit_message": "PR_TITLE",
					"visibility": "public",
					"archived": false
				}
				""";
		var desired = Desired.repository("repo").withDescription("");
		var items = new RepoSettingsDriftGroup(
				desired,
				ActualTypes.repository(parseDetails(json)),
				null,
				new RepoRef("owner", "repo")
		).detect().stream().flatMap(f -> f.items().stream()).toList();
		assertThat(items).isEmpty();
	}

	@Test
	void nullHomepageHandledAsEmpty() {
		var json = """
				{
					"description": "",
					"homepage": null,
					"has_issues": true,
					"has_projects": true,
					"has_wiki": true,
					"has_discussions": false,
					"is_template": false,
					"allow_forking": true,
					"web_commit_signoff_required": false,
					"default_branch": "main",
					"topics": [],
					"allow_merge_commit": true,
					"allow_squash_merge": true,
					"allow_rebase_merge": true,
					"allow_update_branch": false,
					"allow_auto_merge": false,
					"delete_branch_on_merge": false,
					"squash_merge_commit_title": "COMMIT_OR_PR_TITLE",
					"squash_merge_commit_message": "COMMIT_MESSAGES",
					"merge_commit_title": "MERGE_MESSAGE",
					"merge_commit_message": "PR_TITLE",
					"visibility": "public",
					"archived": false
				}
				""";
		var desired = Desired.repository("repo").withHomepageUrl("");
		var items = new RepoSettingsDriftGroup(
				desired,
				ActualTypes.repository(parseDetails(json)),
				null,
				new RepoRef("owner", "repo")
		).detect().stream().flatMap(f -> f.items().stream()).toList();
		assertThat(items).isEmpty();
	}

	@Test
	void detectsHasIssuesMismatch() {
		var desired = desiredFull().withHasIssues(false);
		var items = group(desired, parseDetails(BASE_DETAILS_JSON)).detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();
		assertThat(items).hasSize(1);
		var mismatch = (DriftItem.FieldMismatch) items.getFirst();
		assertThat(mismatch.path()).isEqualTo("repo_settings.has_issues");
	}

	@Test
	void allowForkingIgnoredForUserOwnedRepo() {
		var json = """
				{
					"owner": {"login": "user1", "type": "User"},
					"description": "A great project",
					"homepage": "",
					"has_issues": true,
					"has_projects": true,
					"has_wiki": true,
					"has_discussions": false,
					"is_template": false,
					"allow_forking": false,
					"web_commit_signoff_required": false,
					"default_branch": "main",
					"topics": [],
					"allow_merge_commit": true,
					"allow_squash_merge": true,
					"allow_rebase_merge": true,
					"allow_update_branch": false,
					"allow_auto_merge": false,
					"delete_branch_on_merge": false,
					"squash_merge_commit_title": "COMMIT_OR_PR_TITLE",
					"squash_merge_commit_message": "COMMIT_MESSAGES",
					"merge_commit_title": "MERGE_MESSAGE",
					"merge_commit_message": "PR_TITLE",
					"visibility": "public",
					"archived": false
				}
				""";
		// desired has allowForking=true but actual has false; no drift expected
		// for user-owned repos
		var items = group(desiredFull(), parseDetails(json)).detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();
		assertThat(items).isEmpty();
	}

	@Test
	void whatIsClosedIsComparedOnlyWhereDeclared() {
		var json = """
				{
					"owner": {"login": "myorg", "type": "Organization"},
					"description": "A great project",
					"homepage": "",
					"has_issues": true,
					"has_projects": true,
					"has_wiki": true,
					"has_discussions": false,
					"is_template": false,
					"allow_forking": false,
					"pull_request_creation_policy": "collaborators_only",
					"web_commit_signoff_required": false,
					"default_branch": "main",
					"topics": [],
					"allow_merge_commit": true,
					"allow_squash_merge": true,
					"allow_rebase_merge": true,
					"allow_update_branch": false,
					"allow_auto_merge": false,
					"delete_branch_on_merge": false,
					"squash_merge_commit_title": "COMMIT_OR_PR_TITLE",
					"squash_merge_commit_message": "COMMIT_MESSAGES",
					"merge_commit_title": "MERGE_MESSAGE",
					"merge_commit_message": "PR_TITLE",
					"visibility": "public",
					"archived": false
				}
				""";
		assertThat(
				group(
						desiredFull().withAllowForking(null)
								.withPullRequestCreationPolicy(null),
						parseDetails(json)
				).detect().getFirst().items()
		).isEmpty();

		assertThat(
				group(
						desiredFull().withAllowForking(true)
								.withPullRequestCreationPolicy(
										Drifty.PullRequestCreationPolicy.ALL
								),
						parseDetails(json)
				).detect().getFirst().items()
		).extracting(DriftItem::path)
				.containsExactly(
						"repo_settings.pull_request_creation_policy",
						"repo_settings.allow_forking"
				);
	}

	@Test
	void detectsMultipleFieldMismatches() {
		var desired = desiredFull().withDescription("New description")
				.withHasIssues(false)
				.withHasProjects(false);
		var items = group(desired, parseDetails(BASE_DETAILS_JSON)).detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();
		assertThat(items).hasSize(3);
		assertThat(items).allMatch(i -> i instanceof DriftItem.FieldMismatch);
		assertThat(items.stream().map(DriftItem::path))
				.containsExactlyInAnyOrder(
						"repo_settings.description",
						"repo_settings.has_issues",
						"repo_settings.has_projects"
				);
	}

	/**
	 * The policy is compared while pull requests are off, as the squash commit
	 * title is while squash merging is. The two go out in one PATCH and a
	 * second check finds nothing.
	 */
	@Test
	void pullRequestsTurnedOffWithAPolicyDeclaredConverge(
			WireMockRuntimeInfo wm
	) throws Exception {
		stubFor(
				patch(urlPathEqualTo("/repos/owner/repo"))
						.willReturn(PatchResponse.applyingToRepository())
		);
		var desired = Desired.repository("repo")
				.withHasPullRequests(false)
				.withPullRequestCreationPolicy(
						Drifty.PullRequestCreationPolicy.COLLABORATORS_ONLY
				);
		var group = new RepoSettingsDriftGroup(
				desired,
				ActualTypes.repository(parseDetails(PatchResponse.REPOSITORY)),
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				new RepoRef("owner", "repo")
		);

		DriftFix fix = group.detect().getFirst();

		assertThat(fix.items()).containsExactly(
				new DriftItem.FieldMismatch(
						"repo_settings.has_pull_requests",
						false,
						true
				),
				new DriftItem.FieldMismatch(
						"repo_settings.pull_request_creation_policy",
						"collaborators_only",
						"all"
				)
		);
		assertThat(fix.fix().execute().unfixedItems()).isEmpty();
		List<LoggedRequest> requests = findAll(
				patchRequestedFor(urlPathEqualTo("/repos/owner/repo"))
		);
		assertThat(requests).hasSize(1);
		ObjectNode sent = body(requests.getFirst());
		assertThat(sent).isEqualTo(
				MAPPER.createObjectNode()
						.put("has_pull_requests", false)
						.put(
								"pull_request_creation_policy",
								"collaborators_only"
						)
		);
		ObjectNode after = (ObjectNode) MAPPER
				.readTree(PatchResponse.REPOSITORY);
		after.setAll(sent);
		assertThat(group(desired, parseDetails(after.toString())).detect())
				.flatMap(DriftFix::items)
				.isEmpty();
	}

	/**
	 * GitHub's spec makes both fields optional. A missing one is unknown, so it
	 * is no drift whichever value the config wants.
	 */
	@Test
	void pullRequestSettingsGitHubLeavesOutAreNoDrift() throws Exception {
		ObjectNode answer = (ObjectNode) MAPPER.readTree(BASE_DETAILS_JSON);
		answer.remove(
				List.of("has_pull_requests", "pull_request_creation_policy")
		);
		var details = parseDetails(answer.toString());
		var restricted = desiredFull().withHasPullRequests(false)
				.withPullRequestCreationPolicy(
						Drifty.PullRequestCreationPolicy.COLLABORATORS_ONLY
				);

		assertThat(group(desiredFull(), details).detect())
				.flatMap(DriftFix::items)
				.isEmpty();
		assertThat(group(restricted, details).detect()).flatMap(DriftFix::items)
				.isEmpty();
	}

	/**
	 * Every field of {@link #BASE_DETAILS_JSON} at the opposite value, under an
	 * organization so {@code allow_forking} is compared too. Kept apart from
	 * the base fixture rather than derived from it: the point is that the rows
	 * of the table each name a different wire field, which a fixture generated
	 * by flipping the base would not test.
	 */
	private static final String ALL_DRIFTED_DETAILS_JSON = """
			{
				"owner": {"login": "myorg", "type": "Organization"},
				"description": "stale",
				"homepage": "https://stale.example",
				"has_issues": false,
				"has_projects": false,
				"has_wiki": false,
				"has_discussions": true,
				"has_pull_requests": false,
				"pull_request_creation_policy": "collaborators_only",
				"is_template": true,
				"allow_forking": false,
				"web_commit_signoff_required": true,
				"default_branch": "master",
				"topics": [],
				"allow_merge_commit": false,
				"allow_squash_merge": false,
				"allow_rebase_merge": false,
				"allow_update_branch": true,
				"allow_auto_merge": true,
				"delete_branch_on_merge": true,
				"squash_merge_commit_title": "PR_TITLE",
				"squash_merge_commit_message": "PR_BODY",
				"merge_commit_title": "PR_TITLE",
				"merge_commit_message": "PR_BODY",
				"visibility": "private",
				"archived": false
			}
			""";

	/**
	 * Every writable row writes the setting it compared, checked one row at a
	 * time and derived from the table itself, so a row added to it is a case
	 * added here. The organization side has the same test for the same reason.
	 * <p>
	 * The rows pair a comparison with a builder call by hand. A row that
	 * compared {@code has_wiki} and wrote {@code has_projects} passes every
	 * other test in this suite and would quietly write the wrong setting to a
	 * live repository.
	 * <p>
	 * Everything drifts here and the PATCH is refused, which is what makes each
	 * field arrive as its own request: the group re-sends them individually to
	 * find out which one GitHub actually rejected. Each of those requests is
	 * one wire field, and it has to be the field the drift item it belongs to
	 * named, carrying the value that item wanted.
	 */
	@Test
	void everyWritableSettingWritesTheFieldItCompared(WireMockRuntimeInfo wm)
			throws Exception {
		stubFor(
				patch(urlPathEqualTo("/repos/myorg/repo")).willReturn(
						aResponse().withStatus(422)
								.withBody("{\"message\": \"nope\"}")
				)
		);
		var group = new RepoSettingsDriftGroup(
				desiredFull(),
				ActualTypes.repository(parseDetails(ALL_DRIFTED_DETAILS_JSON)),
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				new RepoRef("myorg", "repo")
		);

		FixResult result = group.detect().getFirst().fix().execute();

		// visibility has no write and is reported with its own reason, so the
		// ones GitHub refused are exactly the writable ones.
		Map<String, JsonNode> wanted = new LinkedHashMap<>();
		for (FixResult.Unfixed unfixed : result.unfixedItems()) {
			if (unfixed.reason().contains("HTTP 422")) {
				var mismatch = (DriftItem.FieldMismatch) unfixed.item();
				wanted.put(
						wireField(
								mismatch.path()
										.substring("repo_settings.".length())
						),
						MAPPER.valueToTree(mismatch.wanted())
				);
			}
		}
		assertThat(wanted).as("writable settings").hasSize(22);
		assertThat(result.unfixedItems())
				.as("visibility is reported, never sent")
				.anySatisfy(
						unfixed -> assertThat(unfixed.item().path())
								.isEqualTo("repo_settings.visibility")
				);

		List<LoggedRequest> requests = findAll(
				patchRequestedFor(urlPathEqualTo("/repos/myorg/repo"))
		);
		assertThat(requests).hasSize(wanted.size() + 1);

		ObjectNode batch = MAPPER.createObjectNode();
		wanted.forEach(batch::set);
		assertThat(body(requests.getFirst()))
				.as("the first request carries every drifted writable setting")
				.isEqualTo(batch);

		Map<String, JsonNode> sent = new LinkedHashMap<>();
		for (LoggedRequest request : requests.subList(1, requests.size())) {
			ObjectNode body = body(request);
			assertThat(body.size()).as("fields in %s", body).isEqualTo(1);
			var field = body.fields().next();
			sent.put(field.getKey(), field.getValue());
		}
		assertThat(sent).isEqualTo(wanted);
	}

	/**
	 * A drift path is the config's name for the setting, which is GitHub's name
	 * for it in every row but one: the schema calls the field
	 * {@code homepageUrl} and the PATCH body calls it {@code homepage}. Listed
	 * here rather than relaxed away, so the test still fails on a row that
	 * writes a different setting than it compared.
	 */
	private static String wireField(String driftPath) {
		return "homepage_url".equals(driftPath) ? "homepage" : driftPath;
	}

	private static ObjectNode body(LoggedRequest request) throws Exception {
		return (ObjectNode) MAPPER.readTree(request.getBodyAsString());
	}

	/**
	 * A private repository of a Free account has no wiki to turn on (issue
	 * #202): wanting one is reported with the reason and never written, and not
	 * wanting one is no drift at all.
	 */
	@Test
	void anUnavailableWikiIsReportedWithItsReasonAndNeverWritten() {
		var details = parseDetails(
				BASE_DETAILS_JSON
						.replace("\"has_wiki\": true", "\"has_wiki\": false")
		);
		var group = new RepoSettingsDriftGroup(
				desiredFull(),
				ActualTypes.repository(details),
				"no wiki on Free",
				false,
				null,
				new RepoRef("owner", "repo")
		);

		List<DriftFix> fixes = group.detect();

		assertThat(fixes).singleElement().satisfies(fix -> {
			assertThat(fix.actionable()).isFalse();
			assertThat(fix.items()).singleElement()
					.isEqualTo(
							new DriftItem.Unavailable(
									"repo_settings.has_wiki",
									true,
									"no wiki on Free"
							)
					);
			assertThat(fix.fix().execute().unfixedItems()).singleElement()
					.satisfies(
							unfixed -> assertThat(unfixed.reason())
									.isEqualTo("no wiki on Free")
					);
		});
	}

	@Test
	void anUnavailableWikiTheConfigTurnsOffIsNoDrift() {
		var details = parseDetails(
				BASE_DETAILS_JSON
						.replace("\"has_wiki\": true", "\"has_wiki\": false")
		);
		var group = new RepoSettingsDriftGroup(
				desiredFull().withHasWiki(false),
				ActualTypes.repository(details),
				"no wiki on Free",
				false,
				null,
				new RepoRef("owner", "repo")
		);

		assertThat(group.detect()).flatMap(DriftFix::items).isEmpty();
	}

	/**
	 * Only the wiki row changes: a description drifted beside it is still
	 * written, and the fix is still offered.
	 */
	@Test
	void anUnavailableWikiLeavesTheOtherRowsWritable(WireMockRuntimeInfo wm) {
		stubFor(
				patch(urlPathEqualTo("/repos/owner/repo"))
						.willReturn(PatchResponse.applyingToRepository())
		);
		var details = parseDetails(
				BASE_DETAILS_JSON
						.replace("\"has_wiki\": true", "\"has_wiki\": false")
		);
		var group = new RepoSettingsDriftGroup(
				desired("Desired description"),
				ActualTypes.repository(details),
				"no wiki on Free",
				false,
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				new RepoRef("owner", "repo")
		);

		DriftFix fix = group.detect().getFirst();

		assertThat(fix.actionable()).isTrue();
		assertThat(fix.fix().execute().unfixedItems())
				.extracting(unfixed -> unfixed.item().path())
				.containsExactly("repo_settings.has_wiki");
		List<LoggedRequest> patches = findAll(
				patchRequestedFor(urlPathEqualTo("/repos/owner/repo"))
		);
		assertThat(patches).singleElement()
				.satisfies(
						request -> assertThat(request.getBodyAsString())
								.contains("description")
								.doesNotContain("has_wiki")
				);
	}

	/**
	 * The other direction of the test above: every writable row, written and
	 * answered by a GitHub that applied it, reads back as fixed. A row whose
	 * write and comparison named different fields would be reported as not
	 * applied here, since the answer would carry the field it compared
	 * unchanged.
	 */
	@Test
	void everyWritableSettingIsConfirmedByTheAnswerOfAPatchThatTookIt(
			WireMockRuntimeInfo wm
	) throws Exception {
		ObjectNode before = (ObjectNode) MAPPER
				.readTree(PatchResponse.REPOSITORY);
		before.setAll((ObjectNode) MAPPER.readTree(ALL_DRIFTED_DETAILS_JSON));
		stubFor(
				patch(urlPathEqualTo("/repos/myorg/repo"))
						.willReturn(PatchResponse.applying(before.toString()))
		);
		var group = new RepoSettingsDriftGroup(
				desiredFull(),
				ActualTypes.repository(parseDetails(before.toString())),
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				new RepoRef("myorg", "repo")
		);

		FixResult result = group.detect().getFirst().fix().execute();

		assertThat(result.unfixedItems())
				.as("only visibility, which is never sent")
				.extracting(unfixed -> unfixed.item().path())
				.containsExactly("repo_settings.visibility");
	}

	/**
	 * Issue #203: GitHub answers 200 to {@code allow_auto_merge} on a private
	 * repository of a Free account and leaves it off. The answer says so, and
	 * the fix is reported as failed rather than FIXED and drifted again on the
	 * next run.
	 */
	@Test
	void aSettingGitHubAcceptsAndIgnoresIsNotFixed(WireMockRuntimeInfo wm) {
		stubFor(
				patch(urlPathEqualTo("/repos/owner/repo")).willReturn(
						PatchResponse.ignoring(PatchResponse.REPOSITORY)
				)
		);
		var group = new RepoSettingsDriftGroup(
				Desired.repository("repo").withAllowAutoMerge(true),
				ActualTypes.repository(parseDetails(PatchResponse.REPOSITORY)),
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				new RepoRef("owner", "repo")
		);

		FixResult result = group.detect().getFirst().fix().execute();

		assertThat(result.unfixedItems()).singleElement().satisfies(unfixed -> {
			assertThat(unfixed.item().path())
					.isEqualTo("repo_settings.allow_auto_merge");
			assertThat(unfixed.reason()).isEqualTo(
					"GitHub accepted the change but did not apply it: it still reports false"
			);
		});
	}

	/**
	 * One field ignored does not make the rest of the same PATCH unfixed: each
	 * is read back on its own.
	 */
	@Test
	void anIgnoredSettingLeavesTheOthersInTheSamePatchFixed(
			WireMockRuntimeInfo wm
	) throws Exception {
		ObjectNode answer = (ObjectNode) MAPPER
				.readTree(PatchResponse.REPOSITORY);
		answer.put("description", "Desired description");
		stubFor(
				patch(urlPathEqualTo("/repos/owner/repo"))
						.willReturn(PatchResponse.ignoring(answer.toString()))
		);
		var group = new RepoSettingsDriftGroup(
				Desired.repository("repo")
						.withDescription("Desired description")
						.withAllowAutoMerge(true),
				ActualTypes.repository(parseDetails(PatchResponse.REPOSITORY)),
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				new RepoRef("owner", "repo")
		);

		FixResult result = group.detect().getFirst().fix().execute();

		assertThat(result.unfixedItems())
				.extracting(unfixed -> unfixed.item().path())
				.containsExactly("repo_settings.allow_auto_merge");
		assertThat(
				findAll(patchRequestedFor(urlPathEqualTo("/repos/owner/repo")))
		).as("a 200 is not re-sent field by field").hasSize(1);
	}

	/**
	 * GitHub refuses the titles of a merge method that is off with 422, so the
	 * schema's defaults are not held against it there.
	 */
	@Test
	void theTitlesOfAMethodThatIsOffAreComparedOnlyWhereDeclared() {
		var stale = """
				{"visibility": "public", "default_branch": "main",
				 "has_issues": true, "has_projects": true, "has_wiki": true,
				 "allow_rebase_merge": true, "allow_auto_merge": false,
				 "allow_update_branch": false, "delete_branch_on_merge": false,
				 "allow_merge_commit": false, "allow_squash_merge": false,
				 "squash_merge_commit_title": "PR_TITLE",
				 "squash_merge_commit_message": "PR_BODY",
				 "merge_commit_title": "PR_TITLE",
				 "merge_commit_message": "PR_BODY"}
				""";
		var off = Desired.repository("repo")
				.withAllowMergeCommit(false)
				.withAllowSquashMerge(false);

		assertThat(messages(off, stale)).isEmpty();
		assertThat(
				messages(
						off.withMergeCommitTitle(
								Drifty.MergeCommitTitle.PR_TITLE
						)
								.withMergeCommitMessage(
										Drifty.MergeCommitMessage.BLANK
								)
								.withSquashMergeCommitMessage(
										Drifty.SquashMergeCommitMessage.BLANK
								),
						stale
				)
		).containsExactly(
				"repo_settings.squash_merge_commit_message: want=BLANK unavailable: GitHub takes this only while allowSquashMerge is true",
				"repo_settings.merge_commit_message: want=BLANK unavailable: GitHub takes this only while allowMergeCommit is true"
		);
		assertThat(messages(off.withAllowMergeCommit(true), stale)).contains(
				"repo_settings.merge_commit_title: want=MERGE_MESSAGE got=PR_TITLE"
		);
	}

	/** GitHub: "can only be changed on org-owned private repositories". */
	@ParameterizedTest
	@CsvSource(
		{ "User,private,true", "User,public,true", "Organization,public,true",
				"Organization,private,false" }
	)
	void forbiddingForksIsUnavailableButOnAnOrganizationsPrivateRepository(
			String owner,
			String visibility,
			boolean unavailable
	) {
		var details = """
				{"owner": {"login": "o", "type": "%s"}, "visibility": "%s",
				 "allow_forking": true, "default_branch": "main",
				 "has_issues": true, "has_projects": true, "has_wiki": true,
				 "allow_rebase_merge": true, "allow_auto_merge": false,
				 "allow_update_branch": false, "delete_branch_on_merge": false,
				 "allow_merge_commit": true, "allow_squash_merge": true,
				 "squash_merge_commit_title": "COMMIT_OR_PR_TITLE",
				 "squash_merge_commit_message": "COMMIT_MESSAGES",
				 "merge_commit_title": "MERGE_MESSAGE",
				 "merge_commit_message": "PR_TITLE"}
				""".formatted(owner, visibility);
		var desired = Desired.repository("repo")
				.withVisibility(
						"public".equals(visibility) ? Drifty.Visibility.PUBLIC
								: Drifty.Visibility.PRIVATE
				);

		assertThat(messages(desired.withAllowForking(true), details)).isEmpty();
		assertThat(
				messages(desired.withAllowForking(false), details)
		).containsExactly(
				"repo_settings.allow_forking: want=false " + (unavailable
						? "unavailable: GitHub lets only an organization forbid forks, and only of a private or internal repository"
						: "got=true")
		);
	}

	private static List<String> messages(
			Drifty.Repository desired,
			String details
	) {
		return new RepoSettingsDriftGroup(
				desired,
				ActualTypes.repository(parseDetails(details)),
				null,
				new RepoRef("owner", "repo")
		).detect()
				.stream()
				.flatMap(fix -> fix.items().stream())
				.map(DriftItem::message)
				.toList();
	}

}
