package io.github.arlol.githubcheck.drift;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import io.github.arlol.githubcheck.actual.ActualActionsPolicy;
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
final class PullRequestTargetBlock {

	static final String EVENT = Drifty.ActionsPolicyEvent.PULL_REQUEST_TARGET
			.toString();

	private static final String FOLDER = ".github/workflows/";
	private static final String ANY_OTHER = FOLDER + "<any other>";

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
					.filter(path -> path.startsWith(FOLDER))
					.forEach(workflows::add);
		}
		this.wanted = new HashSet<>();
		for (String workflow : workflows) {
			if (wanted.stream()
					.filter(policy -> covers(policy, workflow))
					.anyMatch(PullRequestTargetBlock::letsItThrough)) {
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

	String describe(Set<String> opened) {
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
				.anyMatch(
						pattern -> pattern.equals(workflow)
								|| glob(pattern).matcher(workflow).matches()
				);
	}

	private static Pattern glob(String pattern) {
		var regex = new StringBuilder();
		pattern.codePoints().forEach(c -> {
			switch (c) {
			case '*' -> regex.append("[^/]*");
			case '?' -> regex.append("[^/]");
			default -> regex.append(Pattern.quote(Character.toString(c)));
			}
		});
		return Pattern.compile(regex.toString());
	}

}
