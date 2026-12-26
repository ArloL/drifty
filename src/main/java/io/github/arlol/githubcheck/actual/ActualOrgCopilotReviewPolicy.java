package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

/**
 * Whether Copilot may review pull requests in an organization.
 *
 * @param configured what the organization set, null when nothing
 * @param effective  what applies, whoever decided it
 * @param editable   false also where GitHub does not say
 * @param managedBy  {@code enterprise} or {@code organization}
 */
public record ActualOrgCopilotReviewPolicy(
		@Nullable Boolean configured,
		@Nullable Boolean effective,
		boolean editable,
		@Nullable String managedBy
) {
}
