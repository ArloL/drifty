package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * The files Copilot must ignore in an organization.
 *
 * @param rules   the paths by repository, in GitHub's order
 * @param unknown the repositories with a rule that is no plain path
 */
public record ActualCopilotContentExclusion(
		Map<String, List<String>> rules,
		List<String> unknown
) {

	public ActualCopilotContentExclusion {
		rules = Collections.unmodifiableMap(new LinkedHashMap<>(rules));
		unknown = List.copyOf(unknown);
	}

	/** Why no config can say all of it, or null where one can. */
	public @Nullable String undeclarable() {
		var reasons = new ArrayList<String>();
		if (!unknown.isEmpty()) {
			reasons.add(
					"drifty does not know the form of a rule for "
							+ String.join(", ", new TreeSet<>(unknown))
			);
		}
		var spellings = new TreeMap<String, Set<String>>();
		Stream.concat(rules.keySet().stream(), unknown.stream())
				.forEach(
						repository -> spellings
								.computeIfAbsent(
										repository.toLowerCase(Locale.ROOT),
										_ -> new TreeSet<>()
								)
								.add(repository)
				);
		for (var same : spellings.values()) {
			if (same.size() > 1) {
				reasons.add(
						"GitHub has rules for " + String.join(", ", same)
								+ ", which differ only in case"
				);
			}
		}
		return reasons.isEmpty() ? null : String.join("; ", reasons);
	}

}
