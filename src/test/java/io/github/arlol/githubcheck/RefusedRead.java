package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.PatchResponse;

/**
 * What a report of acme/widget looks like if GitHub refuses the read of a
 * setting that is read only when declared.
 */
final class RefusedRead {

	private static final String OTHER = "repo_settings.description";

	private RefusedRead() {
	}

	/**
	 * The setting alone is unavailable. Another drift is reported beside it and
	 * fixed, and the run exits with 1. That nothing was written for the setting
	 * is left to the caller, whose server knows its requests.
	 *
	 * @param drift   how the setting's line begins in a check: its path, and
	 *                what is wanted where that matters
	 * @param reasons what the report has to say about it
	 */
	static void staysOnItsSetting(
			WireMockExtension wm,
			Drifty.GroupName group,
			Drifty.Repository desired,
			String drift,
			String... reasons
	) throws Exception {
		String path = drift.replaceFirst(": .*", "");
		wm.stubFor(
				patch(urlPathEqualTo("/repos/acme/widget"))
						.willReturn(PatchResponse.applyingToRepository())
		);
		var client = new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token"
		);
		var widget = desired.withDescription("other drift")
				.withManaged(
						new Drifty.Managed(
								Drifty.ManageMode.ONLY,
								List.of(group, Drifty.GroupName.REPO_SETTINGS)
						)
				);

		var checked = check(client, false, widget);
		assertThat(checked.diffs())
				.anyMatch(diff -> diff.startsWith(OTHER + ": "))
				.filteredOn(diff -> diff.startsWith(path + ": "))
				.singleElement()
				.asString()
				.startsWith(drift)
				.contains(" unavailable: ")
				.contains(reasons);
		assertThat(checked.fixPreview())
				.noneMatch(preview -> preview.contains(group.toString()));

		var fixed = check(client, true, widget);
		assertThat(fixed.fixReports())
				.anyMatch(it -> it.fixed() && OTHER.equals(it.path()))
				.filteredOn(it -> path.equals(it.path()))
				.singleElement()
				.extracting(CheckResult.FixReport::message)
				.asString()
				.contains(": UNAVAILABLE (")
				.contains(reasons);
	}

	private static CheckResult.Entry check(
			GitHubClient client,
			boolean fix,
			Drifty.Repository desired
	) throws Exception {
		var entry = new RepositoryChecker(client, fix)
				.check(
						"acme",
						client.listOrgRepos("acme").orElseThrow(),
						List.of(desired)
				)
				.getFirst();
		assertThat(entry.error()).isNull();
		assertThat(entry.groupErrors()).isEmpty();
		assertThat(entry.status()).isEqualTo(CheckResult.Status.DRIFT);
		assertThat(new CheckResult(List.of(), List.of(entry)).hasDrift())
				.isTrue();
		return entry;
	}

}
