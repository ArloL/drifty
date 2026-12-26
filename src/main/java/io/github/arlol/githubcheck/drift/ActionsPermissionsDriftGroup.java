package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.ConfigSpelling;
import io.github.arlol.githubcheck.PklTypes;
import io.github.arlol.githubcheck.actual.ActualRepositoryActionsPermissions;
import io.github.arlol.githubcheck.actual.ActualSelectedActions;
import io.github.arlol.githubcheck.client.AllowedActions;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.RepositoryActionsPermissions;
import io.github.arlol.githubcheck.drift.SettingTable.Setting;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Whether Actions runs in a repository and what it may run, compared field by
 * field where the config declares one.
 * <p>
 * Two endpoints, two fixes, the policy first: the allow-list can only be
 * written once {@code allowed_actions} is {@code selected}. Both PUTs keep a
 * field they do not carry, so the policy's carries the drifted ones alone.
 * Sending the others back is not neutral: while Actions is off GitHub shows its
 * pinning as off whatever it holds. Both answer without a body, so each is read
 * again to see what was applied.
 */
public class ActionsPermissionsDriftGroup extends DriftGroup<Drifty.GroupName> {

	private final Drifty.RepositoryActionsPermissions desired;
	private final @Nullable ActualRepositoryActionsPermissions actual;
	private final GitHubClient client;
	private final RepoRef ref;

	/**
	 * @param actual null when the config declares none of the fields, so nobody
	 *               asked GitHub
	 */
	public ActionsPermissionsDriftGroup(
			Drifty.RepositoryActionsPermissions desired,
			@Nullable ActualRepositoryActionsPermissions actual,
			GitHubClient client,
			RepoRef ref
	) {
		this.desired = desired;
		this.actual = actual;
		this.client = client;
		this.ref = ref;
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.ACTIONS_PERMISSIONS;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		if (actual == null) {
			return List.of();
		}
		// GitHub reports the rest of the policy only while Actions is on, so
		// comparing it otherwise is drift no fix can clear.
		boolean on = Objects
				.requireNonNullElse(desired.enabled, actual.enabled());
		var fixes = new ArrayList<>(policy(actual, on));
		if (on && desired.selectedActions != null) {
			var list = desired.selectedActions;
			fixes.addAll(
					new AllowListFix(
							list.githubOwnedAllowed,
							list.verifiedAllowed,
							list.patternsAllowed,
							() -> ActualTypes.selectedActions(
									client.getSelectedActions(ref)
							),
							request -> client
									.updateSelectedActions(ref, request)
					).detect(actual.selectedActions())
			);
		}
		return fixes;
	}

	private List<DriftFix> policy(
			ActualRepositoryActionsPermissions actual,
			boolean on
	) {
		var rows = new ArrayList<Setting<Policy, ActualRepositoryActionsPermissions>>();
		Boolean enabled = desired.enabled;
		if (enabled != null) {
			rows.add(
					Setting.of(
							"enabled",
							enabled,
							ActualRepositoryActionsPermissions::enabled,
							policy -> policy.enabled = enabled
					)
			);
		}
		Drifty.AllowedActions allowed = desired.allowedActions;
		if (on && allowed != null) {
			rows.add(
					Setting.of(
							"allowed_actions",
							allowed.toString(),
							a -> ConfigSpelling.of(a.allowedActions()),
							policy -> policy.allowedActions = PklTypes
									.allowedActions(allowed)
					)
			);
		}
		Boolean shaPinningRequired = desired.shaPinningRequired;
		if (on && shaPinningRequired != null) {
			rows.add(
					Setting.of(
							"sha_pinning_required",
							shaPinningRequired,
							ActualRepositoryActionsPermissions::shaPinningRequired,
							policy -> policy.shaPinningRequired = shaPinningRequired
					)
			);
		}
		var table = new SettingTable<>(
				() -> new Policy(actual.enabled()),
				policy -> {
					client.updateActionsPermissions(ref, policy.request());
					return ActualTypes.actionsPermissions(
							client.getActionsPermissions(ref),
							null
					);
				},
				actual,
				rows
		);
		// A retry that turned Actions on by itself would let run what the
		// refused fields forbid.
		return on && !actual.enabled() ? table.detectAllOrNothing()
				: table.detect();
	}

	/** The drifted fields to PUT, and the one GitHub always asks for. */
	private static final class Policy {

		private boolean enabled;
		private @Nullable AllowedActions allowedActions;
		private @Nullable Boolean shaPinningRequired;

		private Policy(boolean enabled) {
			this.enabled = enabled;
		}

		private RepositoryActionsPermissions request() {
			return new RepositoryActionsPermissions(
					enabled,
					allowedActions,
					shaPinningRequired
			);
		}

	}

}
