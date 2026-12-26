package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.client.IssueTypeColor;

/**
 * A type an organization has for its issues.
 *
 * @param description empty where there is none
 */
public record ActualIssueType(
		long id,
		String name,
		String description,
		@Nullable IssueTypeColor color,
		boolean enabled
) {
}
