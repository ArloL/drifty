package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

/**
 * Whether AI Scan is on for a repository. Null is what GitHub does not answer.
 *
 * @param scheduled whether it scans the whole repository every week
 */
public record ActualRepositoryAiScan(
		@Nullable Boolean pullRequests,
		@Nullable Boolean repository,
		@Nullable Boolean scheduled
) {
}
