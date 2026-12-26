package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * How thoroughly Copilot reviews in repositories without an effort of their
 * own.
 *
 * @param configured {@link ActualCopilotCodeReview#INHERIT} when the
 *                   organization has none, or one GitHub no longer offers it
 * @param effective  what applies, whoever decided it
 * @param available  what GitHub would accept beside
 *                   {@link ActualCopilotCodeReview#INHERIT}
 * @param editable   false also where GitHub does not say
 * @param managedBy  {@code enterprise} or {@code organization}
 */
public record ActualOrgCopilotReviewEffort(
		String configured,
		@Nullable String effective,
		List<String> available,
		boolean editable,
		@Nullable String managedBy
) {

	public ActualOrgCopilotReviewEffort {
		available = List.copyOf(available);
	}

	public boolean offers(String effort) {
		return ActualCopilotCodeReview.INHERIT.equals(effort)
				|| available.contains(effort);
	}

}
