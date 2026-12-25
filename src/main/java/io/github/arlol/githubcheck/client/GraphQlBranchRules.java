package io.github.arlol.githubcheck.client;

import java.util.Map;
import java.util.Set;

/**
 * What GitHub says about single branches. One it names in neither has no rule.
 *
 * @param patterns the pattern of the classic protection rule that applies, by
 *                 branch
 * @param absent   the branches that do not exist
 */
public record GraphQlBranchRules(
		Map<String, String> patterns,
		Set<String> absent
) {

	public static final GraphQlBranchRules NONE = new GraphQlBranchRules(
			Map.of(),
			Set.of()
	);

	public GraphQlBranchRules {
		patterns = Map.copyOf(patterns);
		absent = Set.copyOf(absent);
	}

}
