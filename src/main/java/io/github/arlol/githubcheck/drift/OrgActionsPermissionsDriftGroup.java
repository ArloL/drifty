package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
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
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.OrgActionsPermissionsRequest;
import io.github.arlol.githubcheck.client.RequestRefusedException;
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
 * having failed the patterns or the selection too, and vice versa.
 * <p>
 * Until the selection is written, the one GitHub remembers applies. So a switch
 * to {@code selected} takes the declared selection with it
 * ({@link #switchToSelection}).
 * <p>
 * The policy's PUT keeps a field it leaves out (tried on 2026-12-26). A request
 * carries every field GitHub showed all the same. While Actions is off GitHub
 * shows none but {@code enabled_repositories}. Nothing else is compared then,
 * and Actions is turned on only where the config declares what GitHub does not
 * show: what is stored applies again, and nobody has seen it.
 */
public class OrgActionsPermissionsDriftGroup
		extends DriftGroup<Drifty.OrgGroupName> {

	private static final String OFF = "not compared while Actions is off for the organization: declare enabledRepositories, \"none\" to keep it off";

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
		boolean off = actual
				.enabledRepositories() == ActionsEnabledRepositories.NONE;
		ActionsEnabledRepositories enabled = desired.enabledRepositories == null
				? actual.enabledRepositories()
				: PklTypes.enabledRepositories(desired.enabledRepositories);
		if (off && desired.enabledRepositories == null) {
			return outOfReach(OFF, declared());
		}
		var fixes = new ArrayList<>(policy(actual));
		if (enabled == ActionsEnabledRepositories.NONE) {
			return fixes;
		}
		fixes.addAll(allowList(actual));
		fixes.addAll(selectedRepositories(actual, enabled));
		String hidden = off ? hidden(actual) : "";
		return hidden.isEmpty() ? fixes
				: fixes.stream()
						.map(
								fix -> DriftFix.reported(
										fix.items(),
										"GitHub does not show " + hidden
												+ " while Actions is off, and what is stored would apply again unseen: declare "
												+ hidden
								)
						)
						.toList();
	}

	/** What the config declares beside {@code enabledRepositories}. */
	private String[] declared() {
		var paths = new ArrayList<String>();
		if (desired.allowedActions != null) {
			paths.add("allowed_actions");
		}
		if (desired.shaPinningRequired != null) {
			paths.add("sha_pinning_required");
		}
		if (declaresAllowList()) {
			paths.add("selected_actions");
		}
		if (desired.selectedRepositories != null) {
			paths.add("selected_repositories");
		}
		return paths.toArray(String[]::new);
	}

	private boolean declaresAllowList() {
		var list = desired.selectedActions;
		return list != null && (list.githubOwnedAllowed != null
				|| list.verifiedAllowed != null
				|| list.patternsAllowed != null);
	}

	/** What nobody knows: neither GitHub nor the config says it. */
	private String hidden(ActualOrgActionsPermissions actual) {
		var fields = new ArrayList<String>();
		if (desired.allowedActions == null && actual.allowedActions() == null) {
			fields.add("allowedActions");
		}
		if (desired.shaPinningRequired == null
				&& actual.shaPinningRequired() == null) {
			fields.add("shaPinningRequired");
		}
		if (desired.selectedRepositories == null
				&& desired.enabledRepositories == Drifty.ActionsEnabledRepositories.SELECTED) {
			fields.add("selectedRepositories");
		}
		return String.join(" and ", fields);
	}

	private static List<DriftFix> outOfReach(String reason, String... paths) {
		return Arrays.stream(paths)
				.map(
						path -> DriftFix.reported(
								new DriftItem.OutOfReach(path, reason),
								reason
						)
				)
				.toList();
	}

	private List<DriftFix> allowList(ActualOrgActionsPermissions actual) {
		var list = desired.selectedActions;
		if (list == null) {
			return List.of();
		}
		AllowedActions allowed = desired.allowedActions == null
				? actual.allowedActions()
				: PklTypes.allowedActions(desired.allowedActions);
		if (allowed == AllowedActions.SELECTED) {
			return new AllowListFix(
					list.githubOwnedAllowed,
					list.verifiedAllowed,
					list.patternsAllowed,
					() -> ActualTypes
							.selectedActions(client.getOrgSelectedActions(org)),
					request -> client.updateOrgSelectedActions(org, request)
			).detect(actual.selectedActions());
		}
		// Where the config itself wants no list, it is meant to say nothing.
		return desired.allowedActions != null || !declaresAllowList()
				? List.of()
				: outOfReach(
						"applies only under \"selected\", and GitHub "
								+ (allowed == null ? "does not say what it has"
										: "has \"" + ConfigSpelling.of(allowed)
												+ "\"")
								+ ": declare allowedActions = \"selected\"",
						"selected_actions"
				);
	}

	private List<DriftFix> selectedRepositories(
			ActualOrgActionsPermissions actual,
			ActionsEnabledRepositories enabled
	) {
		var wanted = desired.selectedRepositories;
		if (wanted == null) {
			return List.of();
		}
		if (enabled == ActionsEnabledRepositories.SELECTED) {
			if (actual
					.enabledRepositories() != ActionsEnabledRepositories.SELECTED) {
				// Part of the switch.
				return List.of();
			}
			return List.of(
					selectedRepositoriesFix(
							wanted,
							actual.selectedRepositories()
					)
			);
		}
		return desired.enabledRepositories != null ? List.of()
				: outOfReach(
						"applies only under \"selected\", and GitHub has \""
								+ ConfigSpelling.of(enabled)
								+ "\": declare enabledRepositories = \"selected\"",
						"selected_repositories"
				);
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
		// GitHub shows the rest only while Actions is on.
		boolean on = enabled != Drifty.ActionsEnabledRepositories.NONE;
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
							ActualOrgActionsPermissions::shaPinningRequired,
							policy -> policy.shaPinningRequired = shaPinningRequired
					)
			);
		}
		// When GitHub refuses the whole policy the table retries field by
		// field, and each retry has to keep what the one before it changed.
		var latest = new AtomicReference<>(actual);
		boolean off = actual
				.enabledRepositories() == ActionsEnabledRepositories.NONE;
		// A retry that turned Actions on by itself would let run what the
		// refused fields forbid.
		boolean turnsOn = off && enabled != null
				&& enabled != Drifty.ActionsEnabledRepositories.NONE;
		List<String> selection = desired.selectedRepositories;
		boolean switches = selection != null
				&& enabled == Drifty.ActionsEnabledRepositories.SELECTED
				&& actual
						.enabledRepositories() != ActionsEnabledRepositories.SELECTED;
		if (!switches) {
			var table = policyTable(actual, latest, rows);
			return turnsOn ? table.detectAllOrNothing() : table.detect();
		}
		if (off) {
			return policyTable(actual, latest, rows).detectAllOrNothing()
					.stream()
					.map(policy -> switchToSelection(policy, selection))
					.toList();
		}
		// The rest of the policy waits for the selection, so that until then
		// the remembered repositories can do no more than under "all".
		var fixes = new ArrayList<DriftFix>();
		policyTable(actual, latest, rows.subList(0, 1)).detect()
				.forEach(
						policy -> fixes
								.add(switchToSelection(policy, selection))
				);
		fixes.addAll(
				policyTable(actual, latest, rows.subList(1, rows.size()))
						.detect()
		);
		return fixes;
	}

	private SettingTable<Policy, ActualOrgActionsPermissions> policyTable(
			ActualOrgActionsPermissions actual,
			AtomicReference<ActualOrgActionsPermissions> latest,
			List<Setting<Policy, ActualOrgActionsPermissions>> rows
	) {
		return new SettingTable<>(() -> new Policy(latest.get()), policy -> {
			write(policy.request());
			latest.set(
					ActualTypes.orgActionsPermissions(
							client.getOrgActionsPermissions(org),
							null,
							List.of()
					)
			);
			return latest.get();
		}, actual, rows);
	}

	/**
	 * The switch, then the selection, also an empty one. GitHub remembers the
	 * list from last time, even over {@code none}, and answers 409 to reading
	 * or writing it before the switch (tried on 2026-12-26). So in between, the
	 * repositories on that list may run.
	 */
	private DriftFix switchToSelection(DriftFix policy, List<String> wanted) {
		var selection = selectionItem(wanted);
		var items = combine(policy.items(), List.of(selection));
		return new DriftFix(items, () -> {
			String unknown = unknownRepository(wanted);
			if (unknown != null) {
				return allUnfixed(items, unknown);
			}
			var unfixed = new ArrayList<>(
					policy.fix().execute().unfixedItems()
			);
			// Also after a switch that could not be confirmed: it may apply.
			try {
				client.setOrgActionsPermissionsRepositories(org, ids(wanted));
			} catch (GitHubApiException e) {
				unfixed.add(
						new FixResult.Unfixed(
								selection,
								unfixed.isEmpty()
										? "GitHub runs Actions in the repositories on the list from last time: "
												+ e.getMessage()
										: e.getMessage()
						)
				);
			}
			return new FixResult(unfixed);
		});
	}

	/** GitHub shows no list while another choice applies. */
	private static DriftItem selectionItem(List<String> wanted) {
		return new DriftItem.FieldMismatch(
				"selected_repositories",
				wanted,
				null
		);
	}

	private static FixResult allUnfixed(List<DriftItem> items, String reason) {
		return new FixResult(
				items.stream()
						.map(item -> new FixResult.Unfixed(item, reason))
						.toList()
		);
	}

	/** Why the selection cannot be written, or null. */
	private @Nullable String unknownRepository(List<String> names) {
		return names.stream()
				.filter(name -> !repositoryIds.containsKey(name))
				.findFirst()
				.map(name -> "no repository " + name + " in " + org)
				.orElse(null);
	}

	private List<Long> ids(List<String> names) {
		return names.stream().map(repositoryIds::get).toList();
	}

	/**
	 * GitHub refuses {@code allowed_actions} where Actions is being turned off,
	 * and keeps what a request leaves out (tried on 2026-12-26). So turning
	 * Actions off goes out by itself then.
	 */
	private void write(OrgActionsPermissionsRequest request) {
		try {
			client.updateOrgActionsPermissions(org, request);
		} catch (RequestRefusedException e) {
			if (request
					.enabledRepositories() != ActionsEnabledRepositories.NONE) {
				throw e;
			}
			client.updateOrgActionsPermissions(
					org,
					new OrgActionsPermissionsRequest(
							ActionsEnabledRepositories.NONE,
							null,
							null
					)
			);
		}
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
			String unknown = unknownRepository(wanted);
			if (unknown != null) {
				return allUnfixed(items, unknown);
			}
			client.setOrgActionsPermissionsRepositories(org, ids(wanted));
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
