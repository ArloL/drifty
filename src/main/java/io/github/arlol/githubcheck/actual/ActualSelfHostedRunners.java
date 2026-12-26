package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

import java.util.List;

import io.github.arlol.githubcheck.client.ActionsEnabledRepositories;

/**
 * Which repositories of an organization may have runners of their own.
 *
 * @param selectedRepositories null when not read: the config declares no list,
 *                             or GitHub has another value than {@code selected}
 */
public record ActualSelfHostedRunners(
		ActionsEnabledRepositories enabledRepositories,
		@Nullable List<String> selectedRepositories
) {

	public ActualSelfHostedRunners {
		selectedRepositories = selectedRepositories == null ? null
				: List.copyOf(selectedRepositories);
	}

}
