package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

/**
 * How long and how much a repository's Actions caches are kept.
 *
 * @param retentionDays null when not read
 * @param maxSizeGb     null when not read
 * @param unavailable   why GitHub offers the owner neither, or null. It does
 *                      not say then what applies.
 */
public record ActualActionsCache(
		@Nullable Long retentionDays,
		@Nullable Long maxSizeGb,
		@Nullable String unavailable
) {
}
