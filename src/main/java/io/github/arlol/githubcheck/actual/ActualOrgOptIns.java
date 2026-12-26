package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.client.ForkPullRequestApproval;

/**
 * An organization's settings that are read only where the config declares them.
 * Null is one nobody asked for.
 */
public record ActualOrgOptIns(
		@Nullable Reading<ForkPullRequestApproval.Policy> forkPullRequestApproval,
		@Nullable Reading<ActualArtifactAndLogRetention> artifactAndLogRetention,
		@Nullable Reading<ActualPrivateForkPullRequestWorkflows> privateForkPullRequestWorkflows,
		@Nullable Reading<ActualRepositorySelection> selfHostedRunners,
		@Nullable Reading<ActualAiScan> aiScan,
		@Nullable Reading<ActualOrgImmutableReleases> immutableReleases,
		@Nullable Reading<ActualOrgOidcSubjectClaim> oidcSubjectClaim,
		@Nullable Reading<ActualOidcCustomProperties> oidcCustomProperties,
		@Nullable Reading<Long> actionsCacheRetentionDays,
		@Nullable Reading<Long> actionsCacheSizeGb,
		@Nullable Reading<ActualOrgCopilotReviewPolicy> copilotReviewPolicy,
		@Nullable Reading<ActualOrgCopilotReviewEffort> copilotReviewEffort,
		@Nullable Reading<ActualRepositorySelection> copilotCloudAgent,
		@Nullable Reading<ActualCopilotContentExclusion> copilotContentExclusion
) {

	public static final ActualOrgOptIns NONE = new ActualOrgOptIns(
			null,
			null,
			null,
			null,
			null,
			null,
			null,
			null,
			null,
			null,
			null,
			null,
			null,
			null
	);

}
