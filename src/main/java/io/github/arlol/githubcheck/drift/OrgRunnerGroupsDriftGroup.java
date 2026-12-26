package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.actual.ActualRunnerGroup;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RunnerGroupRequest;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Self-hosted runner groups on an organization, matched by name. A missing
 * group is one POST, which takes the repository selection too; an existing
 * one's settings go to a PATCH and its selection to its own PUT, each its own
 * fix, except where the group changes to {@code selected}
 * ({@link #switchToSelection}). The group GitHub marks as the default is never
 * extra and never deleted; every other group the config does not declare is
 * deleted by {@code --fix}, since a group is nothing but its settings. One the
 * organization inherits is the enterprise's: declared, it is reported, since a
 * create would add a second group of that name.
 */
public class OrgRunnerGroupsDriftGroup extends DriftGroup<Drifty.OrgGroupName> {

	private static final String INHERITED = "belongs to the enterprise, which alone can change it: remove it from the config";

	private final Map<String, Drifty.RunnerGroup> desired;
	private final List<ActualRunnerGroup> actual;
	private final Set<String> inherited;
	private final Map<String, Long> repositoryIds;
	private final GitHubClient client;
	private final String org;

	/**
	 * @param inherited the names of the enterprise's groups, none of which is
	 *                  in {@code actual}
	 */
	public OrgRunnerGroupsDriftGroup(
			Map<String, Drifty.RunnerGroup> desired,
			List<ActualRunnerGroup> actual,
			List<String> inherited,
			Map<String, Long> repositoryIds,
			GitHubClient client,
			String org
	) {
		this.desired = Collections
				.unmodifiableMap(new LinkedHashMap<>(desired));
		this.actual = List.copyOf(actual);
		this.inherited = Names.set(inherited);
		this.repositoryIds = Names.map(repositoryIds);
		this.client = client;
		this.org = org;
	}

	@Override
	public Drifty.OrgGroupName name() {
		return Drifty.OrgGroupName.ORG_RUNNER_GROUPS;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		var fixes = new ArrayList<DriftFix>();
		Map<String, ActualRunnerGroup> matches = matches();

		for (var entry : desired.entrySet()) {
			String name = entry.getKey();
			Drifty.RunnerGroup wanted = entry.getValue();
			ActualRunnerGroup current = matches.get(name);
			if (current == null && inherited.contains(name)) {
				fixes.add(
						DriftFix.reported(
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
			if (wanted.visibility == Drifty.RunnerGroupVisibility.SELECTED
					&& !"selected".equals(current.visibility())) {
				fixes.add(switchToSelection(name, wanted, current));
				continue;
			}
			fixes.add(
					new DriftFix(compareSettings(name, wanted, current), () -> {
						client.updateRunnerGroup(
								org,
								current.id(),
								request(name, wanted, null)
						);
						return FixResult.success();
					})
			);
			boolean selected = wanted.visibility == Drifty.RunnerGroupVisibility.SELECTED
					|| "selected".equals(current.visibility());
			if (selected) {
				var items = compareNames(
						name + ".selected_repositories",
						wanted.selectedRepositories,
						current.selectedRepositories()
				);
				fixes.add(new DriftFix(items, () -> {
					List<Long> ids = ids(wanted.selectedRepositories);
					if (ids == null) {
						return unfixAll(items, wanted.selectedRepositories);
					}
					client.setRunnerGroupRepositories(org, current.id(), ids);
					return FixResult.success();
				}));
			}
		}

		var deletions = new ArrayList<DriftFix>();
		for (ActualRunnerGroup group : actual) {
			if (!matches.containsValue(group) && !group.isDefault()) {
				deletions.add(
						new DriftFix(
								new DriftItem.SectionExtra(group.name()),
								() -> {
									client.deleteRunnerGroup(org, group.id());
									return FixResult.success();
								}
						)
				);
			}
		}

		return deletingLast(fixes, deletions);
	}

	/**
	 * Until the selection is written, the one GitHub remembers applies, and by
	 * GitHub's description a repository is added only under {@code selected}.
	 * So the first PATCH gives those repositories nothing they did not have,
	 * and what the config loosens follows the selection.
	 */
	private DriftFix switchToSelection(
			String name,
			Drifty.RunnerGroup wanted,
			ActualRunnerGroup current
	) {
		var items = combine(
				compareSettings(name, wanted, current),
				List.<DriftItem>of(
						new DriftItem.FieldMismatch(
								name + ".selected_repositories",
								wanted.selectedRepositories,
								null
						)
				)
		);
		return new DriftFix(items, () -> {
			List<Long> ids = ids(wanted.selectedRepositories);
			if (ids == null) {
				return unfixAll(items, wanted.selectedRepositories);
			}
			var narrowed = new RunnerGroupRequest(
					current.name(),
					Drifty.RunnerGroupVisibility.SELECTED.toString(),
					null,
					// Under "private" no public repository had the group.
					current.allowsPublicRepositories()
							&& "all".equals(current.visibility()),
					current.restrictedToWorkflows(),
					current.selectedWorkflows().stream().sorted().toList()
			);
			client.updateRunnerGroup(org, current.id(), narrowed);
			client.setRunnerGroupRepositories(org, current.id(), ids);
			var whole = request(name, wanted, null);
			if (!whole.equals(narrowed)) {
				client.updateRunnerGroup(org, current.id(), whole);
			}
			return FixResult.success();
		});
	}

	/**
	 * The group each declared name means. Whether GitHub takes a name in
	 * another case for the same one is not known, and need not be: the group
	 * would be replaced otherwise, and renaming it ends in the same place
	 * without taking its runners away. That does not go for the default group,
	 * which is never replaced.
	 */
	private Map<String, ActualRunnerGroup> matches() {
		return Names.matchFolded(
				desired.keySet(),
				actual.stream()
						.filter(
								group -> !group.isDefault()
										|| desired.containsKey(group.name())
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
				return unfixAll(List.of(item), wanted.selectedRepositories);
			}
		}
		client.createRunnerGroup(org, request(name, wanted, ids));
		return FixResult.success();
	}

	private static RunnerGroupRequest request(
			String name,
			Drifty.RunnerGroup wanted,
			@Nullable List<Long> selectedRepositoryIds
	) {
		return new RunnerGroupRequest(
				name,
				wanted.visibility.toString(),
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

	private FixResult unfixAll(
			List<DriftItem> items,
			List<String> repositories
	) {
		String missing = repositories.stream()
				.filter(r -> !repositoryIds.containsKey(r))
				.findFirst()
				.orElse("?");
		String reason = "no repository " + missing + " in " + org;
		return new FixResult(
				items.stream()
						.map(item -> new FixResult.Unfixed(item, reason))
						.toList()
		);
	}

}
