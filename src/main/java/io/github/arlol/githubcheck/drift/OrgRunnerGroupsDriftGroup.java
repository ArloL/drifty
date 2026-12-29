package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.actual.ActualRunnerGroup;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RunnerGroupRequest;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Self-hosted runner groups on an organization, matched by name. A missing
 * group is one POST, which takes the repository selection too; an existing
 * one's settings go to a PATCH and its selection to its own PUT, each its own
 * fix. The group GitHub marks as the default is never extra and never deleted;
 * every other group the config does not declare is deleted by {@code --fix},
 * since a group is nothing but its settings, unless a runner is in it, a larger
 * one is declared to be, or it uses a private network. GitHub refuses to delete
 * one with a self-hosted runner, so holding it back only lets a check say so
 * beforehand. One the organization inherits is the enterprise's: declared, it
 * is reported, since a create would add a second group of that name.
 */
public class OrgRunnerGroupsDriftGroup extends DriftGroup<Drifty.OrgGroupName> {

	private static final String SELECTED = Drifty.RunnerGroupVisibility.SELECTED
			.toString();
	private static final String INHERITED = "belongs to the enterprise, which alone can change it: remove it from the config";

	private static final String NAMED = "not deleted, because the config puts a larger runner into it: add it to runnerGroups or give the runner another group";

	private final Map<String, Drifty.RunnerGroup> desired;
	private final List<ActualRunnerGroup> actual;
	private final Set<String> inherited;
	private final Set<String> largerRunnerGroups;
	private final Map<String, Long> repositoryIds;
	private final GitHubClient client;
	private final String org;

	/**
	 * @param inherited          the names of the enterprise's groups, none of
	 *                           which is in {@code actual}
	 * @param largerRunnerGroups the groups declared larger runners name
	 */
	public OrgRunnerGroupsDriftGroup(
			Map<String, Drifty.RunnerGroup> desired,
			List<ActualRunnerGroup> actual,
			List<String> inherited,
			Collection<String> largerRunnerGroups,
			Map<String, Long> repositoryIds,
			GitHubClient client,
			String org
	) {
		this.desired = Collections
				.unmodifiableMap(new LinkedHashMap<>(desired));
		this.actual = List.copyOf(actual);
		this.inherited = Names.set(inherited);
		this.largerRunnerGroups = Names.set(largerRunnerGroups);
		this.repositoryIds = Names.map(repositoryIds);
		this.client = client;
		this.org = org;
	}

	/**
	 * The ids of the groups {@code --fix} would delete if no self-hosted runner
	 * is in them, which the reader then asks GitHub.
	 */
	public static Set<Long> deleted(
			Map<String, Drifty.RunnerGroup> desired,
			List<ActualRunnerGroup> actual,
			Collection<String> largerRunnerGroups
	) {
		Set<String> named = Names.set(largerRunnerGroups);
		return extra(actual, matches(desired.keySet(), actual)).stream()
				.filter(group -> !named.contains(group.name()))
				.filter(group -> !group.privateNetwork())
				.map(ActualRunnerGroup::id)
				.collect(Collectors.toSet());
	}

	private static List<ActualRunnerGroup> extra(
			List<ActualRunnerGroup> actual,
			Map<String, ActualRunnerGroup> matches
	) {
		return actual.stream()
				.filter(
						group -> !matches.containsValue(group)
								&& !group.isDefault()
				)
				.toList();
	}

