package io.github.arlol.githubcheck.drift;

import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.client.BranchPattern;

/**
 * Which of some patterns a name nobody has read may match at the same time.
 * Every name matches exactly one of the sets, so what holds for all sets holds
 * for all names. Some sets may have no name: whether two patterns overlap is
 * answered with yes in doubt.
 */
final class PatternClasses {

	/** Reached only by patterns that nearly all overlap. */
	private static final int LIMIT = 1024;

	private PatternClasses() {
	}

	/**
	 * @return null where the patterns overlap in too many ways to look at each
	 */
	static @Nullable Set<Set<String>> of(Collection<String> patterns) {
		List<String> all = List.copyOf(new TreeSet<>(patterns));
		var classes = new LinkedHashSet<Set<String>>();
		classes.add(Set.of());
		for (String pattern : all) {
			if (!BranchPattern.isPattern(pattern)) {
				continue;
			}
			for (Set<String> some : List.copyOf(classes)) {
				if (some.stream().allMatch(it -> mayOverlap(it, pattern))) {
					var more = new HashSet<>(some);
					more.add(pattern);
					classes.add(more);
				}
			}
			if (classes.size() > LIMIT) {
				return null;
			}
		}
		classes.removeIf(
				some -> all.stream()
						.anyMatch(
								wide -> !some.contains(wide)
										&& mustMatch(some, wide)
						)
		);
		for (String name : all) {
			if (!BranchPattern.isPattern(name)) {
				var some = new HashSet<String>();
				some.add(name);
				all.stream()
						.filter(it -> BranchPattern.matches(it, name))
						.forEach(some::add);
				classes.add(some);
			}
		}
		return classes;
	}

	/** Whether the pattern matches everything. */
	static boolean isUniversal(String pattern) {
		String last = lastPart(pattern);
		return !last.isEmpty() && last.chars().allMatch(c -> c == '*');
	}

	private static boolean mustMatch(Set<String> some, String wide) {
		return isUniversal(wide)
				|| some.stream().anyMatch(narrow -> includes(wide, narrow));
	}

	/** Whether the pattern surely matches all that the narrower one does. */
	static boolean includes(String wide, String narrow) {
		return !lastPart(wide).matches(".*[?\\[\\\\].*")
				&& !lastPart(narrow).matches(".*[\\[\\\\].*")
				&& BranchPattern.matches(wide, narrow);
	}

	private static String lastPart(String pattern) {
		return pattern.substring(pattern.lastIndexOf('/') + 1);
	}

	private static boolean mayOverlap(String a, String b) {
		String startA = a.split("[*?\\[\\\\]", 2)[0];
		String startB = b.split("[*?\\[\\\\]", 2)[0];
		String endA = end(a);
		String endB = end(b);
		return (startA.startsWith(startB) || startB.startsWith(startA))
				&& (endA.endsWith(endB) || endB.endsWith(endA));
	}

	/** What a match surely ends with. */
	private static String end(String pattern) {
		return pattern.matches(".*[\\[\\\\].*") ? ""
				: pattern.substring(
						Math.max(
								pattern.lastIndexOf('*'),
								pattern.lastIndexOf('?')
						) + 1
				);
	}

}
