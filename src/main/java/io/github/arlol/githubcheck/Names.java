package io.github.arlol.githubcheck;

import java.text.Normalizer;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.regex.Pattern;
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
 * For labels and rulesets GitHub goes further when it checks that a name is
 * free: see {@link #folded}.
 * <p>
 * {@link String#equalsIgnoreCase} and {@link String#CASE_INSENSITIVE_ORDER} go
 * further than GitHub and take the Turkish dotless ı for an i.
 */
public final class Names {

	private static final Comparator<String> ORDER = Comparator
			.comparing(name -> name.toLowerCase(Locale.ROOT));

	/**
	 * Only after a Latin letter: for other scripts nobody has tried it. The dot
	 * of a Turkish İ stays, which GitHub keeps apart from an i.
	 */
	private static final Pattern ACCENTS = Pattern
			.compile("(?<=\\p{IsLatin})(?!(?<=i)\\x{307})\\p{Mn}+");

	private Names() {
	}

	/**
	 * What GitHub compares when it checks that a new label's or ruleset's name
	 * is free: "Café", "cafe" and " CAFE " are one name, and so are "Straße"
	 * and "STRASSE".
	 */
	public static String folded(String name) {
		String lower = name.strip().toLowerCase(Locale.ROOT);
		String decomposed = Normalizer.normalize(lower, Normalizer.Form.NFD);
		return ACCENTS.matcher(decomposed).replaceAll("").replace("ß", "ss");
	}

	/**
	 * Which of {@code actual} each wanted name means. The same spelling goes
	 * first; what is left is matched by its {@link #folded} name. Nothing is
	 * handed out twice, and a name that means nothing on GitHub is not in the
	 * map.
	 */
	public static <T> Map<String, T> matchFolded(
			Collection<String> wanted,
			Collection<T> actual,
			Function<T, String> name
	) {
		var matches = new LinkedHashMap<String, T>();
		Set<T> free = Collections.newSetFromMap(new IdentityHashMap<>());
		free.addAll(actual);
		for (String want : wanted) {
			actual.stream()
					.filter(it -> name.apply(it).equals(want))
					.findFirst()
					.filter(free::remove)
					.ifPresent(it -> matches.put(want, it));
		}
		for (String want : wanted) {
			if (!matches.containsKey(want)) {
				String folded = folded(want);
				actual.stream()
						.filter(free::contains)
						.filter(it -> folded(name.apply(it)).equals(folded))
						.findFirst()
						.filter(free::remove)
						.ifPresent(it -> matches.put(want, it));
			}
		}
		return Collections.unmodifiableMap(matches);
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
		map.putAll(byName);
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
