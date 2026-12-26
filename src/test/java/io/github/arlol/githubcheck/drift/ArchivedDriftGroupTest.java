package io.github.arlol.githubcheck.drift;

import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;

@ExtendWith(LoopbackWireMock.class)
class ArchivedDriftGroupTest {

	@Test
	void noDrift_whenBothNotArchived() {
		var group = new ArchivedDriftGroup(
				false,
				false,
				null,
				new RepoRef("owner", "repo")
		);
		var fixes = group.detect();
		assertThat(fixes).hasSize(1);
		assertThat(fixes.getFirst().items()).isEmpty();
	}

	@Test
	void noDrift_whenBothArchived() {
		var group = new ArchivedDriftGroup(
				true,
				true,
				null,
				new RepoRef("owner", "repo")
		);
		var fixes = group.detect();
		assertThat(fixes).hasSize(1);
		assertThat(fixes.getFirst().items()).isEmpty();
	}

	@Test
	void detectsDrift_whenDesiredArchivedActualNot() {
		var group = new ArchivedDriftGroup(
				true,
				false,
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
		assertThat(items.getFirst().message())
				.isEqualTo("archived: want=true got=false");
	}

	@Test
	void detectsDrift_whenActualArchivedDesiredNot() {
		var group = new ArchivedDriftGroup(
				false,
				true,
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
		assertThat(items.getFirst().message())
				.isEqualTo("archived: want=false got=true");
	}

	/** GitHub answers 200 to a field it ignores as well. */
	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	void aChangeGitHubDoesNotApplyIsNotFixed(
			boolean wanted,
			WireMockRuntimeInfo wm
	) {
		var group = new ArchivedDriftGroup(
				wanted,
				!wanted,
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				new RepoRef("owner", "repo")
		);
		var got = PatchResponse.REPOSITORY
				.replace("\"archived\": false", "\"archived\": " + !wanted);

		stubFor(
				patch(urlPathEqualTo("/repos/owner/repo"))
						.willReturn(PatchResponse.ignoring(got))
		);
		assertThat(DriftFixer.applyFixes(Map.of(group, group.detect())))
				.satisfies(outcome -> {
					assertThat(outcome.fixed()).isEmpty();
					assertThat(outcome.unfixed()).singleElement()
							.extracting(FixResult.Unfixed::reason)
							.asString()
							.isEqualTo(
									"GitHub accepted the change but did not apply it: it still reports "
											+ !wanted
							);
				});

		stubFor(
				patch(urlPathEqualTo("/repos/owner/repo"))
						.willReturn(PatchResponse.applying(got))
		);
		assertThat(
				DriftFixer.applyFixes(Map.of(group, group.detect())).unfixed()
		).isEmpty();
	}

}
