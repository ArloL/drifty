package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

import io.github.arlol.githubcheck.ConfigSpelling;
import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.PklTypes;
import io.github.arlol.githubcheck.actual.ActualOrgImmutableReleases;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.ActionsEnabledRepositories;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.OrgImmutableReleasesRequest;
import io.github.arlol.githubcheck.client.OutcomeUnknownException;
import io.github.arlol.githubcheck.client.SelectedRepositoriesResponse;
import io.github.arlol.githubcheck.drift.SettingTable.Setting;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * For which repositories an organization enforces immutable releases, and the
 * list behind {@code selected}, each compared when the config declares it.
 * <p>
 * A release published under it stays immutable for good, so no write may
 * enforce it anywhere the config does not say. GitHub remembers the list while
 * another value applies and takes a new one in the request that switches to
 * {@code selected}, so the switch always carries it. An empty one it ignores
 * there and keeps the old, so that switch is made only where everything was
 * enforced before (all tried on 2026-12-26).
 */
public class OrgImmutableReleasesDriftGroup
		extends DriftGroup<Drifty.OrgGroupName> {

	private static final String ENFORCED = "enforced_repositories";
	private static final String SELECTED = "selected_repositories";

	private static final String NO_LIST = "GitHub would apply a list this config does not show: declare selectedRepositories";

	private static final String EMPTY_LIST = "GitHub ignores an empty list sent with this switch and would enforce the one it remembers: declare enforcedRepositories = \"none\" instead";

	private static final String NOT_APPLIED = "GitHub accepted the change but did not apply it: it still reports ";

	private final Drifty.OrgImmutableReleases desired;
	private final @Nullable Reading<ActualOrgImmutableReleases> actual;
	private final Map<String, Long> repositoryIds;
	private final GitHubClient client;
	private final String org;

	/**
	 * @param actual        null when the config declares neither field, so
	 *                      nobody asked GitHub
	 * @param repositoryIds the organization's repositories by name, which the
	 *                      list is written as
	 */
	public OrgImmutableReleasesDriftGroup(
			Drifty.OrgImmutableReleases desired,
			@Nullable Reading<ActualOrgImmutableReleases> actual,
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
		return Drifty.OrgGroupName.ORG_IMMUTABLE_RELEASES;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		return actual == null ? List.of()
				: actual.fold(this::compare, this::unavailable);
	}

	private List<DriftFix> unavailable(String reason) {
		var items = new ArrayList<DriftItem>();
		if (desired.enforcedRepositories != null) {
			items.add(
					new DriftItem.Unavailable(
							ENFORCED,
							desired.enforcedRepositories,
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

	private List<DriftFix> compare(ActualOrgImmutableReleases actual) {
		var has = actual.enforcedRepositories();
		var declared = desired.enforcedRepositories;
		var list = desired.selectedRepositories;
		if (declared != null
				&& declared != Drifty.ActionsEnabledRepositories.SELECTED) {
			return allOrNone(declared, has);
		}
		if (has != ActionsEnabledRepositories.SELECTED) {
			return List
					.of(declared == null ? outOfReach(has) : turnOn(has, list));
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
				+ "\": declare enforcedRepositories = \"selected\"";
		return DriftFix
				.failed(new DriftItem.OutOfReach(SELECTED, reason), reason);
	}

	/** Neither needs a list. */
	private List<DriftFix> allOrNone(
			Drifty.ActionsEnabledRepositories wanted,
			ActionsEnabledRepositories has
	) {
		// One setting, so the request is whole before the row is written.
		Setting<ActionsEnabledRepositories, ActionsEnabledRepositories> row = Setting
				.of(ENFORCED, wanted.toString(), ConfigSpelling::of, _ -> {
				});
		return new SettingTable<>(
				() -> PklTypes.enabledRepositories(wanted),
				value -> {
					client.updateOrgImmutableReleases(
							org,
							new OrgImmutableReleasesRequest(value, null)
					);
					return enforced();
				},
				has,
				List.of(row)
		).detect();
	}

	private DriftFix turnOn(
			ActionsEnabledRepositories has,
			@Nullable List<String> list
	) {
		String wanted = ConfigSpelling.of(ActionsEnabledRepositories.SELECTED);
		String got = ConfigSpelling.of(has);
		if (list == null
				|| list.isEmpty() && has == ActionsEnabledRepositories.NONE) {
			String reason = list == null ? NO_LIST : EMPTY_LIST;
			var item = new DriftItem.FieldMismatch(
					ENFORCED,
					wanted,
					got + (list == null ? " (left alone" : " (not written")
							+ " by --fix: " + reason + ")"
			);
			// Without a list the switch would enforce what nobody declared; an
			// empty one no request can bring about.
			return list == null ? DriftFix.reported(item, reason)
					: DriftFix.failed(item, reason);
		}
		var items = combine(
				List.<DriftItem>of(
						new DriftItem.FieldMismatch(ENFORCED, wanted, got)
				),
				compareNames(SELECTED, list, List.of())
		);
		return new DriftFix(
				items,
				() -> withIds(items, list, ids -> turnOn(has, list, ids))
		);
	}

	/** @return why GitHub does not enforce it as declared, or null */
	private @Nullable String turnOn(
			ActionsEnabledRepositories has,
			List<String> list,
			List<Long> ids
	) {
		String unclear = null;
		try {
			client.updateOrgImmutableReleases(
					org,
					new OrgImmutableReleasesRequest(
							ActionsEnabledRepositories.SELECTED,
							ids
					)
			);
		} catch (OutcomeUnknownException e) {
			// What GitHub has now says whether it went through.
			unclear = e.getMessage();
		}
		String problem;
		try {
			var now = enforced();
			if (now != ActionsEnabledRepositories.SELECTED) {
				return unclear != null ? unclear
						: NOT_APPLIED + ConfigSpelling.of(now);
			}
			// It keeps the one it remembers where this one is empty.
			problem = compareNames(SELECTED, list, storedList()).isEmpty()
					? null
					: writeList(list, ids);
		} catch (GitHubApiException e) {
			problem = String.valueOf(e.getMessage());
		}
		if (problem == null) {
			return null;
		}
		return (unclear == null ? "" : unclear + "; ") + problem + "; "
				+ (has == ActionsEnabledRepositories.NONE ? turnOffAgain()
						: inForce());
	}

	/** The old list would make releases immutable that nobody declared. */
	private String turnOffAgain() {
		String failed = null;
		try {
			client.updateOrgImmutableReleases(
					org,
					new OrgImmutableReleasesRequest(
							ActionsEnabledRepositories.NONE,
							null
					)
			);
		} catch (GitHubApiException e) {
			failed = String.valueOf(e.getMessage());
		}
		try {
			var now = enforced();
			if (now == ActionsEnabledRepositories.NONE) {
				return "set back to \"none\"";
			}
			if (failed == null) {
				failed = NOT_APPLIED + ConfigSpelling.of(now);
			}
		} catch (GitHubApiException e) {
			if (failed == null) {
				failed = String.valueOf(e.getMessage());
			}
		}
		return "not known to be back at \"none\": " + failed + "; " + inForce();
	}

	/** GitHub shows a list only while {@code selected} is on. */
	private String inForce() {
		try {
			return "\"selected\" is on with the list " + storedList();
		} catch (GitHubApiException _) {
			return "\"selected\" may be on with another list than this one";
		}
	}

	/** By its own request, which GitHub refuses under another value. */
	private DriftFix replaceList(List<String> wanted, List<String> got) {
		var items = compareNames(SELECTED, wanted, got);
		return new DriftFix(
				items,
				() -> withIds(items, wanted, ids -> writeList(wanted, ids))
		);
	}

	/** @return why GitHub does not have the list now, or null when it does */
	private @Nullable String writeList(List<String> wanted, List<Long> ids) {
		client.setOrgImmutableReleasesRepositories(org, ids);
		var stored = storedList();
		return compareNames(SELECTED, wanted, stored).isEmpty() ? null
				: NOT_APPLIED + stored;
	}

	private ActionsEnabledRepositories enforced() {
		return client.getOrgImmutableReleases(org).enforcedRepositories();
	}

	private List<String> storedList() {
		return client.getOrgImmutableReleasesRepositories(org)
				.stream()
				.map(SelectedRepositoriesResponse.Repository::name)
				.toList();
	}

	/**
	 * A name the organization does not have fails the whole fix before anything
	 * is sent, rather than leaving the repository out.
	 *
	 * @param write answers why it failed, or null
	 */
	private FixResult withIds(
			List<DriftItem> items,
			List<String> names,
			Function<List<Long>, @Nullable String> write
	) {
		var ids = new ArrayList<Long>();
		for (String name : names) {
			Long id = repositoryIds.get(name);
			if (id == null) {
				return unfixed(items, "no repository " + name + " in " + org);
			}
			ids.add(id);
		}
		// Refused at once, the write throws.
		String problem = write.apply(ids);
		return problem == null ? FixResult.success()
				: FixResult.failed(items, problem);
	}

	private static FixResult unfixed(List<DriftItem> items, String reason) {
		return new FixResult(FixResult.Unfixed.together(items, reason));
	}

}
