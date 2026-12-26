package io.github.arlol.githubcheck.actual;

import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import org.jspecify.annotations.Nullable;

/**
 * Which of an organization's repositories a rule on GitHub covers. GitHub takes
 * one kind of condition, so only one of the three should be there; all are null
 * where GitHub shows none drifty knows, and on a repository's own ruleset.
 */
public record RepositoryCondition(
		@Nullable ByName byName,
		@Nullable Selected selected,
		@Nullable ByProperty byProperty
) {

	public static final RepositoryCondition NONE = new RepositoryCondition(
			null,
			null,
			null
	);

	/** Names or patterns, and whether the repositories may be renamed. */
	public record ByName(
			Set<String> include,
			Set<String> exclude,
			boolean isProtected
	) {

		public ByName {
			include = Set.copyOf(include);
			exclude = Set.copyOf(exclude);
		}

	}

	/**
	 * Repositories picked one by one. GitHub stores their ids.
	 *
	 * @param unnamed the ids GitHub does not list to this token, or null where
	 *                GitHub left out the ids altogether
	 */
	public record Selected(
			Set<String> names,
			@Nullable Set<Long> unnamed
	) {

		public Selected {
			names = Set.copyOf(names);
			unnamed = unnamed == null ? null : Set.copyOf(unnamed);
		}

	}

	public record ByProperty(
			Set<Property> include,
			Set<Property> exclude
	) {

		public ByProperty {
			include = Set.copyOf(include);
			exclude = Set.copyOf(exclude);
		}

	}

	/** Rendered as {@code <source>:<name>=<values>} when compared. */
	public record Property(
			String name,
			Set<String> propertyValues,
			String source
	) {

		public Property {
			propertyValues = Set.copyOf(propertyValues);
		}

		@Override
		public String toString() {
			return source + ":" + name + "="
					+ propertyValues.stream().sorted().toList();
		}

	}

	/**
	 * Why a write would replace a selection drifty cannot name, or null where
	 * it can.
	 */
	public @Nullable String unknown() {
		if (byName == null && selected == null && byProperty == null) {
			return "GitHub does not say in a way drifty knows which repositories it covers";
		}
		if (selected == null) {
			return null;
		}
		var unnamed = selected.unnamed();
		if (unnamed == null) {
			return "GitHub does not say which repositories are selected";
		}
		if (!unnamed.isEmpty()) {
			return "it covers repositories GitHub does not list to this token, by id "
					+ new TreeSet<>(unnamed);
		}
		return null;
	}

	/** Why no config can declare this condition, or null where one can. */
	public @Nullable String undeclarable() {
		String unknown = unknown();
		if (unknown != null) {
			return unknown;
		}
		if (Stream.of(byName, selected, byProperty)
				.filter(Objects::nonNull)
				.count() > 1) {
			return "it has more than one kind of condition for its repositories";
		}
		if (selected != null && selected.names().isEmpty()) {
			return "its list of selected repositories is empty";
		}
		if (byName != null && byName.include().isEmpty()) {
			return "its list of repository names is empty";
		}
		if (byProperty != null && byProperty.include().isEmpty()
				&& byProperty.exclude().isEmpty()) {
			return "its list of repository properties is empty";
		}
		return null;
	}

}
