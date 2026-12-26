package io.github.arlol.githubcheck.actual;

/**
 * How long GitHub keeps the logs and artifacts of a repository, or of an
 * organization's repositories.
 *
 * @param maximumAllowedDays the most GitHub accepts here, which depends on a
 *                           repository's visibility and on whom it belongs to
 */
public record ActualArtifactAndLogRetention(
		long days,
		long maximumAllowedDays
) {
}
