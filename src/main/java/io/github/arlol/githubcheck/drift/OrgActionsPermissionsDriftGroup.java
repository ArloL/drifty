package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.ConfigSpelling;
import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.PklTypes;
import io.github.arlol.githubcheck.actual.ActualOrgActionsPermissions;
import io.github.arlol.githubcheck.client.ActionsEnabledRepositories;
import io.github.arlol.githubcheck.client.AllowedActions;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.OrgActionsPermissionsRequest;
import io.github.arlol.githubcheck.drift.SettingTable.Setting;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * The organization's Actions policy: which repositories may run Actions, what
 * they are allowed to run, and — under {@code allowedActions = "selected"} —
 * the allow-list of actions. Each is compared only where the config declares
 * it: GitHub's default is looser than what an organization may have been
 * hardened to by hand.
 * <p>
 * Three endpoints, three {@link DriftFix} values. The policy fields
 * ({@code enabled_repositories}, {@code allowed_actions},
 * {@code sha_pinning_required}) go to one PUT, the allow-list to another and
 * the repository selection under {@code enabledRepositories = "selected"} to a
 * third; keeping them separate means a rejected policy write is not reported as
 * having failed the patterns or the selection too, and vice versa. The first
 * two PUTs replace, so each starts from what GitHub last answered.
 */
public class OrgActionsPermissionsDriftGroup
		extends DriftGroup<Drifty.OrgGroupName> {

	private final Drifty.ActionsPermissions desired;
	private final @Nullable ActualOrgActionsPermissions actual;
	private final Map<String, Long> repositoryIds;
	private final GitHubClient client;
	private final String org;

	public OrgActionsPermissionsDriftGroup(
			Drifty.ActionsPermissions desired,
			@Nullable ActualOrgActionsPermissions actual,
			GitHubClient client,
			String org
	) {
		this(desired, actual, Map.of(), client, org);
	}

	/**
	 * @param actual        null when the config declares nothing of the policy,
	 *                      so nobody asked GitHub
	 * @param repositoryIds the organization's repositories by name, which the
	 *                      repository selection is written as
	 */
	public OrgActionsPermissionsDriftGroup(
			Drifty.ActionsPermissions desired,
			@Nullable ActualOrgActionsPermissions actual,
			Map<String, Long> repositoryIds,
			GitHubClient client,
			String org
	) {
		this.desired = desired;
		this.actual = actual;
		this.repositoryIds = Names.map(repositoryIds);
		this.client = client;
		this.org = org;
	}

	@Override
	public Drifty.OrgGroupName name() {
		return Drifty.OrgGroupName.ORG_ACTIONS_PERMISSIONS;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		if (actual == null) {
			return List.of();
		}
		var fixes = new ArrayList<>(policy(actual));
		var list = desired.selectedActions;
		AllowedActions allowed = desired.allowedActions == null
				? actual.allowedActions()
				: PklTypes.allowedActions(desired.allowedActions);
		if (list != null && allowed == AllowedActions.SELECTED) {
			fixes.addAll(
					new AllowListFix(
							list.githubOwnedAllowed,
							list.verifiedAllowed,
							list.patternsAllowed,
							() -> ActualTypes.selectedActions(
									client.getOrgSelectedActions(org)
							),
							request -> client
									.updateOrgSelectedActions(org, request)
					).detect(actual.selectedActions())
			);
		}
		// GitHub has a selection only under "selected".
		ActionsEnabledRepositories enabled = desired.enabledRepositories == null
				? actual.enabledRepositories()
				: PklTypes.enabledRepositories(desired.enabledRepositories);
		if (desired.selectedRepositories != null
				&& enabled == ActionsEnabledRepositories.SELECTED) {
			fixes.add(
					selectedRepositoriesFix(
							desired.selectedRepositories,
							actual.selectedRepositories()
					)
			);
		}
		return fixes;
	}

	private List<DriftFix> policy(ActualOrgActionsPermissions actual) {
		var rows = new ArrayList<Setting<Policy, ActualOrgActionsPermissions>>();
		Drifty.ActionsEnabledRepositories enabled = desired.enabledRepositories;
		if (enabled != null) {
			rows.add(
					Setting.of(
							"enabled_repositories",
							enabled.toString(),
							a -> ConfigSpelling.of(a.enabledRepositories()),
							policy -> policy.enabledRepositories = PklTypes
									.enabledRepositories(enabled)
					)
			);
		}
		Drifty.AllowedActions allowed = desired.allowedActions;
		if (allowed != null) {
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
		if (shaPinningRequired != null) {
			rows.add(
					Setting.of(
							"sha_pinning_required",
							shaPinningRequired,
							ActualOrgActionsPermissions::shaPinningRequired,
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
					client.updateOrgActionsPermissions(org, policy.request());
					latest.set(
							ActualTypes.orgActionsPermissions(
									client.getOrgActionsPermissions(org),
									null,
									List.of()
							)
					);
					return latest.get();
				},
				actual,
				rows
		);
		// A retry that turned Actions on by itself would let run what the
		// refused fields forbid.
		boolean turnsOn = actual
				.enabledRepositories() == ActionsEnabledRepositories.NONE
				&& enabled != null
				&& enabled != Drifty.ActionsEnabledRepositories.NONE;
		return turnsOn ? table.detectAllOrNothing() : table.detect();
	}

	/**
	 * A third endpoint, so a third fix. The names are resolved to ids through
	 * the listing the checker already has, and a name that is not in it fails
	 * the whole selection rather than enabling Actions in fewer repositories
	 * than the config asks for.
	 */
	private DriftFix selectedRepositoriesFix(
			List<String> wanted,
			List<String> got
	) {
		var items = compareNames("selected_repositories", wanted, got);
		return new DriftFix(items, () -> {
			var ids = new ArrayList<Long>();
			for (String repository : wanted) {
				Long id = repositoryIds.get(repository);
				if (id == null) {
					return new FixResult(
							items.stream()
									.map(
											item -> new FixResult.Unfixed(
													item,
													"no repository "
															+ repository
															+ " in " + org
											)
									)
									.toList()
					);
				}
				ids.add(id);
			}
			client.setOrgActionsPermissionsRepositories(org, ids);
			return FixResult.success();
		});
	}

	/** A policy to PUT, starting from the one GitHub has. */
	private static final class Policy {

		private ActionsEnabledRepositories enabledRepositories;
		private @Nullable AllowedActions allowedActions;
		private @Nullable Boolean shaPinningRequired;

		private Policy(ActualOrgActionsPermissions from) {
			enabledRepositories = from.enabledRepositories();
			allowedActions = from.allowedActions();
			shaPinningRequired = from.shaPinningRequired();
		}

		private OrgActionsPermissionsRequest request() {
			return new OrgActionsPermissionsRequest(
					enabledRepositories,
					allowedActions,
					shaPinningRequired
			);
		}

	}

}
