package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.drift.ManagedGroups;
import io.github.arlol.githubcheck.export.PklWriter;
import io.github.arlol.githubcheck.export.RepositoryExporter;
import io.github.arlol.githubcheck.export.SchemaDefaults;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;

/**
 * GitHub leaves the merge settings out of a repository's answer for a token
 * that may not write its contents, as it did on 2026-12-26 for a request
 * without a token.
 */
class RepositoryMergeSettingsTest {

	private static final String WITHHELD = "GitHub shows the merge settings only to a token that may write the repository's contents";
	private static final List<String> MERGE_SETTINGS = List.of(
			"allow_squash_merge",
			"allow_merge_commit",
			"allow_rebase_merge",
			"allow_auto_merge",
			"delete_branch_on_merge",
			"allow_update_branch",
			"squash_merge_commit_title",
			"squash_merge_commit_message",
			"merge_commit_title",
			"merge_commit_message"
	);
	private static final Drifty.Managed MANAGED = new Drifty.Managed(
			Drifty.ManageMode.ONLY,
			List.of(Drifty.GroupName.REPO_SETTINGS)
	);

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options())
			.build();

	@BeforeEach
	void setUp() throws Exception {
		wm.stubFor(any(anyUrl()).willReturn(ok()));
		wm.stubFor(get(urlPathEqualTo("/orgs/acme/repos")).willReturn(okJson("""
				[{"name": "widget", "archived": false, "visibility": "public"}]
				""")));
		wm.stubFor(
				get(urlPathEqualTo("/repos/acme/widget"))
						.willReturn(okJson(withoutMergeSettings("")))
		);
		wm.stubFor(
				patch(urlPathEqualTo("/repos/acme/widget"))
						.willReturn(okJson(withoutMergeSettings("wanted")))
		);
	}

	@Test
	void aCheckReportsThemOnceAndComparesTheRest() throws Exception {
		assertThat(check(false, "wanted").diffs()).containsExactlyInAnyOrder(
				"repo_settings.description: want=wanted got=",
				"repo_settings.merge_settings: want=[allow_merge_commit=true, "
						+ "allow_squash_merge=true, allow_rebase_merge=true, "
						+ "allow_auto_merge=false, allow_update_branch=false, "
						+ "delete_branch_on_merge=false, "
						+ "squash_merge_commit_title=COMMIT_OR_PR_TITLE, "
						+ "squash_merge_commit_message=COMMIT_MESSAGES, "
						+ "merge_commit_title=MERGE_MESSAGE, "
						+ "merge_commit_message=PR_TITLE] unavailable: "
						+ WITHHELD
		);
	}

	@Test
	void aFixWritesOnlyWhatItCouldCompare() throws Exception {
		assertThat(check(true, "wanted").fixReports())
				.filteredOn(report -> !report.fixed())
				.singleElement()
				.extracting(CheckResult.FixReport::message)
				.asString()
				.startsWith("repo_settings.merge_settings")
				.contains(WITHHELD);

		wm.verify(
				1,
				patchRequestedFor(urlPathEqualTo("/repos/acme/widget"))
						.withRequestBody(
								equalToJson("{\"description\": \"wanted\"}")
						)
		);
	}

	@Test
	void onlyTheMissingOnesAreWithheld() throws Exception {
		var missing = List.of("delete_branch_on_merge", "merge_commit_title");
		wm.stubFor(
				get(urlPathEqualTo("/repos/acme/widget"))
						.willReturn(okJson(repository("", false, missing)))
		);
		wm.stubFor(
				patch(urlPathEqualTo("/repos/acme/widget"))
						.willReturn(okJson(repository("", true, missing)))
		);
		String withheld = "repo_settings.merge_settings";

		assertThat(check(false, "").diffs()).containsExactlyInAnyOrder(
				"repo_settings.allow_merge_commit: want=true got=false",
				withheld + ": want=[delete_branch_on_merge=false, "
						+ "merge_commit_title=MERGE_MESSAGE] unavailable: "
						+ WITHHELD
		);
		assertThat(check(true, "").fixReports())
				.extracting(CheckResult.FixReport::message)
				.containsExactlyInAnyOrder(
						"repo_settings.allow_merge_commit: FIXED",
						withheld + ": UNAVAILABLE (" + WITHHELD + ")"
				);
		wm.verify(
				1,
				patchRequestedFor(urlPathEqualTo("/repos/acme/widget"))
						.withRequestBody(
								equalToJson("{\"allow_merge_commit\": true}")
						)
		);
	}

	/** Defaults in their place would have --fix change them later. */
	@Test
	void anExportLeavesTheSettingsUnmanagedAndSaysWhy() throws Exception {
		var failures = FetchFailures.collecting();
		var state = new RepositoryStateReader(client(), failures).fetchState(
				new RepoRef("acme", "widget"),
				client().listOrgRepos("acme").orElseThrow().getFirst(),
				ManagedGroups.of(MANAGED)
		);

		assertThat(
				PklWriter.write(
						RepositoryExporter.entry(
								state,
								failures.failures(),
								SchemaDefaults.of(
										Path.of("config/drifty.pkl")
												.toAbsolutePath()
												.toString()
								)
						)
				)
		).contains("managed {", "\"repo_settings\"")
				.containsIgnoringWhitespaces(
						"// repo_settings: GitHub shows the merge settings only"
				)
				.doesNotContain("allowMergeCommit", "null");
	}

	private static String withoutMergeSettings(String description)
			throws Exception {
		return repository(description, true, MERGE_SETTINGS);
	}

	private static String repository(
			String description,
			boolean allowMergeCommit,
			List<String> missing
	) throws Exception {
		var details = (ObjectNode) new ObjectMapper()
				.readTree(PatchResponse.REPOSITORY);
		details.put("description", description);
		details.put("allow_merge_commit", allowMergeCommit);
		details.remove(missing);
		return details.toString();
	}

	private static CheckResult.Entry check(boolean fix, String description)
			throws Exception {
		var entry = new RepositoryChecker(client(), fix)
				.check(
						"acme",
						client().listOrgRepos("acme").orElseThrow(),
						List.of(
								Desired.repository("widget")
										.withDescription(description)
										.withManaged(MANAGED)
						)
				)
				.getFirst();
		assertThat(entry.error()).isNull();
		return entry;
	}

	private static GitHubClient client() {
		return new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token"
		);
	}

}
