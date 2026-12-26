package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

import java.util.List;

import io.github.arlol.githubcheck.client.ActionsEnabledRepositories;

/**
 * Which repositories an organization's setting holds for.
 *
 * @param selectedRepositories null when not read: the config declares no list,
 *                             or GitHub has another value than {@code selected}
 */
public record ActualRepositorySelection(
		ActionsEnabledRepositories enabledRepositories,
		@Nullable List<String> selectedRepositories
) {

	public ActualRepositorySelection {
		selectedRepositories = selectedRepositories == null ? null
				: List.copyOf(selectedRepositories);
	}

}
