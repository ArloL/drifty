package io.github.arlol.githubcheck.drift;

import static io.github.arlol.githubcheck.drift.DriftGroup.combine;
import static io.github.arlol.githubcheck.drift.DriftGroup.compare;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

import io.github.arlol.githubcheck.CheckResult;
import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.actual.ActualActionsPolicy;
import io.github.arlol.githubcheck.client.ActionsPolicyConditions;
import io.github.arlol.githubcheck.client.ActionsPolicyRequest;
import io.github.arlol.githubcheck.client.ActionsRule;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.RulesetEnforcement;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * The comparison and the writes of Actions policies, a repository's and an
 * organization's.
 * <p>
 * GitHub takes no second policy whose name differs only in case or accents, so
 * such a one is the declared policy, and the PUT renames it.
 * <p>
 * All writes are one fix, because their order matters: see
 * {@link PullRequestTargetBlock}. No request may open
 * {@code pull_request_target} for a workflow where the config does not ask for
 * it, also not until the next request, which may fail. Where every order would,
 * a {@link #GUARD} blocks the event meanwhile.
 */
final class ActionsPolicyWrites {

	/** One a failed run leaves behind is an extra policy to the next. */
	static final String GUARD = "drifty: blocks pull_request_target during --fix";

	/** Where the policies are. */
	interface Scope {

		/** The policy GitHub has once it has applied the request. */
		ActualActionsPolicy policy(long id, ActionsPolicyRequest request);

		ActualActionsPolicy create(ActionsPolicyRequest request);

		ActualActionsPolicy update(long id, ActionsPolicyRequest request);

		void delete(long id);

		ActionsPolicyRequest guard();

		/**
		 * @param wanted  what the config declares
		 * @param preview for a check, which reads nothing more
		 */
		Block block(List<ActualActionsPolicy> wanted, boolean preview);

		/**
		 * What is wrong with the repositories a policy covers.
		 *
		 * @param got null where GitHub does not have the policy
		 */
		default List<DriftItem> compareRepositories(
				String name,
				@Nullable ActualActionsPolicy got
		) {
			return List.of();
		}

		/** What the config names that GitHub does not have, or null. */
		default @Nullable String mistake(String name) {
			return null;
		}

		/** Why drifty does not write a declared policy, or null. */
		default @Nullable String notWritten(
				String name,
				@Nullable ActualActionsPolicy got
		) {
			return null;
		}

		/** Whose settings on GitHub have the policies. */
		String owner();

		/** The path as the report shows it. */
		String namespaced(String path);

	}

	/** What {@code pull_request_target} may start under a set of policies. */
	interface Block {

		/**
		 * What a change may open although the config does not ask for it, or an
		 * empty string.
		 */
		String opens(
				Collection<ActualActionsPolicy> before,
				Collection<ActualActionsPolicy> after
		);

		int countOpen(Collection<ActualActionsPolicy> policies);

		/**
		 * Reads what {@link #opens} had to assume the worst about.
		 *
		 * @return whether there was anything left to read
		 */
		boolean learn(
				Collection<ActualActionsPolicy> before,
				Collection<ActualActionsPolicy> after
		);

		/** What else to say about a write that is held, or an empty string. */
		String remark(
				Collection<ActualActionsPolicy> before,
				Collection<ActualActionsPolicy> after
		);

	}

	/** Where nothing is to be protected. */
	static final Block NOTHING = new Block() {

		@Override
		public String opens(
				Collection<ActualActionsPolicy> before,
				Collection<ActualActionsPolicy> after
		) {
			return "";
		}

		@Override
		public int countOpen(Collection<ActualActionsPolicy> policies) {
			return 0;
		}

		@Override
		public boolean learn(
				Collection<ActualActionsPolicy> before,
				Collection<ActualActionsPolicy> after
		) {
			return false;
		}

		@Override
		public String remark(
				Collection<ActualActionsPolicy> before,
				Collection<ActualActionsPolicy> after
		) {
			return "";
		}

	};

	private final Map<String, ActionsPolicyRequest> desired;
	private final List<ActualActionsPolicy> actual;
	private final Scope scope;
	/** The ids of the policies {@link #detect} only reports. */
	private final Set<Long> untouched = new HashSet<>();
	/** Whether a declared policy waits for a mistake in the config. */
	private boolean heldByMistake;

	ActionsPolicyWrites(
			Map<String, ActionsPolicyRequest> desired,
			List<ActualActionsPolicy> actual,
			Scope scope
	) {
		// Sorted, because Pkl's mapper hands out a HashMap.
		this.desired = new TreeMap<>(desired);
		this.actual = List.copyOf(actual);
		this.scope = scope;
	}

	/** One request. */
	private sealed interface Change {

		List<DriftItem> items();

	}

	/** @param id negative for a policy GitHub does not have yet */
	private record Write(
			List<DriftItem> items,
			long id,
			ActionsPolicyRequest request
	) implements Change {

		boolean creates() {
			return id < 0;
		}

	}

	private record Deletion(
			DriftItem item,
			ActualActionsPolicy policy
	) implements Change {

		@Override
		public List<DriftItem> items() {
			return List.of(item);
		}

	}

	List<DriftFix> detect() {
		Map<String, ActualActionsPolicy> matches = Names.matchFolded(
				desired.keySet(),
				actual,
				ActualActionsPolicy::name
		);
		var fixes = new ArrayList<DriftFix>();
		var wanted = new ArrayList<ActualActionsPolicy>();
		var writes = new ArrayList<Write>();
		// Until it is there, an extra one may be all that protects anything.
		var held = new LinkedHashSet<String>();
		heldByMistake = false;
		desired.forEach((name, request) -> {
			ActualActionsPolicy want = scope.policy(0, request);
			wanted.add(want);
			ActualActionsPolicy got = matches.get(name);
			List<DriftItem> items = got == null
					? combine(
							List.of(new DriftItem.SectionMissing(name)),
							scope.compareRepositories(name, null)
					)
					: combine(
							differences(want, got),
							compare(
									name + ".rules",
									Set.of(),
									got.unwritableRules()
							)
					);
			if (items.isEmpty()) {
				return;
			}
			String reason = got == null ? null : leftAlone(want, got);
			if (got != null && reason != null) {
				untouched.add(got.id());
			}
			// First, or another reason would hide it.
			String mistake = scope.mistake(name);
			if (mistake != null) {
				heldByMistake = true;
				reason = mistake;
			} else if (reason == null) {
				reason = scope.notWritten(name, got);
			}
			if (reason == null) {
				writes.add(
						new Write(
								items,
								got == null ? -1L - writes.size() : got.id(),
								request
						)
				);
			} else {
				fixes.add(
						mistake != null ? DriftFix.failed(items, mistake)
								: DriftFix.reported(items, reason)
				);
				items.forEach(item -> held.add(scope.namespaced(item.path())));
			}
		});

		var deletions = new ArrayList<Deletion>();
		for (ActualActionsPolicy extra : actual) {
			if (matches.containsValue(extra)) {
				continue;
			}
			var item = new DriftItem.SectionExtra(
					extra.name(),
					extra.describe()
			);
			var repositories = extra.repositories();
			String unknown = repositories == null ? null
					: repositories.undeclarable();
			String reason = leftAlone(null, extra);
			if (reason != null) {
				untouched.add(extra.id());
				fixes.add(DriftFix.reported(item, reason));
			} else if (repositories != null && repositories.unknown() != null) {
				fixes.add(
						DriftFix.reported(
								item,
								"drifty cannot tell whether a config could recreate it: "
										+ repositories.unknown()
						)
				);
			} else if (unknown != null) {
				fixes.add(
						DriftFix.reported(
								item,
								"no config could recreate it: " + unknown
						)
				);
			} else {
				deletions.add(new Deletion(item, extra));
			}
		}

		List<DriftItem> items = Stream
				.concat(
						writes.stream()
								.flatMap(write -> write.items().stream()),
						deletions.stream().map(Deletion::item)
				)
				.toList();
		if (!items.isEmpty()) {
			fixes.addFirst(
					new DriftFix(
							items,
							() -> new Run(scope.block(wanted, false), held)
									.apply(writes, deletions),
							new Run(scope.block(wanted, true), held)
									.canStart(writes, deletions)
					)
			);
		}
		return fixes;
	}

	/**
	 * What a repository has once a {@code --fix} went through: the declared
	 * policies, those drifty leaves alone, and every extra one if a declared
	 * one is among these.
	 */
	static List<ActualActionsPolicy> finished(
			List<ActualActionsPolicy> declared,
			List<ActualActionsPolicy> actual
	) {
		Map<String, ActualActionsPolicy> matches = Names.matchFolded(
				declared.stream().map(ActualActionsPolicy::name).toList(),
				actual,
				ActualActionsPolicy::name
		);
		boolean held = false;
		var finished = new ArrayList<ActualActionsPolicy>();
		for (ActualActionsPolicy want : declared) {
			var got = matches.get(want.name());
			boolean stays = got != null && staysAsItIs(want, got);
			finished.add(got != null && stays ? got : want);
			held |= stays;
		}
		for (ActualActionsPolicy extra : actual) {
			if (!matches.containsValue(extra)
					&& (held || staysAsItIs(null, extra))) {
				finished.add(extra);
			}
		}
		return finished;
	}

	private static boolean staysAsItIs(
			@Nullable ActualActionsPolicy want,
			ActualActionsPolicy got
	) {
		return !got.unwritableRules().isEmpty()
				|| limitsUndeclaredActors(want, got);
	}

	/**
	 * Whether a policy says who may start workflows and the config does not.
	 * Configs older than allowedActors must not lose that limit.
	 */
	private static boolean limitsUndeclaredActors(
			@Nullable ActualActionsPolicy want,
			ActualActionsPolicy got
	) {
		return got.allowedActors() != null
				&& (want == null || want.allowedActors() == null);
	}

	private @Nullable String leftAlone(
			@Nullable ActualActionsPolicy want,
			ActualActionsPolicy policy
	) {
		if (policy.unwritableRules().isEmpty()) {
			return limitsUndeclaredActors(
					want,
					policy
			) ? "it limits who may start workflows and the config does not say who, so drifty leaves the policy alone; declare its allowedActors, or change it in the " + scope.owner() + "'s settings on GitHub" : null;
		}
		return "a config cannot declare the rule "
				+ String.join(", ", policy.unwritableRules())
				+ ", so drifty leaves the policy alone; change it in the "
				+ scope.owner() + "'s settings on GitHub";
	}

	private List<DriftItem> differences(
			ActualActionsPolicy wanted,
			ActualActionsPolicy got
	) {
		String name = wanted.name();
		return combine(
				compare(name + ".name", name, got.name()),
				compare(
						name + ".enforcement",
						wanted.enforcement(),
						got.enforcement()
				),
				compare(
						name + ".include_workflows",
						included(wanted),
						included(got)
				),
				compare(
						name + ".exclude_workflows",
						wanted.excludeWorkflows(),
						got.excludeWorkflows()
				),
				compareAllowed(
						name + ".allowed_events",
						wanted.allowedEvents(),
						got.allowedEvents()
				),
				compare(
						name + ".require_lockfile",
						wanted.requireLockfile(),
						got.requireLockfile()
				),
				compareActors(
						name + ".allowed_actors",
						wanted.allowedActors(),
						got.allowedActors()
				),
				scope.compareRepositories(name, got)
		);
	}

	private static List<String> included(ActualActionsPolicy policy) {
		return policy.everyWorkflow()
				? List.of(ActionsPolicyConditions.ALL_WORKFLOWS)
				: policy.includeWorkflows();
	}

	/** No rule allows every event or actor, and an empty one none. */
	private static <T> List<DriftItem> compareAllowed(
			String path,
			@Nullable List<T> wanted,
			@Nullable List<T> got
	) {
		return wanted == null || got == null
				? compare(
						path,
						Objects.requireNonNullElse(wanted, "any"),
						Objects.requireNonNullElse(got, "any")
				)
				: compare(path, wanted, got);
	}

	/** Names the list, which GitHub no longer has once the rule is gone. */
	private static List<DriftItem> compareActors(
			String path,
			@Nullable List<ActualActionsPolicy.Actor> wanted,
			@Nullable List<ActualActionsPolicy.Actor> got
	) {
		return wanted == null && got != null
				? List.of(new DriftItem.Replaced(path, "any", got))
				: compareAllowed(path, wanted, got);
	}

	/** Every field, because GitHub keeps what a PUT leaves out. */
	static ActionsPolicyRequest request(
			String name,
			RulesetEnforcement enforcement,
			ActionsPolicyConditions conditions,
			@Nullable List<String> events,
			boolean requireLockfile,
			@Nullable List<ActionsRule.RestrictActionsActors.Actor> actors
	) {
		var rules = new ArrayList<ActionsRule>();
		if (events != null) {
			rules.add(
					new ActionsRule.RestrictActionEvents(
							new ActionsRule.RestrictActionEvents.Parameters(
									events
							)
					)
			);
		}
		if (actors != null) {
			rules.add(
					new ActionsRule.RestrictActionsActors(
							new ActionsRule.RestrictActionsActors.Parameters(
									actors
							)
					)
			);
		}
		if (requireLockfile) {
			rules.add(new ActionsRule.RequireLockfile());
		}
		return new ActionsPolicyRequest(name, enforcement, conditions, rules);
	}

	static @Nullable List<String> events(Drifty.ActionsPolicy policy) {
		return policy.allowedEvents == null ? null
				: policy.allowedEvents.stream()
						.map(Drifty.ActionsPolicyEvent::toString)
						.toList();
	}

	static @Nullable List<ActionsRule.RestrictActionsActors.Actor> actors(
			Drifty.ActionsPolicy policy
	) {
		return policy.allowedActors == null ? null
				: policy.allowedActors.stream()
						.map(
								actor -> new ActionsRule.RestrictActionsActors.Actor(
										actor.actorId,
										actor.actorType.toString()
								)
						)
						.toList();
	}

	static ActionsPolicyConditions.WorkflowPath workflows(
			List<String> include,
			List<String> exclude
	) {
		return new ActionsPolicyConditions.WorkflowPath(
				include.isEmpty()
						? List.of(ActionsPolicyConditions.ALL_WORKFLOWS)
						: include,
				exclude
		);
	}

	static ActionsPolicyRequest guard(ActionsPolicyConditions conditions) {
		return request(
				GUARD,
				RulesetEnforcement.ACTIVE,
				conditions,
				Stream.of(Drifty.ActionsPolicyEvent.values())
						.map(Drifty.ActionsPolicyEvent::toString)
						.filter(
								event -> !PullRequestTargetBlock.EVENT
										.equals(event)
						)
						.toList(),
				false,
				null
		);
	}

	/** One run of {@code --fix} over the policies. */
	private final class Run {

		/** So many writes failed that nobody can say what GitHub has. */
		private static final int TOO_MANY = 32;

		private final Block block;
		private final Set<String> held;
		/**
		 * What GitHub may have, by id. A write that failed may have gone
		 * through all the same, so each such failure doubles them.
		 */
		private List<Map<Long, ActualActionsPolicy>> states;
		private final List<FixResult.Unfixed> unfixed = new ArrayList<>();
		private @Nullable Long guard;
		private @Nullable String guardFailure;

		/** @param held the paths of what is not written */
		private Run(Block block, Set<String> held) {
			this.block = block;
			this.held = held;
			var state = new LinkedHashMap<Long, ActualActionsPolicy>();
			actual.forEach(policy -> state.put(policy.id(), policy));
			this.states = List.of(state);
		}

		/** Whether any request may go out, for the preview. */
		private boolean canStart(List<Write> writes, List<Deletion> deletions) {
			if (writes.isEmpty() && !held.isEmpty()) {
				return false;
			}
			return next(writes.isEmpty() ? deletions : writes) != null
					|| guardCanGoAgain(all(writes, deletions));
		}

		private FixResult apply(List<Write> writes, List<Deletion> deletions) {
			DriftItem last = deletions.isEmpty()
					? writes.getLast().items().getLast()
					: deletions.getLast().item();
			run(writes, deletions);
			var holding = new LinkedHashSet<>(held);
			if (unfixed.isEmpty() && holding.isEmpty()) {
				run(deletions, List.of());
			} else {
				unfixed.forEach(
						u -> holding.add(scope.namespaced(u.item().path()))
				);
				boolean onPurpose = unfixed.isEmpty() && !heldByMistake;
				unfixed.addAll(
						DriftFixer.notDeleted(
								deletions.stream().map(Deletion::item).toList(),
								holding,
								onPurpose
						)
				);
			}
			removeGuard(last);
			return new FixResult(unfixed);
		}

		/**
		 * All that can be sent without opening anything, each judged as if
		 * nothing came after it.
		 *
		 * @param later what follows if all of these succeed
		 */
		private void run(
				List<? extends Change> changes,
				List<? extends Change> later
		) {
			var left = new ArrayList<Change>(changes);
			while (!left.isEmpty()) {
				Change next = next(left);
				if (next != null) {
					left.remove(next);
					send(next);
				} else if (!setGuard(all(left, later)) && !learn(left, later)) {
					left.forEach(it -> failed(it, held(it)));
					return;
				}
			}
		}

		private static List<Change> all(
				List<? extends Change> changes,
				List<? extends Change> later
		) {
			var all = new ArrayList<Change>(changes);
			all.addAll(later);
			return all;
		}

		/**
		 * The one that leaves the fewest workflows open to the event, so that a
		 * block comes as early as it can; null if each opens another.
		 */
		private @Nullable Change next(List<? extends Change> candidates) {
			return candidates.stream()
					.filter(it -> opens(it).isEmpty())
					.min(
							Comparator.comparingInt(
									it -> block.countOpen(
											after(
													states.getFirst(),
													List.of(it)
											).values()
									)
							)
					)
					.orElse(null);
		}

		private String opens(Change change) {
			if (states.size() >= TOO_MANY) {
				return "workflows, since too many writes failed to tell which";
			}
			return states.stream()
					.map(
							state -> block.opens(
									state.values(),
									after(state, List.of(change)).values()
							)
					)
					.filter(opened -> !opened.isEmpty())
					.findFirst()
					.orElse("");
		}

		private boolean learn(
				List<? extends Change> left,
				List<? extends Change> later
		) {
			for (var state : states) {
				for (Change change : left) {
					if (block.learn(
							state.values(),
							after(state, List.of(change)).values()
					)) {
						return true;
					}
				}
				if (block.learn(
						actual,
						withoutGuard(after(state, all(left, later))).values()
				)) {
					return true;
				}
			}
			return false;
		}

		private Map<Long, ActualActionsPolicy> after(
				Map<Long, ActualActionsPolicy> state,
				List<? extends Change> changes
		) {
			var after = new LinkedHashMap<>(state);
			for (Change change : changes) {
				switch (change) {
				case Write write -> after.put(
						write.id(),
						scope.policy(write.id(), write.request())
				);
				case Deletion deletion -> after.remove(deletion.policy().id());
				}
			}
			return after;
		}

		private void send(Change change) {
			try {
				switch (change) {
				case Write write -> write(write);
				case Deletion deletion -> {
					scope.delete(deletion.policy().id());
					states.forEach(
							state -> state.remove(deletion.policy().id())
					);
				}
				}
			} catch (GitHubApiException e) {
				var more = new ArrayList<>(states);
				states.forEach(
						state -> more.add(after(state, List.of(change)))
				);
				states = more;
				refused(
						change,
						change instanceof Deletion deletion
								? e.getMessage() + "; it was "
										+ deletion.policy().describe()
								: e.getMessage()
				);
			}
		}

		private void write(Write write) {
			ActualActionsPolicy got = write.creates()
					? scope.create(write.request())
					: scope.update(write.id(), write.request());
			states.forEach(state -> state.put(got.id(), got));
			if (!differences(scope.policy(got.id(), write.request()), got)
					.isEmpty()) {
				failed(
						write,
						"GitHub accepted the change but did not apply it: it still reports "
								+ got.describe()
				);
			}
		}

		/**
		 * Whether everything else, once done, leaves no more open than before
		 * the run.
		 */
		private boolean guardCanGoAgain(List<Change> left) {
			return states.size() < TOO_MANY && states.stream()
					.allMatch(
							state -> block
									.opens(
											actual,
											withoutGuard(after(state, left))
													.values()
									)
									.isEmpty()
					);
		}

		private Map<Long, ActualActionsPolicy> withoutGuard(
				Map<Long, ActualActionsPolicy> state
		) {
			var without = new LinkedHashMap<>(state);
			if (guard != null) {
				without.remove(guard);
			}
			return without;
		}

		private boolean setGuard(List<Change> left) {
			if (guard != null || guardFailure != null
					|| !guardCanGoAgain(left)) {
				return false;
			}
			try {
				ActualActionsPolicy got = scope.create(scope.guard());
				states.forEach(state -> state.put(got.id(), got));
				guard = got.id();
				return true;
			} catch (GitHubApiException e) {
				guardFailure = e.getMessage();
				return false;
			}
		}

		private void removeGuard(DriftItem last) {
			if (guard == null) {
				return;
			}
			String reason = "the policy \"" + GUARD
					+ "\" stays until a --fix that writes everything, and blocks the event until then";
			boolean canGo = guardCanGoAgain(List.of());
			while (!canGo && learn(List.of(), List.of())) {
				canGo = guardCanGoAgain(List.of());
			}
			if (canGo) {
				try {
					scope.delete(guard);
					return;
				} catch (GitHubApiException e) {
					reason = "the policy \"" + GUARD
							+ "\", which the next --fix deletes, is still there: "
							+ e.getMessage();
				}
			}
			if (unfixed.isEmpty()) {
				unfixed.addAll(
						FixResult.failed(last, "applied, but " + reason)
								.unfixedItems()
				);
			} else {
				FixResult.Unfixed first = unfixed.removeFirst();
				unfixed.addFirst(
						new FixResult.Unfixed(
								first.item(),
								first.reason() + "; " + reason,
								CheckResult.Outcome.FAILED
						)
				);
			}
		}

		private String held(Change change) {
			String reason = "not "
					+ (change instanceof Write ? "written" : "deleted")
					+ ", because GitHub would then let pull_request_target start "
					+ opens(change) + ", which the config does not ask for"
					+ remark(change);
			if (guardFailure != null) {
				return reason
						+ ". A temporary policy against that was refused: "
						+ guardFailure;
			}
			var leftAlone = new TreeSet<String>();
			states.getFirst()
					.values()
					.stream()
					.filter(policy -> untouched.contains(policy.id()))
					.forEach(policy -> leftAlone.add(policy.name()));
			return leftAlone.isEmpty() ? reason
					: reason + ". The policies drifty leaves alone count too: "
							+ String.join(", ", leftAlone);
		}

		private String remark(Change change) {
			var state = states.stream()
					.filter(
							it -> !block
									.opens(
											it.values(),
											after(it, List.of(change)).values()
									)
									.isEmpty()
					)
					.findFirst()
					.orElse(states.getFirst());
			return block.remark(
					state.values(),
					after(state, List.of(change)).values()
			);
		}

		/** GitHub's text may be about the temporary policy, not the change. */
		private void failed(Change change, @Nullable String reason) {
			unfixed.addAll(
					FixResult.failed(change.items(), reason).unfixedItems()
			);
		}

		private void refused(Change change, @Nullable String reason) {
			unfixed.addAll(FixResult.Unfixed.together(change.items(), reason));
		}

	}

}
