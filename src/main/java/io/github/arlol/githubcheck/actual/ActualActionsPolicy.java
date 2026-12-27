package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * An Actions policy of a repository's or an organization's own.
 *
 * @param enforcement      in the config's spelling
 * @param includeWorkflows empty for every workflow, which GitHub means by it
 *                         too, beside an exclude (tried on 2026-12-26)
 * @param allowedEvents    null without an event rule
 * @param allowedActors    null without a rule for them
 * @param unwritableRules  the rules a config cannot declare
 * @param repositories     null on a repository's
 * @param misspelled       names of repositories in the condition in another
 *                         case than theirs, with which GitHub matches nothing
 */
public record ActualActionsPolicy(
		long id,
		String name,
		@Nullable String enforcement,
		List<String> includeWorkflows,
		List<String> excludeWorkflows,
		@Nullable List<String> allowedEvents,
		boolean requireLockfile,
		@Nullable List<Actor> allowedActors,
		List<String> unwritableRules,
		@Nullable RepositoryCondition repositories,
		Set<String> misspelled
) {

	/** Rendered as {@code <type>:<id>}. */
	public record Actor(
			long id,
			String type
	) {

		/**
		 * Write, Maintain and Admin, from the most people to the fewest. The
		 * API does not list them; the ids are those the Terraform provider
		 * documents for a ruleset's bypass actors.
		 */
		private static final List<Long> ROLES = List.of(4L, 2L, 5L);

		/** Whether whoever {@code other} stands for is meant here too. */
		public boolean includes(Actor other) {
			return equals(other) || type.equals("RepositoryRole")
					&& other.type.equals(type) && ROLES.contains(id)
					&& ROLES.indexOf(id) < ROLES.indexOf(other.id);
		}

		@Override
		public String toString() {
			return type + ":" + id;
		}

	}

	/** What the schema takes for a workflow, see config/drifty.pkl. */
	private static final Pattern WORKFLOW_PATH = Pattern.compile(
			"\\.github/workflows/([^/{}]+\\.ya?ml|[^/{}]*[*?][^/{}]*)"
	);

	public ActualActionsPolicy {
		includeWorkflows = List.copyOf(sorted(includeWorkflows));
		excludeWorkflows = List.copyOf(sorted(excludeWorkflows));
		allowedEvents = allowedEvents == null ? null
				: List.copyOf(sorted(allowedEvents));
		allowedActors = allowedActors == null ? null
				: List.copyOf(
						allowedActors.stream()
								.distinct()
								.sorted(Comparator.comparing(Actor::toString))
								.toList()
				);
		unwritableRules = List.copyOf(sorted(unwritableRules));
		misspelled = Set.copyOf(misspelled);
	}

	/** A repository's own, for whoever starts the workflows. */
	public ActualActionsPolicy(
			long id,
			String name,
			@Nullable String enforcement,
			List<String> includeWorkflows,
			List<String> excludeWorkflows,
			@Nullable List<String> allowedEvents,
			boolean requireLockfile,
			List<String> unwritableRules
	) {
		this(
				id,
				name,
				enforcement,
				includeWorkflows,
				excludeWorkflows,
				allowedEvents,
				requireLockfile,
				null,
				unwritableRules,
				null,
				Set.of()
		);
	}

	private static List<String> sorted(List<String> values) {
		return values.stream().distinct().sorted().toList();
	}

	public boolean active() {
		return Drifty.RulesetEnforcement.ACTIVE.toString().equals(enforcement);
	}

	public boolean disabled() {
		return Drifty.RulesetEnforcement.DISABLED.toString()
				.equals(enforcement);
	}

	public boolean everyWorkflow() {
		return includeWorkflows.isEmpty();
	}

	/** Why a config cannot declare this policy, or null where it can. */
	public @Nullable String undeclarable() {
		if (!unwritableRules.isEmpty()) {
			return "it has the rule " + String.join(", ", unwritableRules);
		}
		if (allowedEvents == null && !requireLockfile
				&& allowedActors == null) {
			return "it has no rule";
		}
		String reason = undeclarableActors();
		if (reason == null) {
			reason = undeclarableRepositories();
		}
		if (reason != null) {
			return reason;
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

	private @Nullable String undeclarableActors() {
		if (allowedActors == null) {
			return null;
		}
		if (allowedActors.isEmpty()) {
			return "it allows nobody";
		}
		return allowedActors.stream()
				.filter(
						actor -> Stream
								.of(Drifty.ActionsPolicyActorType.values())
								.noneMatch(
										known -> known.toString()
												.equals(actor.type())
								)
				)
				.findFirst()
				.map(actor -> "drifty does not know the actor " + actor)
				.orElse(null);
	}

	private @Nullable String undeclarableRepositories() {
		if (repositories == null) {
			return null;
		}
		String reason = repositories.undeclarable();
		if (reason != null) {
			return reason;
		}
		if (!misspelled.isEmpty()) {
			return "it names repositories in another case than theirs, which matches nothing: "
					+ String.join(", ", sorted(List.copyOf(misspelled)));
		}
		var byName = repositories.byName();
		return byName == null ? null
				: Stream.concat(
						byName.include().stream(),
						byName.exclude().stream()
				)
						.filter(name -> name.isBlank() || name.contains("/"))
						.findFirst()
						.map(
								name -> "it names the repository \"" + name
										+ "\", which matches nothing"
						)
						.orElse(
								byName.exclude()
										.contains(RepositoryCondition.ALL)
												? "it excludes every repository"
												: null
						);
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
		if (repositories != null) {
			text.append("; in ").append(repositories.describe());
		}
		if (allowedEvents != null) {
			text.append("; events: ")
					.append(
							allowedEvents.isEmpty() ? "none"
									: String.join(", ", allowedEvents)
					);
		}
		if (allowedActors != null) {
			text.append("; actors: ")
					.append(
							allowedActors.isEmpty() ? "nobody"
									: String.join(
											", ",
											allowedActors.stream()
													.map(Actor::toString)
													.toList()
									)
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
