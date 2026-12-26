package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import io.github.arlol.githubcheck.ConfigSpelling;
import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.PklTypes;
import io.github.arlol.githubcheck.actual.ActualSelfHostedRunners;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.ActionsEnabledRepositories;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepositorySummaryResponse;
import io.github.arlol.githubcheck.client.RequestRefusedException;
import io.github.arlol.githubcheck.client.SelfHostedRunnersPermissions;
import io.github.arlol.githubcheck.drift.SettingTable.Setting;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Which repositories may have self-hosted runners of their own, and the list
 * behind {@code selected}, each compared when the config declares it.
 * <p>
 * GitHub keeps the list apart from the switch and shows it only under
 * {@code selected}, so turning that on applies whatever list is stored. The
 * list therefore goes first, also an empty one, and is read again afterwards.
 * Nobody has tried whether GitHub takes it before the switch. Where it does
 * not, the switch goes first only if every repository may have runners anyway;
 * from {@code none} it would open what nobody has declared.
 */
public class OrgSelfHostedRunnersDriftGroup
		extends DriftGroup<Drifty.OrgGroupName> {

	private static final String ENABLED = "enabled_repositories";
	private static final String SELECTED = "selected_repositories";

	private static final String NO_LIST = "GitHub would apply a list this config does not show: declare selectedRepositories";
	private static final String NOT_FROM_NONE = "GitHub takes no list before \"selected\" is on, and drifty does not turn it on first: the repositories on the stored list could have runners until the new one is written. Turn it on by hand, then run --fix again";

	private static final String UNCONFIRMED = "; \"selected\" is on, but not known to have this list";

	private final Drifty.SelfHostedRunners desired;
	private final @Nullable Reading<ActualSelfHostedRunners> actual;
	private final Map<String, Long> repositoryIds;
	private final GitHubClient client;
	private final String org;

	/**
	 * @param actual        null when the config declares neither field, so
	 *                      nobody asked GitHub
	 * @param repositoryIds the organization's repositories by name, which the
	 *                      list is written as
	 */
	public OrgSelfHostedRunnersDriftGroup(
			Drifty.SelfHostedRunners desired,
			@Nullable Reading<ActualSelfHostedRunners> actual,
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
		return Drifty.OrgGroupName.ORG_SELF_HOSTED_RUNNERS;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		return actual == null ? List.of()
				: actual.fold(this::compare, this::unavailable);
	}

	private List<DriftFix> unavailable(String reason) {
		var items = new ArrayList<DriftItem>();
		if (desired.enabledRepositories != null) {
			items.add(
					new DriftItem.Unavailable(
							ENABLED,
							desired.enabledRepositories,
							reason
					)
			);
		}
		if (desired.selectedRepositories != null) {
			items.add(
					new DriftItem.Unavailable(
							SELECTED,
							desired.selectedRepositories,
							reason
					)
			);
		}
		return List.of(DriftFix.reported(items, reason));
	}

	private List<DriftFix> compare(ActualSelfHostedRunners actual) {
		var has = actual.enabledRepositories();
		var wanted = desired.enabledRepositories == null ? has
				: PklTypes.enabledRepositories(desired.enabledRepositories);
		var list = desired.selectedRepositories;
		if (wanted != ActionsEnabledRepositories.SELECTED) {
			// Where the config itself wants no list, it is meant to say
			// nothing.
			return desired.enabledRepositories != null
					? enabledRepositories(desired.enabledRepositories, has)
					: List.of(outOfReach(has));
		}
		if (has != ActionsEnabledRepositories.SELECTED) {
			return List.of(turnOn(has, list));
		}
		return list == null ? List.of()
				: List.of(
						replaceList(
								list,
								Objects.requireNonNullElse(
										actual.selectedRepositories(),
										List.of()
								)
						)
				);
	}

	private static DriftFix outOfReach(ActionsEnabledRepositories has) {
		String reason = "applies only under \"selected\", and GitHub has \""
				+ ConfigSpelling.of(has)
				+ "\": declare enabledRepositories = \"selected\"";
		return DriftFix
				.reported(new DriftItem.OutOfReach(SELECTED, reason), reason);
	}

	/** {@code all} or {@code none}, neither of which needs a list. */
	private List<DriftFix> enabledRepositories(
			Drifty.ActionsEnabledRepositories wanted,
			ActionsEnabledRepositories has
	) {
		// One setting, so the request is whole before the row is written.
		Setting<ActionsEnabledRepositories, ActionsEnabledRepositories> row = Setting
				.of(ENABLED, wanted.toString(), ConfigSpelling::of, _ -> {
				});
		return new SettingTable<>(
				() -> PklTypes.enabledRepositories(wanted),
				value -> {
					write(value);
					return client.getOrgSelfHostedRunners(org)
							.enabledRepositories();
				},
				has,
				List.of(row)
		).detect();
	}

	private DriftFix turnOn(
			ActionsEnabledRepositories has,
			@Nullable List<String> list
	) {
		var enabled = new DriftItem.FieldMismatch(
				ENABLED,
				ConfigSpelling.of(ActionsEnabledRepositories.SELECTED),
				ConfigSpelling.of(has)
		);
		if (list == null) {
			return DriftFix.reported(
					new DriftItem.FieldMismatch(
							ENABLED,
							enabled.wanted(),
							enabled.got() + " (left alone by --fix: " + NO_LIST
									+ ")"
					),
					NO_LIST
			);
		}
		var items = combine(
				List.<DriftItem>of(enabled),
				compareNames(SELECTED, list, List.of())
		);
		return new DriftFix(
				items,
				() -> withIds(items, list, ids -> turnOn(items, has, list, ids))
		);
	}

	private FixResult turnOn(
			List<DriftItem> items,
			ActionsEnabledRepositories has,
			List<String> list,
			List<Long> ids
	) {
		boolean fromNone = has == ActionsEnabledRepositories.NONE;
		try {
			client.setOrgSelfHostedRunnersRepositories(org, ids);
		} catch (RequestRefusedException e) {
			if (fromNone) {
				return unfixed(
						items,
						NOT_FROM_NONE + " (" + e.getMessage() + ")"
				);
			}
		}
		write(ActionsEnabledRepositories.SELECTED);
		String problem;
		try {
			var now = client.getOrgSelfHostedRunners(org).enabledRepositories();
			if (now != ActionsEnabledRepositories.SELECTED) {
				return unfixed(
						items,
						"GitHub accepted the change but did not apply it: it still reports "
								+ ConfigSpelling.of(now)
				);
			}
			// A list written before the switch may have been ignored.
			if (compareNames(SELECTED, list, storedList()).isEmpty()) {
				return FixResult.success();
			}
			problem = writeList(list, ids);
		} catch (GitHubApiException e) {
			problem = String.valueOf(e.getMessage());
		}
		if (problem == null) {
			return FixResult.success();
		}
		return unfixed(
				items,
				fromNone ? turnOffAgain(problem) : problem + UNCONFIRMED
		);
	}

	/** The stored list would let repositories nobody declared have runners. */
	private String turnOffAgain(String problem) {
		try {
			write(ActionsEnabledRepositories.NONE);
			return problem + "; set back to \"none\"";
		} catch (GitHubApiException e) {
			return problem + UNCONFIRMED
					+ ", and setting it back to \"none\" failed: "
					+ e.getMessage();
		}
	}

	private DriftFix replaceList(List<String> wanted, List<String> got) {
		var items = compareNames(SELECTED, wanted, got);
		return new DriftFix(items, () -> withIds(items, wanted, ids -> {
			String problem = writeList(wanted, ids);
			return problem == null ? FixResult.success()
					: unfixed(items, problem);
		}));
	}

	/** @return why GitHub does not have the list now, or null when it does */
	private @Nullable String writeList(List<String> wanted, List<Long> ids) {
		client.setOrgSelfHostedRunnersRepositories(org, ids);
		var stored = storedList();
		return compareNames(SELECTED, wanted, stored).isEmpty() ? null
				: "GitHub accepted the change but did not apply it: it still reports "
						+ stored;
	}

	private List<String> storedList() {
		return client.getOrgSelfHostedRunnersRepositories(org)
				.stream()
				.map(RepositorySummaryResponse::name)
				.toList();
	}

	private void write(ActionsEnabledRepositories enabled) {
		client.updateOrgSelfHostedRunners(
				org,
				new SelfHostedRunnersPermissions(enabled)
		);
	}

	@FunctionalInterface
	private interface WithIds {

		FixResult write(List<Long> ids);

	}

	/**
	 * A name the organization does not have fails the whole fix before anything
	 * is sent, rather than leaving the repository out.
	 */
	private FixResult withIds(
			List<DriftItem> items,
			List<String> names,
			WithIds write
	) {
		var ids = new ArrayList<Long>();
		for (String name : names) {
			Long id = repositoryIds.get(name);
			if (id == null) {
				return unfixed(items, "no repository " + name + " in " + org);
			}
			ids.add(id);
		}
		return write.write(ids);
	}

	private static FixResult unfixed(List<DriftItem> items, String reason) {
		return new FixResult(
				items.stream()
						.map(item -> new FixResult.Unfixed(item, reason))
						.toList()
		);
	}

}
