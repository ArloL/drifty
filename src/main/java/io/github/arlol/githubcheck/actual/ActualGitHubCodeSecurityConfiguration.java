package io.github.arlol.githubcheck.actual;

import java.util.Map;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.Names;

/**
 * A code security configuration GitHub provides, and what the organization uses
 * it for. Its settings are for the repositories attached to it: only GitHub
 * changes them, so they are not compared.
 *
 * @param defaultForNewRepos null if it was not read
 * @param repositories       those attached to it, null if they were not read
 * @param settings           by GitHub's name, as in
 *                           {@link ActualCodeSecurityConfiguration}
 */
public record ActualGitHubCodeSecurityConfiguration(
		long id,
		String name,
		@Nullable String defaultForNewRepos,
		@Nullable Set<String> repositories,
		Map<String, String> settings,
		String enforcement
) {

	public ActualGitHubCodeSecurityConfiguration {
		settings = Map.copyOf(settings);
		repositories = repositories == null ? null : Set.copyOf(repositories);
	}

	/** One whose settings are of no interest. */
	public ActualGitHubCodeSecurityConfiguration(
			long id,
			String name,
			@Nullable String defaultForNewRepos,
			@Nullable Set<String> repositories
	) {
		this(
				id,
				name,
				defaultForNewRepos,
				repositories,
				Map.of(),
				"unenforced"
		);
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
				Names.without(repositories, left),
				settings,
				enforcement
		);
	}

}
