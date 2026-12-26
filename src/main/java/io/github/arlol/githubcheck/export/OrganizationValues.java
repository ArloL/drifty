package io.github.arlol.githubcheck.export;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.OrganizationState;
import io.github.arlol.githubcheck.actual.ActualAiScan;
import io.github.arlol.githubcheck.actual.ActualArtifactAndLogRetention;
import io.github.arlol.githubcheck.actual.ActualOrgActionsPermissions;
import io.github.arlol.githubcheck.actual.ActualPrivateForkPullRequestWorkflows;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.ForkPullRequestApproval;

/**
 * What an organization hands its repositories. GitHub answers a repository
 * without a value of its own with the organization's and does not say which of
 * the two it is, so an export leaves out what is equal. Null is one nobody
 * could read, and then the repository's is written.
 *
 * @param signoffRequired whether GitHub says that the organization requires the
 *                        commit sign-off of all its repositories
 */
public record OrganizationValues(
		boolean signoffRequired,
		@Nullable ActualOrgActionsPermissions permissions,
		ForkPullRequestApproval.@Nullable Policy forkPullRequestApproval,
		@Nullable ActualArtifactAndLogRetention artifactAndLogRetention,
		@Nullable ActualPrivateForkPullRequestWorkflows privateForkPullRequestWorkflows,
		@Nullable ActualAiScan aiScan
) {

	/** A personal account's repositories inherit nothing. */
	public static final OrganizationValues NONE = new OrganizationValues(
			false,
			null,
			null,
			null,
			null,
			null
	);

	public static OrganizationValues of(OrganizationState state) {
		var optIns = state.optIns();
		var settings = state.settings();
		return new OrganizationValues(
				settings != null && settings.webCommitSignoffRequired(),
				state.actionsPermissions(),
				value(optIns.forkPullRequestApproval()),
				value(optIns.artifactAndLogRetention()),
				value(optIns.privateForkPullRequestWorkflows()),
				value(optIns.aiScan())
		);
	}

	private static <T> @Nullable T value(@Nullable Reading<T> reading) {
		return reading == null ? null : reading.value();
	}

}
