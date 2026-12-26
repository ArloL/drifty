package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

/**
 * Whether AI Scan is on for an organization. Null is what GitHub does not
 * answer.
 */
public record ActualAiScan(
		@Nullable Boolean pullRequests,
		@Nullable Boolean repositories
) {
}
