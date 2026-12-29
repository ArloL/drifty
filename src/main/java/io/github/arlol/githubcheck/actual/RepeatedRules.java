package io.github.arlol.githubcheck.actual;

import java.util.Collection;
import java.util.List;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Rules of one type a ruleset or an Actions policy has more than once. A config
 * has room for one, so they count among the rules drifty cannot write, each
 * type as one entry such as "two rules of type deletion".
 */
public final class RepeatedRules {

	private static final String OF_TYPE = " rules of type ";

	private RepeatedRules() {
	}

	/** @param types the type of every rule, as GitHub spells it */
	public static List<String> of(Collection<String> types) {
		return types.stream()
				.collect(
						Collectors.groupingBy(
								Function.identity(),
								TreeMap::new,
								Collectors.counting()
						)
				)
				.entrySet()
				.stream()
				.filter(e -> e.getValue() > 1)
				.map(
						e -> (e.getValue() == 2 ? "two" : e.getValue())
								+ OF_TYPE + e.getKey()
				)
				.toList();
	}

	/** Those of {@code rules} that are here for being repeated, or "". */
	public static String in(Collection<String> rules) {
		return sorted(rules, RepeatedRules::isRepeated);
	}

	/** The others, whose type drifty does not know, or "". */
	public static String unknownIn(Collection<String> rules) {
		return sorted(rules, rule -> !isRepeated(rule));
	}

	private static boolean isRepeated(String rule) {
		return rule.contains(OF_TYPE);
	}

	private static String sorted(
			Collection<String> rules,
			Predicate<String> which
	) {
		return rules.stream()
				.filter(which)
				.sorted()
				.collect(Collectors.joining(", "));
	}

}
