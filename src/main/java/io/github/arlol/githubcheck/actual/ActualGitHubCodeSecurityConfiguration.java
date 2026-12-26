package io.github.arlol.githubcheck.actual;

import java.util.Set;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.Names;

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

	/** @param left repositories to leave out, in any case */
	public ActualGitHubCodeSecurityConfiguration without(Set<String> left) {
		if (repositories == null) {
			return this;
		}
		return new ActualGitHubCodeSecurityConfiguration(
				id,
				name,
				defaultForNewRepos,
				Names.without(repositories, left)
		);
	}

}
