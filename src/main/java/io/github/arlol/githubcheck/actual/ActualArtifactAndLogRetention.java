package io.github.arlol.githubcheck.actual;

/**
 * How long GitHub keeps a repository's logs and artifacts.
 *
 * @param maximumAllowedDays the most GitHub accepts here, which depends on the
 *                           repository's visibility and its organization
 */
public record ActualArtifactAndLogRetention(
		long days,
		long maximumAllowedDays
) {
}