	@Override
	public Drifty.OrgGroupName name() {
		return Drifty.OrgGroupName.ORG_RUNNER_GROUPS;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		var fixes = new ArrayList<DriftFix>();
		Map<String, ActualRunnerGroup> matches = matches(
				desired.keySet(),
				actual
		);

		for (var entry : desired.entrySet()) {
			String name = entry.getKey();
			Drifty.RunnerGroup wanted = entry.getValue();
			ActualRunnerGroup current = matches.get(name);
			if (current == null && inherited.contains(name)) {
				fixes.add(
						DriftFix.failed(
								new DriftItem.OutOfReach(name, INHERITED),
								INHERITED
						)
				);
				continue;
			}
			if (current == null) {
				var item = new DriftItem.SectionMissing(name);
				fixes.add(new DriftFix(item, () -> create(item, name, wanted)));
				continue;
			}
			var takesSelection = new AtomicBoolean(
					SELECTED.equals(current.visibility())
			);
			fixes.add(
					new DriftFix(compareSettings(name, wanted, current), () -> {
						client.updateRunnerGroup(
								org,
								current.id(),
								update(name, wanted, current)
						);
						takesSelection.set(true);
						return FixResult.success();
					})
			);
			// Sent to a group that stays "selected" because GitHub refused the
			// PATCH, a list the config does not want would empty it.
			if (wanted.visibility == Drifty.RunnerGroupVisibility.SELECTED) {
				var items = compareNames(
						name + ".selected_repositories",
						wanted.selectedRepositories,
						current.selectedRepositories()
				);
				fixes.add(new DriftFix(items, () -> {
					if (!takesSelection.get()) {
						return unfixAll(
								items,
								"GitHub ignores the list while the group is not \"selected\""
						);
					}
					List<Long> ids = ids(wanted.selectedRepositories);
					if (ids == null) {
						return unknownRepository(
								items,
								wanted.selectedRepositories
						);
					}
					try {
						client.setRunnerGroupRepositories(
								org,
								current.id(),
								ids
						);
					} catch (GitHubApiException e) {
						if (SELECTED.equals(current.visibility())) {
							throw e;
						}
						return FixResult.failed(
								items,
								"the group is \"selected\" now, without any repository: "
										+ e.getMessage()
						);
					}
					return FixResult.success();
				}));
			}
		}

		var deletions = new ArrayList<DriftFix>();
		for (ActualRunnerGroup group : extra(actual, matches)) {
			deletions.add(deletion(group));
		}

		return deletingLast(fixes, deletions);
	}

	private DriftFix deletion(ActualRunnerGroup group) {
		var extra = new DriftItem.SectionExtra(group.name());
		// GitHub's list of the group's runners may not show one that has
		// just moved there.
		if (largerRunnerGroups.contains(group.name())) {
			return DriftFix.failed(extra, NAMED);
		}
		String kept = kept(group);
		return kept == null ? new DriftFix(extra, () -> delete(group))
				: DriftFix.reported(
						new DriftItem.SectionExtra(group.name(), null, kept),
						kept
				);
	}

	/** Why the group stays, as far as the check can tell, or null. */
	private static @Nullable String kept(ActualRunnerGroup group) {
		if (group.privateNetwork()) {
			return "no config could bring back the private network it uses; delete it in the organization's settings on GitHub";
		}
		var reading = group.selfHostedRunners();
		if (reading == null) {
			return "self-hosted runners may be in it: drifty did not ask GitHub";
		}
		return reading.<Optional<String>>fold(
				runners -> runners.isEmpty() ? Optional.empty()
						: Optional.of(
								"self-hosted runners are in it, which need another group first: "
										+ shortened(runners)
						),
				refusal -> Optional
						.of("self-hosted runners may be in it: " + refusal)
		).orElse(null);
	}

	private static String shortened(List<String> names) {
		int more = names.size() - 5;
		return more <= 0 ? String.join(", ", names)
				: String.join(", ", names.subList(0, 5)) + " and " + more
						+ " more";
	}

	/**
	 * GitHub's documentation wants a group's larger runners moved first. What
	 * the API does is not known: it might put them into the default group,
	 * which more repositories may use.
	 */
	private FixResult delete(ActualRunnerGroup group) {
		var item = new DriftItem.SectionExtra(group.name());
		List<String> runners;
		try {
			runners = client.listHostedRunnerNames(org, group.id());
		} catch (GitHubApiException e) {
			return FixResult.unfixed(
					item,
					"not deleted, because larger runners may be in it: "
							+ e.getMessage()
			);
		}
		if (!runners.isEmpty()) {
			return FixResult.unfixed(
					item,
					"not deleted, because larger runners are in it, which need another group first: "
							+ String.join(", ", runners)
			);
		}
		client.deleteRunnerGroup(org, group.id());
		return FixResult.success();
	}

