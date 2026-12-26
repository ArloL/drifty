package io.github.arlol.githubcheck.drift;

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

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.PklTypes;
import io.github.arlol.githubcheck.actual.ActualActionsPolicy;
import io.github.arlol.githubcheck.client.ActionsPolicyConditions;
import io.github.arlol.githubcheck.client.ActionsPolicyRequest;
import io.github.arlol.githubcheck.client.ActionsPolicyResponse;
import io.github.arlol.githubcheck.client.ActionsRule;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.RulesetEnforcement;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * A repository's Actions policies, compared only when the config declares them.
 * {@code --fix} deletes those the config does not name, because a policy is
 * nothing but its config, and prints what they were. One with a rule drifty
 * cannot write back is only reported, declared or not.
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
public class ActionsPoliciesDriftGroup extends DriftGroup<Drifty.GroupName> {

	/** One a failed run leaves behind is an extra policy to the next. */
	static final String GUARD = "drifty: blocks pull_request_target during --fix";

	private final @Nullable Map<String, Drifty.ActionsPolicy> desired;
	private final @Nullable List<ActualActionsPolicy> actual;
	private final boolean blockedByDefault;
	private final GitHubClient client;
	private final RepoRef ref;

	/**
	 * @param desired          by name, {@code null} when undeclared
	 * @param actual           {@code null} when not read, which is when
	 *                         undeclared
	 * @param blockedByDefault whether GitHub blocks {@code pull_request_target}
	 *                         here by itself, and the config leaves it that way
	 */
	public ActionsPoliciesDriftGroup(
			@Nullable Map<String, Drifty.ActionsPolicy> desired,
			@Nullable List<ActualActionsPolicy> actual,
			boolean blockedByDefault,
			GitHubClient client,
			RepoRef ref
	) {
		// Sorted, because Pkl's mapper hands out a HashMap.
		this.desired = desired == null ? null : new TreeMap<>(desired);
		this.actual = actual == null ? null : List.copyOf(actual);
		this.blockedByDefault = blockedByDefault;
		this.client = client;
		this.ref = ref;
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.ACTIONS_POLICIES;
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

	@Override
	protected List<DriftFix> detectDrift() {
		if (desired == null || actual == null) {
			return List.of();
		}
		Map<String, ActualActionsPolicy> matches = Names.matchFolded(
				desired.keySet(),
				actual,
				ActualActionsPolicy::name
		);
		var fixes = new ArrayList<DriftFix>();
		var wanted = new ArrayList<ActualActionsPolicy>();
		var writes = new ArrayList<Write>();
		desired.forEach((name, policy) -> {
			ActionsPolicyRequest request = request(name, policy);
			ActualActionsPolicy want = policy(0, request);
			wanted.add(want);
			ActualActionsPolicy got = matches.get(name);
			if (got == null) {
				writes.add(
						new Write(
								List.of(new DriftItem.SectionMissing(name)),
								null,
								request
						)
				);
				return;
			}
			List<DriftItem> items = compare(want, got);
			if (!got.unwritableRules().isEmpty()) {
				fixes.add(
						DriftFix.reported(
								combine(
										items,
										compare(
												name + ".rules",
												Set.of(),
												got.unwritableRules()
										)
								),
								leftAlone(got)
						)
				);
			} else if (!items.isEmpty()) {
				writes.add(new Write(items, got.id(), request));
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
			if (extra.unwritableRules().isEmpty()) {
				deletions.add(new Deletion(item, extra));
			} else {
				fixes.add(DriftFix.reported(item, leftAlone(extra)));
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
			var block = new PullRequestTargetBlock(
					wanted,
					actual,
					blockedByDefault
			);
			fixes.addFirst(
					new DriftFix(
							items,
							() -> new Run(block, actual)
									.apply(writes, deletions),
							new Run(block, actual).canStart(writes, deletions)
					)
			);
		}
		return fixes;
	}

	private static String leftAlone(ActualActionsPolicy policy) {
		return "a config cannot declare the rule " + String.join(
				", ",
				policy.unwritableRules()
		) + ", so drifty leaves the policy alone; change it in the repository's settings on GitHub";
	}

	private static List<DriftItem> compare(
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
				compareEvents(
						name + ".allowed_events",
						wanted.allowedEvents(),
						got.allowedEvents()
				),
				compare(
						name + ".require_lockfile",
						wanted.requireLockfile(),
						got.requireLockfile()
				)
		);
	}

	private static List<String> included(ActualActionsPolicy policy) {
		return policy.everyWorkflow()
				? List.of(ActionsPolicyConditions.ALL_WORKFLOWS)
				: policy.includeWorkflows();
	}

	/** No rule allows every event, and an empty one none. */
	private static List<DriftItem> compareEvents(
			String path,
			@Nullable List<String> wanted,
			@Nullable List<String> got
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
	private static ActionsPolicyRequest request(
			String name,
			Drifty.ActionsPolicy policy
	) {
		return request(
				name,
				PklTypes.rulesetEnforcement(policy.enforcement),
				policy.includeWorkflows,
				policy.excludeWorkflows,
				policy.allowedEvents == null ? null
						: policy.allowedEvents.stream()
								.map(Drifty.ActionsPolicyEvent::toString)
								.toList(),
				policy.requireLockfile
		);
	}

	private static ActionsPolicyRequest request(
			String name,
			RulesetEnforcement enforcement,
			List<String> include,
			List<String> exclude,
			@Nullable List<String> events,
			boolean requireLockfile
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
		if (requireLockfile) {
			rules.add(new ActionsRule.RequireLockfile());
		}
		return new ActionsPolicyRequest(
				name,
				enforcement,
				new ActionsPolicyConditions(
						new ActionsPolicyConditions.WorkflowPath(
								include.isEmpty() ? List.of(
										ActionsPolicyConditions.ALL_WORKFLOWS
								) : include,
								exclude
						)
				),
				rules
		);
	}

	private static ActionsPolicyRequest guard() {
		return request(
				GUARD,
				RulesetEnforcement.ACTIVE,
				List.of(),
				List.of(),
				Stream.of(Drifty.ActionsPolicyEvent.values())
						.map(Drifty.ActionsPolicyEvent::toString)
						.filter(
								event -> !PullRequestTargetBlock.EVENT
										.equals(event)
						)
						.toList(),
				false
		);
	}

	/** The policy GitHub has once it has applied the request. */
	private static ActualActionsPolicy policy(
			long id,
			ActionsPolicyRequest request
	) {
		return ActualTypes.actionsPolicy(
				new ActionsPolicyResponse(
						id,
						request.name(),
						request.enforcement(),
						null,
						request.conditions(),
						request.rules()
				)
		);
	}

	/** One run of {@code --fix} over the policies. */
	private final class Run {

		private final PullRequestTargetBlock block;
		private final Map<Long, ActualActionsPolicy> live = new LinkedHashMap<>();
		private final List<FixResult.Unfixed> unfixed = new ArrayList<>();
		private @Nullable Long guard;
		private @Nullable String guardFailure;

		private Run(
				PullRequestTargetBlock block,
				List<ActualActionsPolicy> actual
		) {
			this.block = block;
			actual.forEach(policy -> live.put(policy.id(), policy));
		}

		/** Whether any request may go out, for the preview. */
		private boolean canStart(List<Write> writes, List<Deletion> deletions) {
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
							write -> held(
									write.items(),
									whyHeld("written", after(write))
							)
					);
					break;
				}
			}
			if (unfixed.isEmpty()) {
				delete(new ArrayList<>(deletions));
			} else {
				var holding = new LinkedHashSet<String>();
				unfixed.forEach(u -> holding.add(namespaced(u.item().path())));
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
							deletion -> held(
									List.of(deletion.item()),
									whyHeld("deleted", after(deletion))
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
							it -> block.opens(live.values(), after.apply(it))
									.isEmpty()
					)
					.min(
							Comparator.comparingInt(
									it -> block.open(after.apply(it)).size()
							)
					)
					.orElse(null);
		}

		private Collection<ActualActionsPolicy> after(Write write) {
			var after = new LinkedHashMap<>(live);
			put(after, write);
			return after.values();
		}

		private static void put(
				Map<Long, ActualActionsPolicy> policies,
				Write write
		) {
			// No policy has a negative id.
			long id = Objects
					.requireNonNullElse(write.id(), -1L - policies.size());
			policies.put(id, policy(id, write.request()));
		}

		private Collection<ActualActionsPolicy> after(Deletion deletion) {
			var after = new LinkedHashMap<>(live);
			after.remove(deletion.policy().id());
			return after.values();
		}

		private void write(Write write) {
			try {
				Long id = write.id();
				ActionsPolicyResponse answer = id == null
						? client.createActionsPolicy(ref, write.request())
						: client.updateActionsPolicy(ref, id, write.request());
				ActualActionsPolicy wanted = policy(
						answer.id(),
						write.request()
				);
				ActualActionsPolicy got = ActualTypes.actionsPolicy(answer);
				live.put(got.id(), got);
				if (!compare(wanted, got).isEmpty()) {
					failed(
							write.items(),
							"GitHub accepted the change but did not apply it: it still reports "
									+ got.describe()
					);
				}
			} catch (GitHubApiException e) {
				failed(write.items(), e.getMessage());
			}
		}

		private void delete(Deletion deletion) {
			try {
				client.deleteActionsPolicy(ref, deletion.policy().id());
				live.remove(deletion.policy().id());
			} catch (GitHubApiException e) {
				failed(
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
			return block.opens(live.values(), end.values()).isEmpty();
		}

		private boolean setGuard(List<Write> writes, List<Deletion> deletions) {
			if (guard != null || guardFailure != null
					|| !guardCanGoAgain(writes, deletions)) {
				return false;
			}
			try {
				long id = client.createActionsPolicy(ref, guard()).id();
				live.put(id, policy(id, guard()));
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
			if (block.opens(live.values(), after.values()).isEmpty()) {
				try {
					client.deleteActionsPolicy(ref, guard);
					return;
				} catch (GitHubApiException e) {
					reason = "the policy \"" + GUARD
							+ "\", which the next --fix deletes, is still there: "
							+ e.getMessage();
				}
			}
			if (unfixed.isEmpty()) {
				unfixed.addAll(
						FixResult
								.failed(List.of(last), "applied, but " + reason)
								.unfixedItems()
				);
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

		private String whyHeld(
				String what,
				Collection<ActualActionsPolicy> after
		) {
			String reason = "not " + what
					+ ", because GitHub would then let pull_request_target start "
					+ block.describe(block.opens(live.values(), after))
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

		/** GitHub's text is about the temporary policy, if there is one. */
		private void held(List<DriftItem> items, String reason) {
			unfixed.addAll(FixResult.failed(items, reason).unfixedItems());
		}

		private void failed(List<DriftItem> items, @Nullable String reason) {
			unfixed.addAll(FixResult.Unfixed.together(items, reason));
		}

	}

}
