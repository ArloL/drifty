package io.github.arlol.githubcheck.drift;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.actual.ActualActionsPolicy;
import io.github.arlol.githubcheck.actual.RepositoryCondition;
import io.github.arlol.githubcheck.client.BranchPattern;

/**
 * {@link PullRequestTargetBlock} for an organization's policies: the same in
 * each public repository one of them covers, except that a disabled one does
 * not count (tried on 2026-12-26).
 * <p>
 * drifty does not read which repositories have which custom property. So each
 * repository stands for several: with none of the properties the policies ask
 * for, and with every few of them.
 */
final class OrgPullRequestTargetBlock implements ActionsPolicyWrites.Block {

	/** One that is still to come. */
	private static final String ANY_OTHER = "any other public repository";

	/**
	 * A change opens a workflow because of at most this many conditions: that
	 * of the policy that lifts GitHub's block, those of the changed one before
	 * and after, and that of a declared one that does not allow the event.
	 */
	private static final int CONDITIONS = 4;

	/**
	 * Repositories no policy tells apart.
	 *
	 * @param repository one of them, null for {@link #ANY_OTHER}
	 * @param properties the conditions by property that match
	 * @param own        the policies of the repository itself, as far as known
	 */
	private record Place(
			Set<String> names,
			@Nullable String repository,
			Set<RepositoryCondition> properties,
			List<ActualActionsPolicy> own,
			PullRequestTargetBlock block
	) {

		List<ActualActionsPolicy> at(Collection<ActualActionsPolicy> policies) {
			return OrgPullRequestTargetBlock
					.at(policies, repository, properties, own);
		}

	}

	private final Collection<ActualActionsPolicy> wanted;
	private final Collection<ActualActionsPolicy> actual;
	private final Map<String, List<ActualActionsPolicy>> repositories;
	private final List<Place> places;

	/**
	 * @param wanted       what the config declares
	 * @param actual       what GitHub has
	 * @param repositories the public ones whose block to keep, each with its
	 *                     own policies as far as they are known
	 */
	OrgPullRequestTargetBlock(
			Collection<ActualActionsPolicy> wanted,
			Collection<ActualActionsPolicy> actual,
			Map<String, List<ActualActionsPolicy>> repositories
	) {
		this.wanted = List.copyOf(wanted);
		this.actual = List.copyOf(actual);
		this.repositories = new TreeMap<>(repositories);

		var conditions = new LinkedHashSet<RepositoryCondition>();
		var properties = new ArrayList<RepositoryCondition>();
		for (var policies : List.of(this.wanted, this.actual)) {
			for (ActualActionsPolicy policy : policies) {
				RepositoryCondition condition = condition(policy);
				if (policy.allowedEvents() != null && !policy.disabled()
						&& conditions.add(condition)
						&& matches(condition, null) == null) {
					properties.add(condition);
				}
			}
		}

		record Alike(
				Set<RepositoryCondition> matching,
				List<ActualActionsPolicy> own
		) {
		}
		var alike = new LinkedHashMap<Alike, List<String>>();
		alike.computeIfAbsent(
				new Alike(matching(conditions, null), List.of()),
				_ -> new ArrayList<>()
		).add(ANY_OTHER);
		this.repositories.forEach(
				(name, own) -> alike
						.computeIfAbsent(
								new Alike(matching(conditions, name), own),
								_ -> new ArrayList<>()
						)
						.add(name)
		);

		this.places = new ArrayList<>();
		for (Set<RepositoryCondition> some : upTo(CONDITIONS, properties)) {
			alike.forEach((kind, names) -> {
				String last = names.getLast();
				String one = last.equals(ANY_OTHER) ? null : last;
				places.add(
						new Place(
								Set.copyOf(names),
								one,
								some,
								kind.own(),
								new PullRequestTargetBlock(
										at(this.wanted, one, some, kind.own()),
										at(this.actual, one, some, kind.own()),
										true
								)
						)
				);
			});
		}
	}

	@Override
	public boolean wouldOpen(
			Collection<ActualActionsPolicy> before,
			Collection<ActualActionsPolicy> after
	) {
		return places.stream()
				.anyMatch(
						place -> place.block()
								.wouldOpen(place.at(before), place.at(after))
				);
	}

	@Override
	public String describeOpened(
			Collection<ActualActionsPolicy> before,
			Collection<ActualActionsPolicy> after
	) {
		var opened = new TreeMap<String, Set<String>>();
		for (Place place : places) {
			String workflows = place.block()
					.describeOpened(place.at(before), place.at(after));
			if (!workflows.isEmpty()) {
				opened.computeIfAbsent(workflows, _ -> new TreeSet<>())
						.addAll(place.names());
			}
		}
		return String.join(
				"; ",
				opened.entrySet()
						.stream()
						.map(e -> e.getKey() + " in " + some(e.getValue()))
						.toList()
		);
	}

