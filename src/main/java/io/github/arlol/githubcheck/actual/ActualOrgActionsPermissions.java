package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

import java.util.List;

import io.github.arlol.githubcheck.client.ActionsEnabledRepositories;
import io.github.arlol.githubcheck.client.AllowedActions;

/**
 * The organization's Actions permissions policy. The enums are the client's:
 * they spell GitHub's contract values and {@code PklTypes} maps the config onto
 * the same ones.
 *
 * @param allowedActions       null where GitHub does not say, as while Actions
 *                             is off
 * @param shaPinningRequired   the same
 * @param selectedActions      null unless allowedActions is SELECTED; GitHub
 *                             serves the list from its own endpoint and only
 *                             that value makes it meaningful
 * @param selectedRepositories the repositories Actions is enabled in; read only
 *                             when enabledRepositories is SELECTED and empty
 *                             otherwise
 */
public record ActualOrgActionsPermissions(
		ActionsEnabledRepositories enabledRepositories,
		@Nullable AllowedActions allowedActions,
		@Nullable Boolean shaPinningRequired,
		@Nullable ActualSelectedActions selectedActions,
		List<String> selectedRepositories
) {

	public ActualOrgActionsPermissions {
		selectedRepositories = List.copyOf(selectedRepositories);
	}

	/** A policy without a repository selection. */
	public ActualOrgActionsPermissions(
			ActionsEnabledRepositories enabledRepositories,
			@Nullable AllowedActions allowedActions,
			@Nullable Boolean shaPinningRequired,
			@Nullable ActualSelectedActions selectedActions
	) {
		this(
				enabledRepositories,
				allowedActions,
				shaPinningRequired,
				selectedActions,
				List.of()
		);
	}

}
