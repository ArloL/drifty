package io.github.arlol.githubcheck.actual;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.client.BranchPattern;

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

	/** Every repository, among the names. */
	public static final String ALL = "~ALL";

	/**
	 * Names or patterns, and whether the repositories may be renamed.
	 *
	 * @param misspelled see {@link RepositoryCondition#misspelled}
	 */
	public record ByName(
			Set<String> include,
			Set<String> exclude,
			boolean isProtected,
			Set<String> misspelled
	) {

		public ByName {
			include = Set.copyOf(include);
			exclude = Set.copyOf(exclude);
			misspelled = Set.copyOf(misspelled);
		}

		public ByName(
				Set<String> include,
				Set<String> exclude,
				boolean isProtected
		) {
			this(include, exclude, isProtected, Set.of());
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
			return "it covers repositories that are deleted or not visible to drifty's token, by id "
					+ new TreeSet<>(unnamed);
		}
		return null;
	}

	/**
	 * Those names and patterns that match a repository only in another case,
	 * which for GitHub is no match (tried on 2026-12-26 with a policy, on
	 * 2026-12-28 with a ruleset).
	 */
	public static Set<String> misspelled(
			Collection<String> patterns,
			Collection<String> repositories
	) {
		return patterns.stream()
				.filter(
						pattern -> repositories.stream()
								.noneMatch(
										it -> BranchPattern.matches(pattern, it)
								)
				)
				.filter(
						pattern -> repositories.stream()
								.anyMatch(
										it -> BranchPattern.matches(
												pattern.toLowerCase(
														Locale.ROOT
												),
												it.toLowerCase(Locale.ROOT)
										)
								)
				)
				.collect(Collectors.toCollection(TreeSet::new));
	}

	/** Everything it says, for a report that is the last to know it. */
	public String describe() {
		var parts = new ArrayList<String>();
		if (byName != null) {
			parts.add(
					described(byName.include(), byName.exclude())
							+ (byName.isProtected()
									? ", which may not be renamed"
									: "")
			);
		}
		if (selected != null) {
			var all = new ArrayList<String>(selected.names());
			var unnamed = selected.unnamed();
			if (unnamed != null) {
				unnamed.forEach(id -> all.add("id " + id));
			}
			parts.add("the repositories " + described(all, Set.of()));
		}
		if (byProperty != null) {
			parts.add(
					"those with " + described(
							byProperty.include(),
							byProperty.exclude()
					)
			);
		}
		return parts.isEmpty() ? "repositories GitHub does not name"
				: String.join(" and ", parts);
	}

	private static String described(
			Collection<?> include,
			Collection<?> exclude
	) {
		return joined(include)
				+ (exclude.isEmpty() ? "" : " except " + joined(exclude));
	}

	private static String joined(Collection<?> values) {
		return values.isEmpty() ? "nothing"
				: values.stream()
						.map(Object::toString)
						.sorted()
						.collect(Collectors.joining(", "));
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
		if (byName != null && !byName.misspelled().isEmpty()) {
			return "it names repositories in another case than theirs, which matches nothing: "
					+ String.join(", ", new TreeSet<>(byName.misspelled()));
		}
		if (byProperty != null && byProperty.include().isEmpty()
				&& byProperty.exclude().isEmpty()) {
			return "its list of repository properties is empty";
		}
		return null;
	}

}
