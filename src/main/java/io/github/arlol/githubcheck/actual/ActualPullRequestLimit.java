package io.github.arlol.githubcheck.actual;

import java.util.List;

import org.jspecify.annotations.Nullable;

/**
 * How many pull requests somebody without write access may have open.
 *
 * @param cap         null when not read
 * @param bypassUsers who may have more, null when not read
 */
public record ActualPullRequestLimit(
		@Nullable Cap cap,
		@Nullable List<String> bypassUsers
) {

	public ActualPullRequestLimit {
		bypassUsers = bypassUsers == null ? null : List.copyOf(bypassUsers);
	}

	/** GitHub states a number also while the limit is off. */
	public record Cap(
			boolean enabled,
			long maxOpenPullRequests,
			boolean includeDrafts
	) {
	}

}
