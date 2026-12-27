package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.stream.Stream;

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
 * ({@link #switchToSelection}). The rest of the policy may loosen something, so
 * it waits until fewer repositories are selected ({@link Gate}). It may tighten
 * something too, so a repository new on the list waits for it
 * ({@link #additionsLast}), and so does opening to all of them where the
 * allow-list changes ({@link #openingLast}).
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

	private static final String ENABLED = "enabled_repositories";

	private static final String SHA_PINNING = "sha_pinning_required";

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
		var gate = new Gate();
		boolean switches = enabled == ActionsEnabledRepositories.SELECTED
				&& actual
						.enabledRepositories() != ActionsEnabledRepositories.SELECTED;
		var policy = policy(actual, switches, gate);
		if (enabled == ActionsEnabledRepositories.NONE) {
			return policy;
		}
		var allowList = allowList(actual);
		var selection = selectedRepositories(actual, enabled);
		var fixes = new ArrayList<DriftFix>();
		var rest = Stream.concat(policy.stream(), allowList.stream())
				.filter(fix -> fix.actionable() && !fix.items().isEmpty())
				.toList();
		if (!rest.isEmpty() && selects(actual, enabled)) {
			fixes.add(additionsLast(actual, rest, selection));
			Stream.concat(policy.stream(), allowList.stream())
					.filter(fix -> !fix.actionable())
					.forEach(fixes::add);
		} else if (deselects(actual, enabled)) {
			fixes.addAll(gate.openedBy(selection));
			fixes.addAll(gate.hold(policy));
			fixes.addAll(gate.hold(allowList));
		} else if (opens(actual) && allowList.stream()
				.anyMatch(fix -> fix.actionable() && !fix.items().isEmpty())) {
			fixes.add(openingLast(actual, allowList));
		} else {
			fixes.addAll(policy);
			fixes.addAll(switches ? gate.hold(allowList) : allowList);
			fixes.addAll(selection);
		}
		String hidden = off ? hidden(actual) : "";
		if (hidden.isEmpty()) {
			return fixes;
		}
		// What the config has wrong counts first, or this would hide it.
		String unknown = enabled == ActionsEnabledRepositories.SELECTED
				&& desired.selectedRepositories != null
						? unknownRepository(desired.selectedRepositories)
						: null;
		String reason = "GitHub does not show " + hidden
				+ " while Actions is off, and what is stored would apply again unseen: declare "
				+ hidden;
		return fixes.stream().map(fix -> {
			if (!fix.actionable()) {
				return fix;
			}
			return unknown != null ? DriftFix.failed(fix.items(), unknown)
					: DriftFix.reported(fix.items(), reason);
		}).toList();
	}

	/** What the config declares beside {@code enabledRepositories}. */
	private String[] declared() {
		var paths = new ArrayList<String>();
		if (desired.allowedActions != null) {
			paths.add("allowed_actions");
		}
		if (desired.shaPinningRequired != null) {
			paths.add(SHA_PINNING);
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
						path -> DriftFix.failed(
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

	/** Whether a list that applies is to get another repository. */
	private boolean selects(
			ActualOrgActionsPermissions actual,
			ActionsEnabledRepositories enabled
	) {
		return desired.selectedRepositories != null
				&& enabled == ActionsEnabledRepositories.SELECTED
				&& actual
						.enabledRepositories() == ActionsEnabledRepositories.SELECTED
				&& !Names
						.without(
								desired.selectedRepositories,
								actual.selectedRepositories()
						)
						.isEmpty();
	}

	/**
	 * A repository new on the list must not run Actions under the old policy,
	 * nor one that is to leave it under a looser new one. So the list goes out
	 * twice: first without the ones that leave, then, after the policy and the
	 * allow-list, with the new ones, and that only if nothing failed.
	 */
	private DriftFix additionsLast(
			ActualOrgActionsPermissions actual,
			List<DriftFix> rest,
			List<DriftFix> selection
	) {
		List<String> wanted = Objects
				.requireNonNull(desired.selectedRepositories, "it selects");
		List<String> got = actual.selectedRepositories();
		var selected = selection.stream()
				.flatMap(fix -> fix.items().stream())
				.toList();
		var others = rest.stream()
				.flatMap(fix -> fix.items().stream())
				.toList();
		Set<String> added = Names.without(wanted, got);
		boolean removes = !Names.without(got, wanted).isEmpty();
		return new DriftFix(combine(others, selected), () -> {
			String unknown = unknownRepository(wanted);
			if (unknown != null) {
				return combined(
						removes ? held(others, unknown) : execute(rest),
						allUnfixed(selected, unknown)
				);
			}
			if (removes) {
				try {
					select(
							wanted.stream()
									.filter(name -> !added.contains(name))
									.toList()
					);
				} catch (GitHubApiException e) {
					return combined(
							held(others, e.getMessage()),
							allUnfixed(selected, e.getMessage())
					);
				}
			}
			String after = removes ? "the others are off the list, but " : "";
			var result = execute(rest);
			if (!result.unfixedItems().isEmpty()) {
				return combined(
						result,
						FixResult.failed(
								selected,
								after + "not added: " + String.join(
										", ",
										added
								) + ", because Actions would run there under the policy GitHub has now: "
										+ result.unfixedItems()
												.getFirst()
												.reason()
						)
				);
			}
			try {
				select(wanted);
				return FixResult.success();
			} catch (GitHubApiException e) {
				return removes ? FixResult.failed(
						selected,
						after + "not added: " + String.join(", ", added) + ": "
								+ e.getMessage()
				) : allUnfixed(selected, e.getMessage());
			}
		});
	}

	private void select(List<String> names) {
		client.setOrgActionsPermissionsRepositories(org, ids(names));
	}

	private static FixResult execute(List<DriftFix> fixes) {
		return combined(
				fixes.stream()
						.map(fix -> fix.fix().execute())
						.toArray(FixResult[]::new)
		);
	}

	private static FixResult combined(FixResult... results) {
		return new FixResult(
				Arrays.stream(results)
						.flatMap(result -> result.unfixedItems().stream())
						.toList()
		);
	}

	private static FixResult held(
			List<DriftItem> items,
			@Nullable String reason
	) {
		return FixResult.failed(
				items,
				"not sent, because the change to the selected repositories failed: "
						+ reason
		);
	}

	/** Whether a repository is to be taken off a list that applies. */
	private boolean deselects(
			ActualOrgActionsPermissions actual,
			ActionsEnabledRepositories enabled
	) {
		return desired.selectedRepositories != null
				&& enabled == ActionsEnabledRepositories.SELECTED
				&& actual
						.enabledRepositories() == ActionsEnabledRepositories.SELECTED
				&& !Names
						.without(
								actual.selectedRepositories(),
								desired.selectedRepositories
						)
						.isEmpty();
	}

	private boolean opens(ActualOrgActionsPermissions actual) {
		return desired.enabledRepositories == Drifty.ActionsEnabledRepositories.ALL
				&& actual
						.enabledRepositories() == ActionsEnabledRepositories.SELECTED;
	}

	/**
	 * All repositories must not run Actions under the old allow-list. GitHub
	 * takes the new one only under {@code allowed_actions = "selected"}, so
	 * what the policy needs for that goes first, and the opening last, if
	 * nothing failed. Pinning is switched on before the list, and off after it:
	 * in between, nobody may run what neither the old nor the new policy
	 * allows.
	 */
	private DriftFix openingLast(
			ActualOrgActionsPermissions actual,
			List<DriftFix> allowList
	) {
		Predicate<Setting<Policy, ActualOrgActionsPermissions>> waits = row -> ENABLED
				.equals(row.path())
				|| SHA_PINNING.equals(row.path())
						&& Boolean.FALSE.equals(row.wanted());
		var rows = rows();
		var latest = new AtomicReference<>(actual);
		var first = combine(
				policyTable(
						actual,
						latest,
						rows.stream().filter(waits.negate()).toList()
				).detect(),
				allowList
		);
		var last = policyTable(
				actual,
				latest,
				rows.stream().filter(waits).toList()
		).detectAllOrOnly(row -> !ENABLED.equals(row.path()));
		var opening = last.stream()
				.flatMap(fix -> fix.items().stream())
				.toList();
		return new DriftFix(
				combine(
						first.stream()
								.flatMap(fix -> fix.items().stream())
								.toList(),
						opening
				),
				() -> {
					var result = execute(first);
					return result.unfixedItems().isEmpty() ? execute(last)
							: combined(
									result,
									FixResult.failed(
											opening,
											"not sent, because all repositories would run Actions under the policy GitHub has now: "
													+ result.unfixedItems()
															.getFirst()
															.reason()
									)
							);
				}
		);
	}

	/** What the config declares of the policy. */
	private List<Setting<Policy, ActualOrgActionsPermissions>> rows() {
		var rows = new ArrayList<Setting<Policy, ActualOrgActionsPermissions>>();
		Drifty.ActionsEnabledRepositories enabled = desired.enabledRepositories;
		if (enabled != null) {
			rows.add(
					Setting.of(
							ENABLED,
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
							SHA_PINNING,
							shaPinningRequired,
							ActualOrgActionsPermissions::shaPinningRequired,
							policy -> policy.shaPinningRequired = shaPinningRequired
					)
			);
		}
		return rows;
	}

	private List<DriftFix> policy(
			ActualOrgActionsPermissions actual,
			boolean switches,
			Gate gate
	) {
		var rows = rows();
		// GitHub shows the rest only while Actions is on.
		boolean on = desired.enabledRepositories != Drifty.ActionsEnabledRepositories.NONE;
		// When GitHub refuses the whole policy the table retries field by
		// field, and each retry has to keep what the one before it changed.
		var latest = new AtomicReference<>(actual);
		boolean off = actual
				.enabledRepositories() == ActionsEnabledRepositories.NONE;
		List<String> selection = desired.selectedRepositories;
		if (switches && !off) {
			var fixes = new ArrayList<DriftFix>();
			var first = policyTable(actual, latest, rows.subList(0, 1))
					.detect();
			fixes.addAll(
					selection == null ? gate.openedBy(first)
							: switchToSelection(first, selection, false, gate)
			);
			fixes.addAll(
					gate.hold(
							policyTable(
									actual,
									latest,
									rows.subList(1, rows.size())
							).detect()
					)
			);
			return fixes;
		}
		var table = policyTable(actual, latest, rows);
		if (off && on) {
			// A retry that turned Actions on by itself would let run what the
			// refused fields forbid.
			var fixes = table.detectAllOrNothing();
			return switches && selection != null
					? switchToSelection(fixes, selection, true, gate)
					: fixes;
		}
		// Nor may a retry open to all repositories without the rest.
		return opens(actual)
				? table.detectAllOrOnly(row -> !ENABLED.equals(row.path()))
				: table.detect();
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

	private List<DriftFix> switchToSelection(
			List<DriftFix> policies,
			List<String> wanted,
			boolean turnsOn,
			Gate gate
	) {
		return policies.stream()
				.map(policy -> switchToSelection(policy, wanted, turnsOn, gate))
				.toList();
	}

	/**
	 * The switch, then the selection, also an empty one. GitHub remembers the
	 * list from last time, even over {@code none}, and answers 409 to reading
	 * or writing it before the switch (tried on 2026-12-26). So in between, the
	 * repositories on that list may run.
	 *
	 * @param turnsOn the policy went along with the switch. What is left is the
	 *                allow-list, and once Actions is on, the declared one is
	 *                better than the stored one, whatever became of the
	 *                selection
	 */
	private DriftFix switchToSelection(
			DriftFix policy,
			List<String> wanted,
			boolean turnsOn,
			Gate gate
	) {
		var selection = selectionItem(wanted);
		var items = combine(policy.items(), List.of(selection));
		return new DriftFix(items, () -> {
			String unknown = unknownRepository(wanted);
			if (unknown != null) {
				gate.closed = unknown;
				return allUnfixed(items, unknown);
			}
			var unfixed = new ArrayList<>(
					policy.fix().execute().unfixedItems()
			);
			boolean switched = unfixed.isEmpty();
			boolean written = true;
			// Also after a switch that could not be confirmed: it may apply.
			try {
				select(wanted);
			} catch (GitHubApiException e) {
				written = false;
				// Unless the plan kept GitHub from switching, it may have.
				boolean refused = unfixed.stream()
						.anyMatch(FixResult.Unfixed::unavailable);
				unfixed.addAll(
						(refused ? FixResult.unfixed(selection, e.getMessage())
								: FixResult.failed(
										selection,
										switched ? "GitHub runs Actions in the repositories on the list from last time: "
												+ e.getMessage()
												: e.getMessage()
								)).unfixedItems()
				);
			}
			var result = new FixResult(unfixed);
			// GitHub takes the list only once Actions is on.
			gate.after(
					turnsOn && (switched || written) ? FixResult.success()
							: result
			);
			return result;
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

	private static FixResult allUnfixed(
			List<DriftItem> items,
			@Nullable String reason
	) {
		return new FixResult(FixResult.Unfixed.together(items, reason));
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
			try {
				select(wanted);
			} catch (GitHubApiException e) {
				return allUnfixed(items, e.getMessage());
			}
			return FixResult.success();
		});
	}

	/**
	 * Holds the rest of the policy back until fewer repositories are selected:
	 * sent before, or after a failure, it could loosen Actions for those that
	 * are to lose it.
	 */
	private static final class Gate {

		private @Nullable String closed = "it did not finish";

		private void after(FixResult result) {
			closed = result.unfixedItems().isEmpty() ? null
					: String.valueOf(result.unfixedItems().getFirst().reason());
		}

		private List<DriftFix> openedBy(List<DriftFix> fixes) {
			return fixes.stream().map(fix -> new DriftFix(fix.items(), () -> {
				var result = fix.fix().execute();
				after(result);
				return result;
			}, fix.actionable())).toList();
		}

		private List<DriftFix> hold(List<DriftFix> fixes) {
			return fixes.stream()
					.map(
							fix -> !fix.actionable() ? fix
									: new DriftFix(
											fix.items(),
											() -> closed == null
													? fix.fix().execute()
													: held(fix.items(), closed)
									)
					)
					.toList();
		}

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
