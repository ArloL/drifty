package io.github.arlol.githubcheck.client;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * GitHub matches a branch against a rule with Ruby's {@code File.fnmatch} and
 * {@code FNM_PATHNAME}.
 */
class BranchPatternTest {

	@ParameterizedTest
	@CsvSource(
		{ "release/*, release/1, true", "release/*, release/1/a, false",
				"release/*, release/, true", "*, main, true",
				"*, release/1, false", "**, release/1, false",
				"**/*, main, true", "**/*, a/b/c, true",
				"release/**/*, release/a/b, true",
				"release/**/*, release/a, true", "release/**/*, other/a, false",
				"*/**/x, a/b/c/x, true", "v?, v1, true", "v?, v12, false",
				"a?b, a/b, false", "v[0-9], v7, true", "v[0-9], vx, false",
				"v[!0-9], vx, true", "v[^0-9], v7, false", "a[!x]b, a/b, false",
				"v[&&a], v&, true", "v[a, va, false", "v[], v, false",
				"v[z-a], vb, false", "a\\*, a*, true", "a\\*, ab, false",
				"a.c*, abc, false", "'a{b,c}*', ab, false" }
	)
	void matchesAsGitHubDoes(String pattern, String branch, boolean matches) {
		assertThat(BranchPattern.matches(pattern, branch)).isEqualTo(matches);
	}

}
