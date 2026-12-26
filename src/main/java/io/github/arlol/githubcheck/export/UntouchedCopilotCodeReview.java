package io.github.arlol.githubcheck.export;

import io.github.arlol.githubcheck.actual.ActualCopilotCodeReview;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * How Copilot reviews a repository nobody configured, which an export leaves
 * out. The schema leaves these fields unset, so it cannot say.
 * <p>
 * Source: GitHub's answer on 2026-12-26 for one repository of a person and one
 * of an organization. "Configuring code review by GitHub Copilot" calls no
 * filter and the public search the defaults too.
 */
final class UntouchedCopilotCodeReview {

	static final String REVIEW_EFFORT = ActualCopilotCodeReview.INHERIT;
	static final Drifty.CopilotReviewSeverityFilter SEVERITY_FILTER = Drifty.CopilotReviewSeverityFilter.NO_FILTER;
	/** Custom instructions, MCP servers and the public search. */
	static final boolean TOGGLES = true;

	private UntouchedCopilotCodeReview() {
	}

}
