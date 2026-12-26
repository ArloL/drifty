package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * An Actions policy of a repository's own.
 *
 * @param enforcement      in the config's spelling
 * @param includeWorkflows empty for every workflow
 * @param allowedEvents    null without an event rule
 * @param unwritableRules  the rules a config cannot declare
 */
public record ActualActionsPolicy(
		long id,
		String name,
		@Nullable String enforcement,
		List<String> includeWorkflows,
		List<String> excludeWorkflows,
		@Nullable List<String> allowedEvents,
		boolean requireLockfile,
		List<String> unwritableRules
) {

	/** What the schema takes for a workflow, see config/drifty.pkl. */
	private static final Pattern WORKFLOW_PATH = Pattern.compile(
			"\\.github/workflows/([^/{}]+\\.ya?ml|[^/{}]*[*?][^/{}]*)"
	);

	public ActualActionsPolicy {
		includeWorkflows = List.copyOf(sorted(includeWorkflows));
		excludeWorkflows = List.copyOf(sorted(excludeWorkflows));
		allowedEvents = allowedEvents == null ? null
				: List.copyOf(sorted(allowedEvents));
		unwritableRules = List.copyOf(sorted(unwritableRules));
	}

	private static List<String> sorted(List<String> values) {
		return values.stream().distinct().sorted().toList();
	}

	public boolean active() {
		return Drifty.RulesetEnforcement.ACTIVE.toString().equals(enforcement);
	}

	public boolean everyWorkflow() {
		return includeWorkflows.isEmpty();
	}

	/** Why a config cannot declare this policy, or null where it can. */
	public @Nullable String undeclarable() {
		if (!unwritableRules.isEmpty()) {
			return "it has the rule " + String.join(", ", unwritableRules);
		}
		if (allowedEvents == null && !requireLockfile) {
			return "it has no rule";
		}
		if (allowedEvents != null) {
			if (allowedEvents.isEmpty()) {
				return "it allows no event";
			}
			List<String> unknown = allowedEvents.stream()
					.filter(
							event -> Stream
									.of(Drifty.ActionsPolicyEvent.values())
									.noneMatch(
											known -> known.toString()
													.equals(event)
									)
					)
					.toList();
			if (!unknown.isEmpty()) {
				return "drifty does not know the event "
						+ String.join(", ", unknown);
			}
		}
		List<String> paths = Stream
				.concat(includeWorkflows.stream(), excludeWorkflows.stream())
				.filter(path -> !WORKFLOW_PATH.matcher(path).matches())
				.toList();
		return paths.isEmpty() ? null
				: "drifty does not support the path "
						+ String.join(", ", paths);
	}

	/** Everything it holds, for a report that is the last to know it. */
	public String describe() {
		var text = new StringBuilder();
		text.append(enforcement).append(", for ");
		text.append(
				everyWorkflow() ? "every workflow"
						: String.join(", ", includeWorkflows)
		);
		if (!excludeWorkflows.isEmpty()) {
			text.append(" except ").append(String.join(", ", excludeWorkflows));
		}
		if (allowedEvents != null) {
			text.append("; events: ")
					.append(
							allowedEvents.isEmpty() ? "none"
									: String.join(", ", allowedEvents)
					);
		}
		if (requireLockfile) {
			text.append("; requires a lockfile");
		}
		if (!unwritableRules.isEmpty()) {
			text.append("; has the rule ")
					.append(String.join(", ", unwritableRules));
		}
		return text.toString();
	}

}
