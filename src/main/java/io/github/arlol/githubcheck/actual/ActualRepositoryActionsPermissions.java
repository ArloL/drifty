package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.client.AllowedActions;

/**
 * One repository's Actions policy.
 *
 * @param allowedActions     null when GitHub does not report it, which it may
 *                           do while Actions is off
 * @param shaPinningRequired null the same way
 * @param selectedActions    null unless Actions is on, allowedActions is
 *                           SELECTED and the reader was asked for the list
 */
public record ActualRepositoryActionsPermissions(
		boolean enabled,
		@Nullable AllowedActions allowedActions,
		@Nullable Boolean shaPinningRequired,
		@Nullable ActualRepositorySelectedActions selectedActions
) {
}
