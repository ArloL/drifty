package io.github.arlol.githubcheck.drift;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.actual.ActualActionsPolicy;
import io.github.arlol.githubcheck.client.BranchPattern;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Whether GitHub blocks {@code pull_request_target} under a set of Actions
 * policies. By itself it does so in a public repository, and stops as soon as
 * there is one policy with an event rule, whatever that policy's enforcement,
 * events or workflows. Then only an active one that covers a workflow blocks
 * the event there (tried on 2026-12-26).
 * <p>
 * The workflows themselves are not known, so each path a policy names stands
 * for those it matches, and {@link #ANY_OTHER} for the rest.
 */
final class PullRequestTargetBlock implements ActionsPolicyWrites.Block {

	static final String EVENT = Drifty.ActionsPolicyEvent.PULL_REQUEST_TARGET
			.toString();

	private static final String FOLDER = ".github/workflows/";
	private static final String ANY_OTHER = FOLDER + "<any other>";

	private final Collection<ActualActionsPolicy> declared;
	private final Collection<ActualActionsPolicy> actual;
	private final Set<String> workflows;
	private final Set<String> wanted;

	/**
	 * @param wanted  what the config declares
	 * @param actual  what GitHub has
	 * @param applies false where there is nothing to protect
	 */
	PullRequestTargetBlock(
			Collection<ActualActionsPolicy> wanted,
			Collection<ActualActionsPolicy> actual,
			boolean applies
	) {
		this.declared = List.copyOf(wanted);
		this.actual = List.copyOf(actual);
		this.workflows = new TreeSet<>();
		if (applies) {
			workflows.add(ANY_OTHER);
			Stream.of(wanted, actual)
					.flatMap(Collection::stream)
					.flatMap(
							policy -> Stream.of(
									policy.includeWorkflows(),
									policy.excludeWorkflows()
							)
					)
					.flatMap(List::stream)
					.map(PullRequestTargetBlock::inFolder)
					.filter(Objects::nonNull)
					.forEach(workflows::add);
		}
		this.wanted = new HashSet<>();
		for (String workflow : workflows) {
			List<ActualActionsPolicy> covering = wanted.stream()
					.filter(policy -> covers(policy, workflow))
					.toList();
			// GitHub starts it only if every one of them allows the event.
			if (!covering.isEmpty() && covering.stream()
					.allMatch(PullRequestTargetBlock::letsItThrough)) {
				this.wanted.add(workflow);
			}
		}
	}

	/** The workflows the event starts, whether the config wants it or not. */
	Set<String> open(Collection<ActualActionsPolicy> policies) {
		var open = new TreeSet<String>();
		if (policies.stream()
				.anyMatch(policy -> policy.allowedEvents() != null)) {
			for (String workflow : workflows) {
				if (policies.stream()
						.filter(policy -> covers(policy, workflow))
						.allMatch(PullRequestTargetBlock::letsItThrough)) {
					open.add(workflow);
				}
			}
		}
		return open;
	}

	/** The workflows an active policy keeps the event from starting. */
	Set<String> blocked(Collection<ActualActionsPolicy> policies) {
		return workflows.stream()
				.filter(
						workflow -> policies.stream()
								.anyMatch(
										policy -> covers(policy, workflow)
												&& !letsItThrough(policy)
								)
				)
				.collect(Collectors.toSet());
	}

	/** What a change would open although the config does not ask for it. */
	Set<String> opens(
			Collection<ActualActionsPolicy> before,
			Collection<ActualActionsPolicy> after
	) {
		Set<String> opened = open(after);
		opened.removeAll(open(before));
		opened.removeAll(wanted);
		return opened;
	}

	@Override
	public boolean wouldOpen(
			Collection<ActualActionsPolicy> before,
			Collection<ActualActionsPolicy> after
	) {
		return !opens(before, after).isEmpty();
	}

	@Override
	public String describeOpened(
			Collection<ActualActionsPolicy> before,
			Collection<ActualActionsPolicy> after
	) {
		return describe(opens(before, after));
	}

	@Override
	public int countOpen(Collection<ActualActionsPolicy> policies) {
		return open(policies).size();
	}

	@Override
	public PullRequestTargetBlock including(ActualActionsPolicy policy) {
		var more = new ArrayList<>(actual);
		more.add(policy);
		return new PullRequestTargetBlock(declared, more, !workflows.isEmpty());
	}

	private String describe(Set<String> opened) {
		return opened.stream()
				.map(
						workflow -> !workflow.equals(ANY_OTHER) ? workflow
								: workflows.size() == 1 ? "every workflow"
										: "every other workflow"
				)
				.collect(Collectors.joining(", "));
	}

	private static boolean covers(ActualActionsPolicy policy, String workflow) {
		return policy.active() && policy.allowedEvents() != null
				&& (policy.everyWorkflow()
						|| anyMatches(policy.includeWorkflows(), workflow))
				&& !anyMatches(policy.excludeWorkflows(), workflow);
	}

	private static boolean letsItThrough(ActualActionsPolicy policy) {
		var events = policy.allowedEvents();
		return events != null && events.contains(EVENT);
	}

	private static boolean anyMatches(List<String> patterns, String workflow) {
		return patterns.stream()
				.map(PullRequestTargetBlock::inFolder)
				.filter(Objects::nonNull)
				.anyMatch(pattern -> matchesAll(pattern, workflow));
	}

	/**
	 * The path as one directly in the workflows' folder, or null where it
	 * matches nothing there: {@code **}{@code /a.yaml} does, {@code **} not.
	 */
	private static @Nullable String inFolder(String path) {
		int name = path.lastIndexOf('/') + 1;
		return BranchPattern
				.matches(path.substring(0, name) + "x", FOLDER + "x")
						? FOLDER + path.substring(name)
						: null;
	}

	/**
	 * Whether the pattern matches every workflow the other path stands for. If
	 * that is not certain, it does not: a policy then counts as no block.
	 */
	private static boolean matchesAll(String pattern, String workflow) {
		String name = pattern.substring(FOLDER.length());
		if (pattern.equals(workflow) || name.matches("\\*+")) {
			return true;
		}
		if (workflow.equals(ANY_OTHER)) {
			return false;
		}
		return (!BranchPattern.isPattern(workflow)
				|| !name.matches(".*[?\\[\\\\].*")
						&& !workflow.matches(".*[\\[\\\\].*"))
				&& BranchPattern.matches(pattern, workflow);
	}

}
