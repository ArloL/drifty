package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import io.github.arlol.githubcheck.ConfigSpelling;
import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.PklTypes;
import io.github.arlol.githubcheck.actual.ActualRepositorySelection;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.ActionsEnabledRepositories;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.OutcomeUnknownException;
import io.github.arlol.githubcheck.client.RepositorySummaryResponse;
import io.github.arlol.githubcheck.drift.SettingTable.Setting;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * An organization's setting for all, selected or no repositories, and the list
 * behind {@code selected}, each compared when the config declares it.
 * <p>
 * GitHub takes and shows the list only under {@code selected}, answers 409
 * otherwise, and remembers it meanwhile (tried on 2026-12-26 with
 * {@link OrgSelfHostedRunnersDriftGroup}). So the old list applies from the
 * switch until the next request, which always writes the declared one, also
 * where it is empty.
 */
abstract class OrgRepositorySelectionDriftGroup
		extends DriftGroup<Drifty.OrgGroupName> {

	private static final String ENABLED = "enabled_repositories";
	private static final String SELECTED = "selected_repositories";

	private static final String NO_LIST = "GitHub would apply a list this config does not show: declare selectedRepositories";

	private static final String UNCONFIRMED = "; \"selected\" is on, but not known to have this list";

	private static final String UNKNOWN = "; \"selected\" may be on all the same, with the list from before";

	private final Drifty.@Nullable ActionsEnabledRepositories enabledRepositories;
	private final @Nullable List<String> selectedRepositories;
	private final @Nullable Reading<ActualRepositorySelection> actual;
	private final Map<String, Long> repositoryIds;
	private final String org;

	/**
	 * @param actual        null when the config declares neither field, so
	 *                      nobody asked GitHub
	 * @param repositoryIds the organization's repositories by name, which the
	 *                      list is written as
	 */
	OrgRepositorySelectionDriftGroup(
			Drifty.@Nullable ActionsEnabledRepositories enabledRepositories,
			@Nullable List<String> selectedRepositories,
			@Nullable Reading<ActualRepositorySelection> actual,
			Map<String, Long> repositoryIds,
			String org
	) {
		this.enabledRepositories = enabledRepositories;
		this.selectedRepositories = selectedRepositories == null ? null
				: List.copyOf(selectedRepositories);
		this.actual = actual;
		this.repositoryIds = Names.map(repositoryIds);
		this.org = org;
	}

	abstract ActionsEnabledRepositories read();

	abstract void write(ActionsEnabledRepositories enabled);

	abstract List<RepositorySummaryResponse> readList();

	abstract void writeList(List<Long> repositoryIds);

	@Override
	protected List<DriftFix> detectDrift() {
		return actual == null ? List.of()
				: actual.fold(this::compare, this::unavailable);
	}

	private List<DriftFix> unavailable(String reason) {
		var items = new ArrayList<DriftItem>();
		if (enabledRepositories != null) {
			items.add(
					new DriftItem.Unavailable(
							ENABLED,
							enabledRepositories,
							reason
					)
			);
		}
		if (selectedRepositories != null) {
			items.add(
					new DriftItem.Unavailable(
							SELECTED,
							selectedRepositories,
							reason
					)
			);
		}
		return List.of(DriftFix.reported(items, reason));
	}

	private List<DriftFix> compare(ActualRepositorySelection actual) {
		var has = actual.enabledRepositories();
		var wanted = enabledRepositories == null ? has
				: PklTypes.enabledRepositories(enabledRepositories);
		var list = selectedRepositories;
		if (wanted != ActionsEnabledRepositories.SELECTED) {
			// Where the config itself wants no list, it is meant to say
			// nothing.
			return enabledRepositories != null
					? enabledRepositories(enabledRepositories, has)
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
					return read();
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
		try {
			write(ActionsEnabledRepositories.SELECTED);
		} catch (OutcomeUnknownException e) {
			return unfixed(
					items,
					has == ActionsEnabledRepositories.NONE
							? turnOffAgain(String.valueOf(e.getMessage()))
							: e.getMessage() + UNKNOWN
			);
		}
		String problem;
		try {
			problem = writeList(list, ids);
		} catch (GitHubApiException e) {
			problem = String.valueOf(e.getMessage());
		}
		if (problem == null) {
			return FixResult.success();
		}
		return unfixed(
				items,
				has == ActionsEnabledRepositories.NONE ? turnOffAgain(problem)
						: problem + UNCONFIRMED
		);
	}

	/** The old list would let repositories nobody declared have runners. */
	private String turnOffAgain(String problem) {
		try {
			write(ActionsEnabledRepositories.NONE);
			return problem + "; set back to \"none\"";
		} catch (GitHubApiException e) {
			return problem + UNKNOWN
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
		writeList(ids);
		var stored = storedList();
		return compareNames(SELECTED, wanted, stored).isEmpty() ? null
				: "GitHub accepted the change but did not apply it: it still reports "
						+ stored;
	}

	private List<String> storedList() {
		return readList().stream()
				.map(RepositorySummaryResponse::name)
				.toList();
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