	static String some(Set<String> names) {
		int most = 5;
		String first = String.join(", ", names.stream().limit(most).toList());
		return names.size() <= most ? first
				: first + " and " + (names.size() - most) + " more";
	}

	@Override
	public int countOpen(Collection<ActualActionsPolicy> policies) {
		return places.stream()
				.mapToInt(
						place -> place.names().size()
								* place.block().countOpen(place.at(policies))
				)
				.sum();
	}

	@Override
	public OrgPullRequestTargetBlock including(ActualActionsPolicy policy) {
		var more = new ArrayList<>(actual);
		more.add(policy);
		return new OrgPullRequestTargetBlock(wanted, more, repositories);
	}

	/**
	 * The repositories where no active policy blocks the event for some
	 * workflow any more. GitHub's own block is back there, unless a policy of
	 * the repository's own lifts it.
	 */
	Set<String> unblocked(
			Collection<ActualActionsPolicy> before,
			Collection<ActualActionsPolicy> after
	) {
		var unblocked = new TreeSet<String>();
		for (Place place : places) {
			var block = place.block();
			if (!block.blocked(place.at(after))
					.containsAll(block.blocked(place.at(before)))) {
				unblocked.addAll(place.names());
			}
		}
		unblocked.remove(ANY_OTHER);
		return unblocked;
	}

	private static List<ActualActionsPolicy> at(
			Collection<ActualActionsPolicy> policies,
			@Nullable String repository,
			Set<RepositoryCondition> properties,
			List<ActualActionsPolicy> own
	) {
		var here = new ArrayList<>(own);
		for (ActualActionsPolicy policy : policies) {
			if (policy.disabled()) {
				continue;
			}
			Boolean matches = matches(condition(policy), repository);
			if (matches == null ? properties.contains(condition(policy))
					: matches) {
				here.add(policy);
			}
		}
		return here;
	}

	private static RepositoryCondition condition(ActualActionsPolicy policy) {
		var condition = policy.repositories();
		return condition == null ? RepositoryCondition.NONE : condition;
	}

	private static Set<RepositoryCondition> matching(
			Set<RepositoryCondition> conditions,
			@Nullable String repository
	) {
		var matching = new HashSet<RepositoryCondition>();
		for (RepositoryCondition condition : conditions) {
			if (Boolean.TRUE.equals(matches(condition, repository))) {
				matching.add(condition);
			}
		}
		return matching;
	}

	/**
	 * Whether the condition matches a public repository, or null where drifty
	 * cannot tell.
	 *
	 * @param repository null for one that is still to come
	 */
	private static @Nullable Boolean matches(
			RepositoryCondition condition,
			@Nullable String repository
	) {
		var byName = condition.byName();
		var selected = condition.selected();
		var byProperty = condition.byProperty();
		if (byName != null && selected == null && byProperty == null) {
			return names(byName.include(), repository)
					&& !names(byName.exclude(), repository);
		}
		if (selected != null && byName == null && byProperty == null
				&& selected.unnamed() != null) {
			return repository != null && selected.names().contains(repository);
		}
		if (byProperty != null && byName == null && selected == null
				&& byProperty.include().size() == 1) {
			var property = byProperty.include().iterator().next();
			if (property.source().equals("system")
					&& property.name().equals("visibility")) {
				if (!property.propertyValues().contains("public")) {
					return false;
				}
				return byProperty.exclude().isEmpty() ? true : null;
			}
		}
		return null;
	}

	private static boolean names(
			Set<String> patterns,
			@Nullable String repository
	) {
		return patterns.contains(RepositoryCondition.ALL)
				|| patterns.stream()
						.anyMatch(
								pattern -> repository == null
										? pattern.matches("\\*+")
										: BranchPattern
												.matches(pattern, repository)
						);
	}

	private static List<Set<RepositoryCondition>> upTo(
			int most,
			List<RepositoryCondition> conditions
	) {
		var sets = new ArrayList<Set<RepositoryCondition>>();
		sets.add(Set.of());
		for (RepositoryCondition condition : conditions) {
			for (var set : List.copyOf(sets)) {
				if (set.size() < most) {
					var larger = new HashSet<>(set);
					larger.add(condition);
					sets.add(larger);
				}
			}
		}
		return sets;
	}

}
