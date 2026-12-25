package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.ConfigSpelling;
import io.github.arlol.githubcheck.PklTypes;
import io.github.arlol.githubcheck.actual.ActualRepositoryActionsPermissions;
import io.github.arlol.githubcheck.actual.ActualRepositorySelectedActions;
import io.github.arlol.githubcheck.client.AllowedActions;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.RepositoryActionsPermissions;
import io.github.arlol.githubcheck.client.SelectedActions;
import io.github.arlol.githubcheck.drift.SettingTable.Setting;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Whether Actions runs in a repository and what it may run, compared field by
 * field where the config declares one.
 * <p>
 * Two endpoints, two fixes, the policy first: the allow-list can only be
 * written once {@code allowed_actions} is {@code selected}. Both PUTs replace,
 * so each starts from what GitHub last answered and changes the drifted fields
 * in it, and both answer without a body, so each is read again to see what was
 * applied.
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
			fixes.addAll(
					allowList(actual.selectedActions(), desired.selectedActions)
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
		// When GitHub refuses the whole policy the table retries field by
		// field, and each retry has to keep what the one before it changed.
		var latest = new AtomicReference<>(actual);
		var table = new SettingTable<>(
				() -> new Policy(latest.get()),
				policy -> {
					client.updateActionsPermissions(ref, policy.request());
					latest.set(
							ActualTypes.actionsPermissions(
									client.getActionsPermissions(ref),
									null
							)
					);
					return latest.get();
				},
				actual,
				rows
		);
		// A retry that turned Actions on by itself would let run what the
		// refused fields forbid.
		return on && !actual.enabled() ? table.detectAllOrNothing()
				: table.detect();
	}

	/**
	 * GitHub hands out the list only while Actions is on with {@code selected},
	 * so a fix that has just turned that on reads it first. The PUT replaces
	 * the list, and the fields the config leaves unset have to come from
	 * somewhere.
	 */
	private List<DriftFix> allowList(
			@Nullable ActualRepositorySelectedActions actual,
			Drifty.RepositorySelectedActions selected
	) {
		if (actual != null) {
			return allowList(new AllowList(actual), selected).detect();
		}
		return allowList(new AllowList(), selected).detect()
				.stream()
				.map(
						unread -> new DriftFix(
								unread.items(),
								() -> readAndFixAllowList(
										unread.items(),
										selected
								),
								unread.actionable()
						)
				)
				.toList();
	}

	private FixResult readAndFixAllowList(
			List<DriftItem> items,
			Drifty.RepositorySelectedActions selected
	) {
		AllowList list;
		try {
			list = readAllowList();
		} catch (GitHubApiException e) {
			return new FixResult(
					items.stream()
							.map(
									item -> new FixResult.Unfixed(
											item,
											e.getMessage()
									)
							)
							.toList()
			);
		}
		return new FixResult(
				allowList(list, selected).detect()
						.stream()
						.flatMap(
								fix -> fix.fix()
										.execute()
										.unfixedItems()
										.stream()
						)
						.toList()
		);
	}

	private AllowList readAllowList() {
		return new AllowList(
				ActualTypes.selectedActions(client.getSelectedActions(ref))
		);
	}

	private SettingTable<AllowList, AllowList> allowList(
			AllowList actual,
			Drifty.RepositorySelectedActions selected
	) {
		var rows = new ArrayList<Setting<AllowList, AllowList>>();
		Boolean githubOwnedAllowed = selected.githubOwnedAllowed;
		if (githubOwnedAllowed != null) {
			rows.add(
					Setting.of(
							"selected_actions.github_owned_allowed",
							githubOwnedAllowed,
							list -> list.githubOwnedAllowed,
							list -> list.githubOwnedAllowed = githubOwnedAllowed
					)
			);
		}
		Boolean verifiedAllowed = selected.verifiedAllowed;
		if (verifiedAllowed != null) {
			rows.add(
					Setting.of(
							"selected_actions.verified_allowed",
							verifiedAllowed,
							list -> list.verifiedAllowed,
							list -> list.verifiedAllowed = verifiedAllowed
					)
			);
		}
		if (selected.patternsAllowed != null) {
			Set<String> patterns = new TreeSet<>(selected.patternsAllowed);
			rows.add(
					Setting.of(
							"selected_actions.patterns_allowed",
							patterns,
							list -> list.patternsAllowed,
							list -> list.patternsAllowed = patterns
					)
			);
		}
		var latest = new AtomicReference<>(actual);
		return new SettingTable<>(() -> latest.get().copy(), list -> {
			client.updateSelectedActions(ref, list.request());
			latest.set(readAllowList());
			return latest.get();
		}, actual, rows);
	}

	/** A policy to PUT, starting from the one GitHub has. */
	private static final class Policy {

		private boolean enabled;
		private @Nullable AllowedActions allowedActions;
		private @Nullable Boolean shaPinningRequired;

		private Policy(ActualRepositoryActionsPermissions from) {
			enabled = from.enabled();
			allowedActions = from.allowedActions();
			shaPinningRequired = from.shaPinningRequired();
		}

		private RepositoryActionsPermissions request() {
			return new RepositoryActionsPermissions(
					enabled,
					allowedActions,
					shaPinningRequired
			);
		}

	}

	/**
	 * The allow-list GitHub has, or the one to PUT. A field is null where
	 * GitHub reported none, and is then left out of the PUT.
	 */
	private static final class AllowList {

		private @Nullable Boolean githubOwnedAllowed;
		private @Nullable Boolean verifiedAllowed;
		private @Nullable Set<String> patternsAllowed;

		private AllowList() {
		}

		private AllowList(ActualRepositorySelectedActions from) {
			githubOwnedAllowed = from.githubOwnedAllowed();
			verifiedAllowed = from.verifiedAllowed();
			List<String> patterns = from.patternsAllowed();
			patternsAllowed = patterns == null ? null : new TreeSet<>(patterns);
		}

		private AllowList copy() {
			var copy = new AllowList();
			copy.githubOwnedAllowed = githubOwnedAllowed;
			copy.verifiedAllowed = verifiedAllowed;
			copy.patternsAllowed = patternsAllowed;
			return copy;
		}

		private SelectedActions request() {
			return new SelectedActions(
					githubOwnedAllowed,
					verifiedAllowed,
					patternsAllowed == null ? null
							: List.copyOf(patternsAllowed)
			);
		}

	}

}
