package io.github.arlol.githubcheck.actual;

import java.util.Set;

import org.jspecify.annotations.Nullable;

/**
 * A code security configuration GitHub provides, and what the organization uses
 * it for. Its settings are left out, since only GitHub changes them.
 *
 * @param defaultForNewRepos null if it was not read
 * @param repositories       those attached to it, null if they were not read
 */
public record ActualGitHubCodeSecurityConfiguration(
		long id,
		String name,
		@Nullable String defaultForNewRepos,
		@Nullable Set<String> repositories
) {

	public ActualGitHubCodeSecurityConfiguration {
		repositories = repositories == null ? null : Set.copyOf(repositories);
	}

}
