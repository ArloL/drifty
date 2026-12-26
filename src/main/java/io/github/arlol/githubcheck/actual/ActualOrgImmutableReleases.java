package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

import java.util.List;

import io.github.arlol.githubcheck.client.ActionsEnabledRepositories;

/**
 * For which repositories an organization enforces immutable releases.
 *
 * @param selectedRepositories null when not read: the config declares no list,
 *                             or GitHub has another value than {@code selected}
 */
public record ActualOrgImmutableReleases(
		ActionsEnabledRepositories enforcedRepositories,
		@Nullable List<String> selectedRepositories
) {

	public ActualOrgImmutableReleases {
		selectedRepositories = selectedRepositories == null ? null
				: List.copyOf(selectedRepositories);
	}

}
