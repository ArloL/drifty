package io.github.arlol.githubcheck.actual;

import java.util.List;

/**
 * How Copilot reviews a repository's pull requests.
 *
 * @param reviewEffort           {@link #INHERIT} when the repository has none
 *                               of its own, or one GitHub no longer offers it
 * @param availableReviewEfforts what GitHub would accept beside
 *                               {@link #INHERIT}
 * @param severityFilter         in the config's spelling, or GitHub's own where
 *                               the config has none
 */
public record ActualCopilotCodeReview(
		String reviewEffort,
		List<String> availableReviewEfforts,
		String severityFilter,
		boolean customInstructions,
		boolean mcp,
		boolean publicRepositorySearch
) {

	public static final String INHERIT = "inherit";

	public ActualCopilotCodeReview {
		availableReviewEfforts = List.copyOf(availableReviewEfforts);
	}

	public boolean offers(String effort) {
		return INHERIT.equals(effort)
				|| availableReviewEfforts.contains(effort);
	}

}
