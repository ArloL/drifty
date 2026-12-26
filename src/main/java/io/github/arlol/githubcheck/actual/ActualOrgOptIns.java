package io.github.arlol.githubcheck.actual;

import java.util.List;

import org.jspecify.annotations.Nullable;

import java.util.List;

import io.github.arlol.githubcheck.client.ForkPullRequestApproval;

/**
 * An organization's settings that are read only where the config declares them.
 * Null is one nobody asked for.
 */
public record ActualOrgOptIns(
		@Nullable Reading<ForkPullRequestApproval.Policy> forkPullRequestApproval,
		@Nullable Reading<ActualOrgActionsPolicies> actionsPolicies,
		@Nullable Reading<ActualArtifactAndLogRetention> artifactAndLogRetention,
		@Nullable Reading<ActualPrivateForkPullRequestWorkflows> privateForkPullRequestWorkflows,
		@Nullable Reading<ActualRepositorySelection> selfHostedRunners,
		@Nullable Reading<ActualAiScan> aiScan,
		@Nullable Reading<ActualOrgImmutableReleases> immutableReleases,
		@Nullable Reading<ActualOrgOidcSubjectClaim> oidcSubjectClaim,
		@Nullable Reading<ActualOidcCustomProperties> oidcCustomProperties,
		@Nullable Reading<Long> actionsCacheRetentionDays,
		@Nullable Reading<Long> actionsCacheSizeGb,
		@Nullable Reading<List<ActualOrgSecret>> dependabotSecrets,
		@Nullable Reading<List<ActualOrgSecret>> codespacesSecrets,
		@Nullable Reading<List<ActualOrgSecret>> agentsSecrets,
		@Nullable Reading<List<ActualOrgVariable>> agentsVariables,
		@Nullable Reading<ActualDependabotRepositoryAccess> dependabotRepositoryAccess,
		@Nullable Reading<List<ActualOrganizationRole>> organizationRoles,
		@Nullable Reading<ActualPullRequestLimit.Cap> pullRequestLimit,
		@Nullable Reading<List<ActualIssueType>> issueTypes,
		@Nullable Reading<List<ActualIssueField>> issueFields,
		@Nullable Reading<ActualOrgCopilotReviewPolicy> copilotReviewPolicy,
		@Nullable Reading<ActualOrgCopilotReviewEffort> copilotReviewEffort,
		@Nullable Reading<ActualRepositorySelection> copilotCloudAgent,
		@Nullable Reading<ActualCopilotContentExclusion> copilotContentExclusion,
		@Nullable Reading<List<ActualPrivateRegistry>> privateRegistries,
		@Nullable Reading<List<ActualBudget>> budgets,
		@Nullable Reading<List<ActualLargerRunner>> largerRunners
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
