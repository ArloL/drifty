package io.github.arlol.githubcheck.drift;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.actual.ActualActionsPolicy;
import io.github.arlol.githubcheck.actual.RepositoryCondition;
import io.github.arlol.githubcheck.client.ActionsPolicyConditions;
import io.github.arlol.githubcheck.client.BranchPattern;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Where GitHub blocks {@code pull_request_target} under a set of Actions
 * policies. By itself it does so in a public repository, until the block is
 * lifted by one policy with an event rule, whatever that policy's events or
 * workflows: one of the repository's own, even a disabled one, or an active or
 * evaluated one of the organization that matches the repository. Then only an
 * active one that covers a workflow, of either level, blocks the event there
 * (tried on 2026-12-26).
 * <p>
 * An active policy for certain actors blocks the event for all others. So a
 * longer list opens it to more, unless the config asks for the event.
 * <p>
 * A change is safe only if it is so under all that drifty does not know:
 * <ul>
 * <li>which workflows there are: see {@link PatternClasses}
 * <li>which repositories have which custom property: with none of those the
 * policies ask for, and with every few of them
 * <li>the policies of the other level, until {@link #learn} has read them: none
 * at all, or one that lifts GitHub's block and blocks nothing. No others can
 * make more of a difference, because no write here changes them
 * </ul>
 */
final class PullRequestTargetBlock implements ActionsPolicyWrites.Block {

	static final String EVENT = Drifty.ActionsPolicyEvent.PULL_REQUEST_TARGET
			.toString();

	private static final String FOLDER = ".github/workflows/";
	private static final String ANY_OTHER = FOLDER + "<any other>";

	/** One that is still to come. */
	private static final String ANY_OTHER_REPOSITORY = "any other public repository";

	/**
	 * A change opens a workflow because of at most this many conditions: that
	 * of the policy that lifts GitHub's block, those of the changed one before
	 * and after, and that of a declared one that does not allow the event.
	 */
	private static final int CONDITIONS = 4;

	/** The worst another level can hold. */
	static final List<ActualActionsPolicy> A_LIFTED_BLOCK = List.of(
			new ActualActionsPolicy(
					0,
					"assumed",
					Drifty.RulesetEnforcement.EVALUATE.toString(),
					List.of(),
					List.of(),
					List.of(),
					false,
					List.of()
			)
	);

	/** What a repository that is archived is like: nothing starts there. */
	static final List<ActualActionsPolicy> ALL_BLOCKED = List.of(
			new ActualActionsPolicy(
					0,
					"archived",
					Drifty.RulesetEnforcement.ACTIVE.toString(),
					List.of(),
					List.of(),
					List.of(),
					false,
					List.of()
			)
	);

	/** The policies of the level that is not being written. */
	interface Others {

		/** Those that count in a repository; throws where GitHub refuses. */
		List<ActualActionsPolicy> of(String repository);

		/**
		 * What a held write should say about them.
		 *
		 * @param refusal why they could not be read, or null
		 * @param held    by repository, where the write would open the event
		 */
		String remark(@Nullable String refusal, Map<String, Held> held);

	}

	/**
	 * What the policies of the other level have to do with a held write in one
	 * repository.
	 *
	 * @param waiting the declared ones that block the event there in the end
	 *                and are not there yet
	 * @param lifting those on GitHub that lift its block or may do so, none
	 *                while nobody has read them
	 * @param lasting whether the level that is being written leaves the event
	 *                open there in the end too
	 * @param guessed whether all this rests on custom properties the repository
	 *                may not have
	 */
	record Held(
			Set<String> waiting,
			Set<String> lifting,
			boolean lasting,
			boolean guessed
	) {

		Held {
			waiting = Collections.unmodifiableSet(new TreeSet<>(waiting));
			lifting = Collections.unmodifiableSet(new TreeSet<>(lifting));
		}

		static Map<String, Set<String>> waiting(Map<String, Held> held) {
			return those(held, Held::waiting);
		}

		static Map<String, Set<String>> lifting(Map<String, Held> held) {
			return those(held, Held::lifting);
		}

		private static Map<String, Set<String>> those(
				Map<String, Held> held,
				Function<Held, Set<String>> which
		) {
			var those = new TreeMap<String, Set<String>>();
			held.forEach((repository, it) -> {
				if (!which.apply(it).isEmpty()) {
					those.put(repository, which.apply(it));
				}
			});
			return those;
		}

	}

	/**
	 * What the finished config has.
	 *
	 * @param organization the organization's policies
	 * @param repositories the public ones whose block to keep, each with the
	 *                     policies of its own
	 * @param unlisted     whether repositories count that GitHub did not list
	 * @param unguarded    whether the config accepts what the organization's
	 *                     policies leave open once they are all there
	 * @param accepted     the repositories whose own config accepts what no
	 *                     policy blocks in the end
	 */
	record Config(
			List<ActualActionsPolicy> organization,
			Map<String, List<ActualActionsPolicy>> repositories,
			boolean unlisted,
			boolean unguarded,
			Set<String> accepted
	) {

		Config {
			organization = List.copyOf(organization);
			repositories = new TreeMap<>(repositories);
			accepted = Set.copyOf(accepted);
		}

	}

	/**
	 * Repositories no policy tells apart.
	 *
	 * @param accepted whether the config accepts what no policy blocks there
	 * @param finished the policies the config has there
	 * @param others   null while nobody has read them
	 * @param matching whether a condition matches, null where that is unknown
	 */
	private record Place(
			boolean accepted,
			List<ActualActionsPolicy> finished,
			@Nullable List<ActualActionsPolicy> others,
			Map<RepositoryCondition, @Nullable Boolean> matching
	) {

		/** All that the policies of the other level may be. */
		List<List<ActualActionsPolicy>> possible() {
			return others != null ? List.of(others)
					: List.of(List.of(), A_LIFTED_BLOCK);
		}

		/** Those of the other level that lift GitHub's block, or may. */
		Set<String> lifting() {
			return others == null ? Set.of()
					: others.stream()
							.filter(
									it -> it.repositories() == null
											|| !Boolean.FALSE.equals(
													matching.get(
															it.repositories()
													)
											)
							)
							.map(ActualActionsPolicy::name)
							.collect(Collectors.toSet());
		}

		/** For each guess at the properties, the conditions that match. */
		List<Set<RepositoryCondition>> guesses() {
			var known = new HashSet<RepositoryCondition>();
			var unknown = new ArrayList<RepositoryCondition>();
			matching.forEach((condition, matches) -> {
				if (matches == null) {
					unknown.add(condition);
				} else if (matches) {
					known.add(condition);
				}
			});
			return upTo(CONDITIONS, unknown).stream()
					.map(
							some -> Stream.concat(known.stream(), some.stream())
									.collect(Collectors.toSet())
					)
					.toList();
		}

	}

	private final Config config;
	private final Map<String, List<ActualActionsPolicy>> known;
	private final Others others;
	private @Nullable String refusal;

	private record Named(
			String pattern,
			String name
	) {
	}

	private final Map<Named, Boolean> named = new HashMap<>();
	private final Map<Set<String>, List<Workflows>> workflows = new HashMap<>();

	/** @param known the policies of the other level, where nobody has to ask */
	PullRequestTargetBlock(
			Config config,
			Map<String, List<ActualActionsPolicy>> known,
			Others others
	) {
		this.config = config;
		this.known = new HashMap<>(known);
		this.known.replaceAll((_, policies) -> relevant(policies));
		this.others = others;
	}

	@Override
	public String opens(
			Collection<ActualActionsPolicy> before,
			Collection<ActualActionsPolicy> after
	) {
		var opened = new TreeMap<String, Set<String>>();
		var widened = new TreeMap<String, Set<String>>();
		places(before, after).forEach((place, names) -> {
			var here = new LinkedHashMap<Workflows, Boolean>();
			for (var possible : place.possible()) {
				opened(place, possible, before, after).forEach(
						(it, later) -> here
								.merge(it, later.wider(), Boolean::logicalAnd)
				);
			}
			add(opened, here, false, names);
			add(widened, here, true, names);
		});
		return Stream
				.concat(texts(opened, ""), texts(widened, " for more people"))
				.collect(Collectors.joining("; "));
	}

	private static void add(
			Map<String, Set<String>> texts,
			Map<Workflows, Boolean> workflows,
			boolean wider,
			Set<String> repositories
	) {
		var these = new LinkedHashSet<Workflows>();
		workflows.forEach((it, isWider) -> {
			if (isWider == wider) {
				these.add(it);
			}
		});
		if (!these.isEmpty()) {
			texts.computeIfAbsent(describe(these), _ -> new TreeSet<>())
					.addAll(repositories);
		}
	}

	private static Stream<String> texts(
			Map<String, Set<String>> repositories,
			String end
	) {
		return repositories.entrySet()
				.stream()
				.map(e -> e.getKey() + " in " + some(e.getValue()) + end);
	}

	@Override
	public int countOpen(Collection<ActualActionsPolicy> policies) {
		int open = 0;
		for (var entry : places(policies, List.of()).entrySet()) {
			Place place = entry.getKey();
			for (var matching : place.guesses()) {
				var here = at(policies, place.possible().getLast(), matching);
				open += entry.getValue().size() * (int) workflows(here).stream()
						.filter(it -> isOpen(here, it))
						.count();
			}
		}
		return open;
	}

	@Override
	public boolean learn(
			Collection<ActualActionsPolicy> before,
			Collection<ActualActionsPolicy> after
	) {
		if (refusal != null) {
			return false;
		}
		var unknown = new TreeSet<String>();
		places(before, after).forEach((place, names) -> {
			if (place.others() == null && place.possible()
					.stream()
					.anyMatch(
							possible -> !opened(place, possible, before, after)
									.isEmpty()
					)) {
				unknown.addAll(names);
			}
		});
		for (String name : unknown) {
			try {
				known.put(name, relevant(others.of(name)));
			} catch (GitHubApiException e) {
				refusal = Objects.requireNonNullElse(e.getMessage(), "");
				break;
			}
		}
		return !unknown.isEmpty();
	}

	@Override
	public String remark(
			Collection<ActualActionsPolicy> before,
			Collection<ActualActionsPolicy> after
	) {
		var held = new TreeMap<String, Held>();
		places(before, after).forEach((place, names) -> {
			var opened = new ArrayList<Later>();
			for (var possible : place.possible()) {
				opened.addAll(opened(place, possible, before, after).values());
			}
			if (!opened.isEmpty()) {
				var it = new Held(
						opened.stream()
								.flatMap(later -> later.waiting().stream())
								.collect(Collectors.toSet()),
						place.lifting(),
						opened.stream().anyMatch(Later::lasting),
						place.matching().containsValue(null)
				);
				names.forEach(name -> held.put(name, it));
			}
		});
		return others.remark(refusal, held);
	}

	/**
	 * Each level waits for the other's block where either alone would open what
	 * the other one blocks. Neither exception has any effect there then. A
	 * policy that blocks the event everywhere lets both through.
	 */
	static String wayOut(Map<String, Held> held) {
		String where = some(Held.waiting(held).keySet());
		boolean guessed = held.values()
				.stream()
				.anyMatch(it -> it.guessed() && !it.waiting().isEmpty());
		return " If the next --fix says so again, the two levels "
				+ (guessed ? "may contradict" : "contradict")
				+ " each other in " + where
				+ (guessed ? ", whose custom properties drifty does not know"
						: "")
				+ ": each leaves pull_request_target open for a workflow where the other blocks it, so neither exception has any effect. Take one of them out of the config. To keep both, declare an active policy for every workflow of "
				+ where
				+ " that allows every event you use except pull_request_target, run --fix until it reports nothing, and take that policy out again";
	}

	/** The workflows the event starts in a repository with these policies. */
	static Set<String> open(Collection<ActualActionsPolicy> own) {
		List<ActualActionsPolicy> here = relevant(own);
		return classes(here).stream()
				.filter(it -> isOpen(here, it))
				.map(Workflows::label)
				.collect(Collectors.toCollection(TreeSet::new));
	}

	/**
	 * What becomes of a workflow in the end.
	 *
	 * @param waiting the other level's declared policies that alone block it
	 * @param lasting whether the level that is being written leaves it open
	 * @param wider   whether it is open already, and more people may start it
	 */
	private record Later(
			Set<String> waiting,
			boolean lasting,
			boolean wider
	) {

		Later and(Later other) {
			var both = new HashSet<>(waiting);
			both.addAll(other.waiting);
			return new Later(
					both,
					lasting || other.lasting,
					wider && other.wider
			);
		}

	}

	/** What a change opens against the config. */
	private Map<Workflows, Later> opened(
			Place place,
			List<ActualActionsPolicy> possible,
			Collection<ActualActionsPolicy> before,
			Collection<ActualActionsPolicy> after
	) {
		boolean organizations = Stream.of(before, after)
				.flatMap(Collection::stream)
				.anyMatch(policy -> policy.repositories() != null);
		var opened = new LinkedHashMap<Workflows, Later>();
		for (var matching : place.guesses()) {
			var was = at(before, possible, matching);
			var is = at(after, possible, matching);
			var finished = at(place.finished(), List.of(), matching);
			var all = new ArrayList<>(was);
			all.addAll(is);
			all.addAll(finished);
			var limited = limited(before, matching);
			var limits = limited(after, matching);
			all.addAll(limited);
			all.addAll(limits);
			workflows(all).stream()
					.filter(it -> isOpen(is, it))
					.filter(
							it -> it.unknown() || !isOpen(was, it)
									|| moreMayStart(limited, limits, it)
					)
					.filter(
							it -> it.unknown()
									|| !isAskedFor(place, finished, it)
					)
					.forEach(
							it -> opened.merge(
									it,
									later(
											finished,
											it,
											organizations,
											!it.unknown() && isOpen(was, it)
									),
									Later::and
							)
					);
		}
		return opened;
	}

	/** The active policies that say who may start workflows there. */
	private static List<ActualActionsPolicy> limited(
			Collection<ActualActionsPolicy> policies,
			Set<RepositoryCondition> matching
	) {
		return policies.stream()
				.filter(
						policy -> policy.repositories() == null
								|| matching.contains(policy.repositories())
				)
				.filter(ActualActionsPolicy::active)
				.filter(policy -> policy.allowedActors() != null)
				.toList();
	}

	/**
	 * Whether a change lets others start an open workflow.
	 *
	 * @param before the {@link #limited} ones
	 */
	private static boolean moreMayStart(
			List<ActualActionsPolicy> before,
			List<ActualActionsPolicy> after,
			Workflows workflows
	) {
		List<ActualActionsPolicy> still = after.stream()
				.filter(policy -> covers(policy, workflows))
				.toList();
		return before.stream()
				.filter(policy -> covers(policy, workflows))
				.map(ActualActionsPolicy::allowedActors)
				.filter(Objects::nonNull)
				.anyMatch(
						were -> still.stream()
								.map(ActualActionsPolicy::allowedActors)
								.filter(Objects::nonNull)
								.noneMatch(now -> includeAll(were, now))
				);
	}

	private static boolean includeAll(
			List<ActualActionsPolicy.Actor> were,
			List<ActualActionsPolicy.Actor> now
	) {
		return now.stream()
				.allMatch(
						actor -> were.stream()
								.anyMatch(was -> was.includes(actor))
				);
	}

	private static Later later(
			List<ActualActionsPolicy> finished,
			Workflows workflows,
			boolean organizations,
			boolean wider
	) {
		var others = new ArrayList<>(finished);
		others.removeIf(it -> it.repositories() != null == organizations);
		var own = new ArrayList<>(finished);
		own.removeAll(others);
		if (workflows.unknown() || !isAllowed(own, workflows)) {
			return new Later(Set.of(), false, wider);
		}
		return new Later(
				others.stream()
						.filter(policy -> covers(policy, workflows))
						.filter(policy -> !letsItThrough(policy))
						.map(ActualActionsPolicy::name)
						.collect(Collectors.toSet()),
				true,
				wider
		);
	}

	private static boolean isOpen(
			List<ActualActionsPolicy> here,
			Workflows workflows
	) {
		return !here.isEmpty() && isAllowed(here, workflows);
	}

	/** GitHub starts it only if every policy that covers it allows that. */
	private static boolean isAllowed(
			List<ActualActionsPolicy> here,
			Workflows workflows
	) {
		return workflows.unknown() || here.stream()
				.filter(policy -> covers(policy, workflows))
				.allMatch(PullRequestTargetBlock::letsItThrough);
	}

	/**
	 * Whether a policy allows the event, or the config accepts that none covers
	 * the workflow, and none speaks against it.
	 */
	private boolean isAskedFor(
			Place place,
			List<ActualActionsPolicy> finished,
			Workflows workflows
	) {
		return isAllowed(finished, workflows)
				&& (place.accepted() || finished.stream()
						.anyMatch(
								policy -> covers(policy, workflows)
										|| config.unguarded()
												&& policy.repositories() != null
						));
	}

	// ─── Repositories
	// ─────────────────────────────────────────────────────

	private Map<Place, Set<String>> places(
			Collection<ActualActionsPolicy> before,
			Collection<ActualActionsPolicy> after
	) {
		var conditions = new LinkedHashSet<RepositoryCondition>();
		Stream.of(
				Stream.of(before, after, config.organization()),
				known.values().stream()
		)
				.flatMap(it -> it)
				.flatMap(Collection::stream)
				.filter(
						policy -> policy.allowedEvents() != null
								|| policy.allowedActors() != null
				)
				.map(ActualActionsPolicy::repositories)
				.filter(Objects::nonNull)
				.forEach(conditions::add);

		var places = new LinkedHashMap<Place, Set<String>>();
		config.repositories().forEach((name, own) -> {
			var finished = new ArrayList<>(config.organization());
			finished.addAll(own);
			var place = new Place(
					config.accepted().contains(name),
					finished,
					known.get(name),
					matching(
							conditions,
							pattern -> named.computeIfAbsent(
									new Named(pattern, name),
									it -> BranchPattern
											.matches(it.pattern(), it.name())
							),
							name
					)
			);
			places.computeIfAbsent(place, _ -> new TreeSet<>()).add(name);
		});
		if (config.unlisted()) {
			for (var matching : unlisted(conditions)) {
				var place = new Place(
						false,
						config.organization(),
						List.of(),
						matching
				);
				places.computeIfAbsent(place, _ -> new TreeSet<>())
						.add(ANY_OTHER_REPOSITORY);
			}
		}
		return places;
	}

	/** What matches them, by the patterns their names may match. */
	private static List<Map<RepositoryCondition, @Nullable Boolean>> unlisted(
			Set<RepositoryCondition> conditions
	) {
		var patterns = new TreeSet<String>();
		for (RepositoryCondition condition : conditions) {
			var byName = condition.byName();
			if (byName != null) {
				patterns.addAll(byName.include());
				patterns.addAll(byName.exclude());
			}
		}
		patterns.remove(RepositoryCondition.ALL);
		var classes = PatternClasses.of(patterns);
		if (classes == null) {
			var unknown = new LinkedHashMap<RepositoryCondition, @Nullable Boolean>();
			conditions.forEach(it -> unknown.put(it, null));
			return List.of(unknown);
		}
		return classes.stream()
				.map(some -> matching(conditions, some::contains, null))
				.toList();
	}

	private static Map<RepositoryCondition, @Nullable Boolean> matching(
			Set<RepositoryCondition> conditions,
			Predicate<String> name,
			@Nullable String repository
	) {
		var matching = new LinkedHashMap<RepositoryCondition, @Nullable Boolean>();
		conditions.forEach(
				it -> matching.put(
						it,
						matches(
								it,
								pattern -> pattern
										.equals(RepositoryCondition.ALL)
										|| name.test(pattern),
								repository
						)
				)
		);
		return matching;
	}

	/**
	 * Whether the condition matches a public repository, or null where drifty
	 * cannot tell.
	 *
	 * @param name       whether a pattern matches the name
	 * @param repository null for one GitHub did not list
	 */
	private static @Nullable Boolean matches(
			RepositoryCondition condition,
			Predicate<String> name,
			@Nullable String repository
	) {
		var byName = condition.byName();
		var selected = condition.selected();
		var byProperty = condition.byProperty();
		if (byName != null && selected == null && byProperty == null) {
			return byName.include().stream().anyMatch(name)
					&& byName.exclude().stream().noneMatch(name);
		}
		if (selected != null && byName == null && byProperty == null) {
			var unnamed = selected.unnamed();
			if (repository != null && selected.names().contains(repository)) {
				return true;
			}
			return unnamed == null || repository == null && !unnamed.isEmpty()
					? null
					: false;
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

	/** Those that count where these conditions match. */
	private static List<ActualActionsPolicy> at(
			Collection<ActualActionsPolicy> written,
			List<ActualActionsPolicy> others,
			Set<RepositoryCondition> matching
	) {
		var here = new ArrayList<>(relevant(written));
		here.addAll(others);
		here.removeIf(policy -> {
			var condition = policy.repositories();
			return condition != null && !matching.contains(condition);
		});
		return here;
	}

	/** Those with an event rule, without an organization's disabled ones. */
	private static List<ActualActionsPolicy> relevant(
			Collection<ActualActionsPolicy> policies
	) {
		return policies.stream()
				.filter(policy -> policy.allowedEvents() != null)
				.filter(
						policy -> policy.repositories() == null
								|| !policy.disabled()
				)
				.toList();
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

	private static String some(Set<String> names) {
		int most = 5;
		String first = String.join(", ", names.stream().limit(most).toList());
		return names.size() <= most ? first
				: first + " and " + (names.size() - most) + " more";
	}

	// ─── Workflows
	// ────────────────────────────────────────────────────────

	/**
	 * The workflows that match exactly these of the paths the policies name.
	 *
	 * @param of the number of such sets, or 0 for all workflows where the paths
	 *           overlap in too many ways. Then the event counts as open and
	 *           shut at once, so that no write goes out
	 */
	private record Workflows(
			Set<String> matched,
			int of
	) {

		boolean unknown() {
			return of == 0;
		}

		/** Those no path but one for everything matches. */
		boolean others() {
			return !unknown() && narrowest().isEmpty();
		}

		String label() {
			if (unknown()) {
				return "workflows, since the paths in the policies overlap in too many ways to tell which";
			}
			return others() ? ANY_OTHER
					: String.join(" that also match ", narrowest());
		}

		private List<String> narrowest() {
			var file = matched.stream()
					.filter(it -> !BranchPattern.isPattern(it))
					.findFirst();
			return file.map(List::of)
					.orElseGet(
							() -> matched.stream()
									.filter(
											it -> !PatternClasses
													.isUniversal(it)
									)
									.filter(this::isNarrowest)
									.sorted()
									.toList()
					);
		}

		private boolean isNarrowest(String pattern) {
			return matched.stream()
					.noneMatch(
							it -> !it.equals(pattern)
									&& PatternClasses.includes(pattern, it)
					);
		}

	}

	private static String describe(Set<Workflows> opened) {
		var labels = new TreeSet<String>();
		String rest = null;
		for (Workflows it : opened) {
			if (it.others()) {
				rest = it.of() == 1 ? "every workflow" : "every other workflow";
			} else if (opened.stream()
					.noneMatch(
							wider -> !wider.others()
									&& !wider.matched().equals(it.matched())
									&& it.matched().containsAll(wider.matched())
					)) {
				labels.add(it.label());
			}
		}
		var all = new ArrayList<>(labels);
		if (rest != null) {
			all.add(rest);
		}
		return String.join(", ", all);
	}

	private List<Workflows> workflows(List<ActualActionsPolicy> policies) {
		return workflows
				.computeIfAbsent(paths(policies), _ -> classes(policies));
	}

	private static List<Workflows> classes(List<ActualActionsPolicy> policies) {
		var classes = PatternClasses.of(paths(policies));
		return classes == null ? List.of(new Workflows(Set.of(), 0))
				: classes.stream()
						.map(matched -> new Workflows(matched, classes.size()))
						.toList();
	}

	private static Set<String> paths(List<ActualActionsPolicy> policies) {
		return policies.stream()
				.flatMap(
						policy -> Stream.of(
								policy.includeWorkflows(),
								policy.excludeWorkflows()
						)
				)
				.flatMap(List::stream)
				.map(PullRequestTargetBlock::inFolder)
				.filter(Objects::nonNull)
				.collect(Collectors.toSet());
	}

	private static boolean covers(
			ActualActionsPolicy policy,
			Workflows workflows
	) {
		return policy.active()
				&& (policy.everyWorkflow()
						|| matches(policy.includeWorkflows(), workflows))
				&& !matches(policy.excludeWorkflows(), workflows);
	}

	private static boolean letsItThrough(ActualActionsPolicy policy) {
		var events = policy.allowedEvents();
		return events != null && events.contains(EVENT);
	}

	private static boolean matches(List<String> paths, Workflows workflows) {
		return paths.contains(ActionsPolicyConditions.ALL_WORKFLOWS)
				|| paths.stream()
						.map(PullRequestTargetBlock::inFolder)
						.filter(Objects::nonNull)
						.anyMatch(workflows.matched()::contains);
	}

	/**
	 * The path as one directly in the workflows' folder, or null where it
	 * matches nothing there: {@code **}{@code /a.yaml} does, {@code **} not.
	 */
	private static @Nullable String inFolder(String path) {
		int name = path.lastIndexOf('/') + 1;
		if (path.startsWith(FOLDER) && name == FOLDER.length()) {
			return path;
		}
		return BranchPattern
				.matches(path.substring(0, name) + "x", FOLDER + "x")
						? FOLDER + path.substring(name)
						: null;
	}

}
