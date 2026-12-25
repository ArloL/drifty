package io.github.arlol.githubcheck;

import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.jspecify.annotations.Nullable;

/**
 * Names GitHub finds whatever their case: logins, slugs, repositories,
 * environments, secrets, variables and labels. Everything here compares them
 * that way and hands them back as they were spelled.
 * <p>
 * Not for a name GitHub is not known to treat like this: two that differ in
 * case may then be two things, and one of them would go unnoticed.
 * <p>
 * {@link String#equalsIgnoreCase} and {@link String#CASE_INSENSITIVE_ORDER} go
 * further than GitHub and take the Turkish dotless ı for an i.
 */
public final class Names {

	private static final Comparator<String> ORDER = Comparator
			.comparing(name -> name.toLowerCase(Locale.ROOT));

	private Names() {
	}

	public static boolean same(@Nullable String a, @Nullable String b) {
		return Objects.equals(a, b)
				|| a != null && b != null && ORDER.compare(a, b) == 0;
	}

	/** A set that finds a name in any case. */
	public static Set<String> set(Collection<String> names) {
		var set = new TreeSet<>(ORDER);
		set.addAll(names);
		return Collections.unmodifiableSet(set);
	}

	/** A map that finds a name in any case. */
	public static <V> Map<String, V> map(Map<String, V> byName) {
		var map = new TreeMap<String, V>(ORDER);
		// Not putAll, which takes over the order of a sorted map.
		byName.forEach(map::put);
		return Collections.unmodifiableMap(map);
	}

	/** Those of {@code names} that {@code others} has in no case. */
	public static Set<String> without(
			Collection<String> names,
			Collection<String> others
	) {
		Set<String> found = set(others);
		return names.stream()
				.filter(name -> !found.contains(name))
				.collect(Collectors.toCollection(LinkedHashSet::new));
	}

}
