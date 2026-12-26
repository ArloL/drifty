package io.github.arlol.githubcheck.drift;

import static io.github.arlol.githubcheck.drift.DriftGroup.combine;
import static io.github.arlol.githubcheck.drift.DriftGroup.compare;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Stream;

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

		/** @param wanted what the config declares */
		Block block(
				Collection<ActualActionsPolicy> wanted,
				Collection<ActualActionsPolicy> actual
		);

		/**
		 * The one for the writes, which may ask GitHub about more.
		 *
		 * @param outcomes what each write leaves by itself, and all together
		 */
		default Block blockToWrite(
				Collection<ActualActionsPolicy> wanted,
				Collection<ActualActionsPolicy> actual,
				List<Collection<ActualActionsPolicy>> outcomes
		) {
			return block(wanted, actual);
		}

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

		/** Why a declared policy cannot be written, or null where it can. */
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

		/** Whether a change opens what the config does not ask for. */
		boolean wouldOpen(
				Collection<ActualActionsPolicy> before,
				Collection<ActualActionsPolicy> after
		);

		String describeOpened(
				Collection<ActualActionsPolicy> before,
				Collection<ActualActionsPolicy> after
		);

		int countOpen(Collection<ActualActionsPolicy> policies);

		/** The same, with a policy nobody expected. */
		Block including(ActualActionsPolicy policy);

	}

	private final Map<String, ActionsPolicyRequest> desired;
	private final List<ActualActionsPolicy> actual;
	private final Scope scope;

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

	/** @param id null for a policy GitHub does not have yet */
	private record Write(
			List<DriftItem> items,
			@Nullable Long id,
			ActionsPolicyRequest request
	) {
	}

	private record Deletion(
			DriftItem item,
			ActualActionsPolicy policy
	) {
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
			String reason = got == null || got.unwritableRules().isEmpty()
					? scope.notWritten(name, got)
					: leftAlone(got);
			if (reason == null) {
				writes.add(
						new Write(items, got == null ? null : got.id(), request)
				);
			} else {
				fixes.add(DriftFix.reported(items, reason));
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
			if (!extra.unwritableRules().isEmpty()) {
				fixes.add(DriftFix.reported(item, leftAlone(extra)));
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
			Block block = scope.block(wanted, actual);
			fixes.addFirst(
					new DriftFix(
							items,
							() -> new Run(
									scope.blockToWrite(
											wanted,
											actual,
											outcomes(writes, deletions)
									),
									actual,
									held
							).apply(writes, deletions),
							new Run(block, actual, held)
									.canStart(writes, deletions)
					)
			);
		}
		return fixes;
	}

	/** What each leaves on GitHub alone, then all of them. */
	private List<Collection<ActualActionsPolicy>> outcomes(
			List<Write> writes,
			List<Deletion> deletions
	) {
		var outcomes = new ArrayList<Collection<ActualActionsPolicy>>();
		for (Write write : writes) {
			outcomes.add(after(List.of(write), List.of()));
		}
		for (Deletion deletion : deletions) {
			outcomes.add(after(List.of(), List.of(deletion)));
		}
		outcomes.add(after(writes, deletions));
		return outcomes;
	}

	private Collection<ActualActionsPolicy> after(
			List<Write> writes,
			List<Deletion> deletions
	) {
		var after = new LinkedHashMap<Long, ActualActionsPolicy>();
		actual.forEach(policy -> after.put(policy.id(), policy));
		writes.forEach(write -> put(after, write));
		deletions.forEach(deletion -> after.remove(deletion.policy().id()));
		return after.values();
	}

	private void put(Map<Long, ActualActionsPolicy> policies, Write write) {
		// No policy has a negative id.
		long id = Objects.requireNonNullElse(write.id(), -1L - policies.size());
		policies.put(id, scope.policy(id, write.request()));
	}

	private String leftAlone(ActualActionsPolicy policy) {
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
				compareAllowed(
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

		private Block block;
		private final Set<String> held;
		private final Map<Long, ActualActionsPolicy> live = new LinkedHashMap<>();
		private final List<FixResult.Unfixed> unfixed = new ArrayList<>();
		private @Nullable Long guard;
		private @Nullable String guardFailure;

		/** @param held the paths of what is not written */
		private Run(
				Block block,
				List<ActualActionsPolicy> actual,
				Set<String> held
		) {
			this.block = block;
			this.held = held;
			actual.forEach(policy -> live.put(policy.id(), policy));
		}

		/** Whether any request may go out, for the preview. */
		private boolean canStart(List<Write> writes, List<Deletion> deletions) {
			if (writes.isEmpty() && !held.isEmpty()) {
				return false;
			}
			return (writes.isEmpty() ? next(deletions, this::after)
					: next(writes, this::after)) != null
					|| guardCanGoAgain(writes, deletions);
		}

		private FixResult apply(List<Write> writes, List<Deletion> deletions) {
			DriftItem last = deletions.isEmpty()
					? writes.getLast().items().getLast()
					: deletions.getLast().item();
			var writesLeft = new ArrayList<>(writes);
			while (!writesLeft.isEmpty()) {
				Write next = next(writesLeft, this::after);
				if (next != null) {
					writesLeft.remove(next);
					write(next);
				} else if (!setGuard(writesLeft, deletions)) {
					writesLeft.forEach(
							write -> failed(
									write.items(),
									held("written", after(write))
							)
					);
					break;
				}
			}
			var holding = new LinkedHashSet<>(held);
			if (unfixed.isEmpty() && holding.isEmpty()) {
				delete(new ArrayList<>(deletions));
			} else {
				unfixed.forEach(
						u -> holding.add(scope.namespaced(u.item().path()))
				);
				deletions.forEach(
						deletion -> failed(
								List.of(deletion.item()),
								DriftFixer.notDeleted(holding)
						)
				);
			}
			removeGuard(last);
			return new FixResult(unfixed);
		}

		private void delete(List<Deletion> left) {
			while (!left.isEmpty()) {
				Deletion next = next(left, this::after);
				if (next != null) {
					left.remove(next);
					delete(next);
				} else if (!setGuard(List.of(), left)) {
					left.forEach(
							deletion -> failed(
									List.of(deletion.item()),
									held("deleted", after(deletion))
							)
					);
					return;
				}
			}
		}

		/**
		 * The one that leaves the fewest workflows open to the event, so that a
		 * block comes as early as it can; null if each opens another.
		 */
		private <T> @Nullable T next(
				List<T> candidates,
				Function<T, Collection<ActualActionsPolicy>> after
		) {
			return candidates.stream()
					.filter(
							it -> !block
									.wouldOpen(live.values(), after.apply(it))
					)
					.min(
							Comparator.comparingInt(
									it -> block.countOpen(after.apply(it))
							)
					)
					.orElse(null);
		}

		private Collection<ActualActionsPolicy> after(Write write) {
			var after = new LinkedHashMap<>(live);
			put(after, write);
			return after.values();
		}

		private void put(Map<Long, ActualActionsPolicy> policies, Write write) {
			// No policy has a negative id.
			long id = Objects
					.requireNonNullElse(write.id(), -1L - policies.size());
			policies.put(id, scope.policy(id, write.request()));
		}

		private Collection<ActualActionsPolicy> after(Deletion deletion) {
			var after = new LinkedHashMap<>(live);
			after.remove(deletion.policy().id());
			return after.values();
		}

		private void write(Write write) {
			try {
				Long id = write.id();
				ActualActionsPolicy got = id == null
						? scope.create(write.request())
						: scope.update(id, write.request());
				live.put(got.id(), got);
				if (!differences(scope.policy(got.id(), write.request()), got)
						.isEmpty()) {
					block = block.including(got);
					failed(
							write.items(),
							"GitHub accepted the change but did not apply it: it still reports "
									+ got.describe()
					);
				}
			} catch (GitHubApiException e) {
				refused(write.items(), e.getMessage());
			}
		}

		private void delete(Deletion deletion) {
			try {
				scope.delete(deletion.policy().id());
				live.remove(deletion.policy().id());
			} catch (GitHubApiException e) {
				refused(
						List.of(deletion.item()),
						e.getMessage() + "; it was "
								+ deletion.policy().describe()
				);
			}
		}

		/** Once everything else is done. */
		private boolean guardCanGoAgain(
				List<Write> writes,
				List<Deletion> deletions
		) {
			var end = new LinkedHashMap<>(live);
			for (Write write : writes) {
				put(end, write);
			}
			deletions.forEach(deletion -> end.remove(deletion.policy().id()));
			return !block.wouldOpen(live.values(), end.values());
		}

		private boolean setGuard(List<Write> writes, List<Deletion> deletions) {
			if (guard != null || guardFailure != null
					|| !guardCanGoAgain(writes, deletions)) {
				return false;
			}
			try {
				long id = scope.create(scope.guard()).id();
				live.put(id, scope.policy(id, scope.guard()));
				guard = id;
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
			var after = new LinkedHashMap<>(live);
			after.remove(guard);
			String reason = "the policy \"" + GUARD
					+ "\" stays until a --fix that writes everything, and blocks the event until then";
			if (!block.wouldOpen(live.values(), after.values())) {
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
				failed(List.of(last), "applied, but " + reason);
			} else {
				FixResult.Unfixed first = unfixed.removeFirst();
				unfixed.addFirst(
						new FixResult.Unfixed(
								first.item(),
								first.reason() + "; " + reason,
								false
						)
				);
			}
		}

		private String held(
				String what,
				Collection<ActualActionsPolicy> after
		) {
			String reason = "not " + what
					+ ", because GitHub would then let pull_request_target start "
					+ block.describeOpened(live.values(), after)
					+ ", which the config does not ask for";
			if (guardFailure != null) {
				return reason
						+ ". A temporary policy against that was refused: "
						+ guardFailure;
			}
			var leftAlone = new TreeSet<String>();
			live.values()
					.stream()
					.filter(policy -> !policy.unwritableRules().isEmpty())
					.forEach(policy -> leftAlone.add(policy.name()));
			return leftAlone.isEmpty() ? reason
					: reason + ". The policies drifty leaves alone count too: "
							+ String.join(", ", leftAlone);
		}

		/** GitHub's text may be about the temporary policy, not the item. */
		private void failed(List<DriftItem> items, @Nullable String reason) {
			unfixed.addAll(FixResult.failed(items, reason).unfixedItems());
		}

		private void refused(List<DriftItem> items, @Nullable String reason) {
			unfixed.addAll(FixResult.Unfixed.together(items, reason));
		}

	}

}
