package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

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
		return unknown.isEmpty() ? null
				: unknown.stream()
						.sorted()
						.collect(
								Collectors.joining(
										", ",
										"drifty does not know the form of a rule for ",
										""
								)
						);
	}

}