	/** Whether nobody but those the config names may use the group. */
	static boolean inLine(
			String name,
			Drifty.RunnerGroup wanted,
			ActualRunnerGroup current
	) {
		return compareSettings(name, wanted, current).isEmpty()
				&& (wanted.visibility != Drifty.RunnerGroupVisibility.SELECTED
						|| compareNames(
								"",
								wanted.selectedRepositories,
								current.selectedRepositories()
						).isEmpty());
	}

	/**
	 * The group each declared name means. Whether GitHub takes a name in
	 * another case for the same one is not known, and need not be: the group
	 * would be replaced otherwise, and renaming it ends in the same place
	 * without taking its runners away. That does not go for the default group,
	 * which is never replaced.
	 */
	private static Map<String, ActualRunnerGroup> matches(
			Set<String> desired,
			List<ActualRunnerGroup> actual
	) {
		return Names.matchFolded(
				desired,
				actual.stream()
						.filter(
								group -> !group.isDefault()
										|| desired.contains(group.name())
						)
						.toList(),
				ActualRunnerGroup::name
		);
	}

	private static List<DriftItem> compareSettings(
			String name,
			Drifty.RunnerGroup wanted,
			ActualRunnerGroup current
	) {
		return combine(
				compare(name + ".name", name.strip(), current.name()),
				compare(
						name + ".visibility",
						wanted.visibility.toString(),
						current.visibility()
				),
				compare(
						name + ".allows_public_repositories",
						wanted.allowsPublicRepositories,
						current.allowsPublicRepositories()
				),
				compare(
						name + ".restricted_to_workflows",
						wanted.restrictedToWorkflows,
						current.restrictedToWorkflows()
				),
				compare(
						name + ".selected_workflows",
						new HashSet<>(wanted.selectedWorkflows),
						current.selectedWorkflows()
				)
		);
	}

	private FixResult create(
			DriftItem item,
			String name,
			Drifty.RunnerGroup wanted
	) {
		List<Long> ids = null;
		if (wanted.visibility == Drifty.RunnerGroupVisibility.SELECTED) {
			ids = ids(wanted.selectedRepositories);
			if (ids == null) {
				return unknownRepository(
						List.of(item),
						wanted.selectedRepositories
				);
			}
		}
		client.createRunnerGroup(
				org,
				request(name, wanted, wanted.visibility.toString(), ids)
		);
		return FixResult.success();
	}

	/**
	 * Without the visibility unless it changes: a PATCH that names "selected"
	 * empties the group's list, whatever the visibility was (tried on
	 * 2026-12-26). The workflows always, since one that leaves them out clears
	 * them.
	 */
	private static RunnerGroupRequest update(
			String name,
			Drifty.RunnerGroup wanted,
			ActualRunnerGroup current
	) {
		String visibility = wanted.visibility.toString();
		return request(
				name,
				wanted,
				visibility.equals(current.visibility()) ? null : visibility,
				null
		);
	}

	private static RunnerGroupRequest request(
			String name,
			Drifty.RunnerGroup wanted,
			@Nullable String visibility,
			@Nullable List<Long> selectedRepositoryIds
	) {
		return new RunnerGroupRequest(
				name,
				visibility,
				selectedRepositoryIds,
				wanted.allowsPublicRepositories,
				wanted.restrictedToWorkflows,
				wanted.selectedWorkflows
		);
	}

	/** The ids of the named repositories, or null when one is unknown. */
	private @Nullable List<Long> ids(List<String> repositories) {
		var ids = new ArrayList<Long>();
		for (String repository : repositories) {
			Long id = repositoryIds.get(repository);
			if (id == null) {
				return null;
			}
			ids.add(id);
		}
		return ids;
	}

	private FixResult unknownRepository(
			List<DriftItem> items,
			List<String> repositories
	) {
		String missing = repositories.stream()
				.filter(r -> !repositoryIds.containsKey(r))
				.findFirst()
				.orElse("?");
		return unfixAll(items, "no repository " + missing + " in " + org);
	}

	private static FixResult unfixAll(List<DriftItem> items, String reason) {
		return new FixResult(FixResult.Unfixed.together(items, reason));
	}

}
