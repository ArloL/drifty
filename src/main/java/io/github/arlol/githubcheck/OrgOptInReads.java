package io.github.arlol.githubcheck;

import java.util.EnumSet;
import java.util.Set;

import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * {@link OptInReads} for an organization. The Actions policy has two lists
 * behind it, the self-hosted runners, the immutable releases and Copilot's
 * cloud agent one, each a request of its own. So is each thing the organization
 * uses GitHub's own code security configurations for, and what push protection
 * blocks.
 */
public record OrgOptInReads(
		boolean actionsPermissions,
		boolean selectedActions,
		boolean selectedRepositories,
		boolean forkPullRequestApproval,
		boolean actionsPolicies,
		boolean artifactAndLogRetention,
		boolean privateForkPullRequestWorkflows,
		boolean selfHostedRunners,
		boolean selfHostedRunnersRepositories,
		boolean aiScan,
		boolean immutableReleases,
		boolean immutableReleasesRepositories,
		boolean oidcSubjectClaim,
		boolean oidcCustomProperties,
		boolean actionsCacheRetention,
		boolean actionsCacheSize,
		boolean dependabotSecrets,
		boolean codespacesSecrets,
		boolean agentsSecrets,
		boolean agentsVariables,
		boolean dependabotRepositoryAccess,
		boolean organizationRoles,
		boolean pullRequestLimit,
		boolean issueTypes,
		boolean issueFields,
		boolean copilotReviewPolicy,
		boolean copilotReviewEffort,
		boolean copilotCloudAgent,
		boolean copilotCloudAgentRepositories,
		boolean copilotContentExclusion,
		boolean githubConfigurationDefaults,
		boolean githubConfigurationRepositories,
		boolean pushProtectionPatterns,
		boolean privateRegistries,
		boolean budgets,
		boolean largerRunners,
		boolean aiScanOfRepositories
) {

	public static final OrgOptInReads ALL = new OrgOptInReads(
			true,
			true,
			true,
			true,
			true,
			true,
			true,
			true,
			true,
			true,
			true,
			true,
			true,
			true,
			true,
			true,
			true,
			true,
			true,
			true,
			true,
			true,
			true,
			true,
			true,
			true,
			true,
			true,
			true,
			true,
			true,
			true,
			true,
			true,
			true,
			true,
			true
	);

	public static OrgOptInReads declaredBy(Drifty.Organization desired) {
		var actions = desired.actionsPermissions;
		var list = actions.selectedActions;
		boolean selectedActions = list != null
				&& (list.githubOwnedAllowed != null
						|| list.verifiedAllowed != null
						|| list.patternsAllowed != null);
		boolean selectedRepositories = actions.selectedRepositories != null;
		var forks = desired.privateForkPullRequestWorkflows;
		var runners = desired.selfHostedRunners;
		var agent = desired.copilotCloudAgent;
		var releases = desired.immutableReleases;
		var limit = desired.pullRequestLimit;
		return new OrgOptInReads(
				actions.enabledRepositories != null
						|| actions.allowedActions != null
						|| actions.shaPinningRequired != null || selectedActions
						|| selectedRepositories,
				selectedActions,
				selectedRepositories,
				desired.forkPullRequestApproval != null,
				desired.actionsPolicies != null,
				desired.artifactAndLogRetentionDays != null,
				forks.runWorkflows != null || forks.sendWriteTokens != null
						|| forks.sendSecretsAndVariables != null
						|| forks.requireApproval != null,
				runners.enabledRepositories != null
						|| runners.selectedRepositories != null,
				runners.selectedRepositories != null,
				desired.aiScan.pullRequests != null
						|| desired.aiScan.repositories != null,
				releases.enforcedRepositories != null
						|| releases.selectedRepositories != null,
				releases.selectedRepositories != null,
				desired.oidcSubjectClaim.includeClaimKeys != null
						|| desired.oidcSubjectClaim.useImmutableSubject != null,
				desired.oidcCustomProperties != null,
				desired.actionsCacheLimits.maxRetentionDays != null,
				desired.actionsCacheLimits.maxSizeGb != null,
				desired.dependabotSecrets != null,
				desired.codespacesSecrets != null,
				desired.agentsSecrets != null,
				desired.agentsVariables != null,
				desired.dependabotRepositoryAccess != null,
				desired.organizationRoles != null,
				limit.enabled != null || limit.maxOpenPullRequests != null
						|| limit.includeDrafts != null,
				desired.issueTypes != null,
				desired.issueFields != null,
				desired.copilotCodeReview.enabled != null,
				desired.copilotCodeReview.defaultReviewEffort != null,
				agent.enabledRepositories != null
						|| agent.selectedRepositories != null,
				agent.selectedRepositories != null,
				desired.copilotContentExclusion.rules != null,
				desired.githubCodeSecurityConfigurations.values()
						.stream()
						.anyMatch(it -> it.defaultForNewRepos != null),
				desired.githubCodeSecurityConfigurations.values()
						.stream()
						.anyMatch(it -> it.repositories != null),
				!desired.pushProtectionPatterns.provider.isEmpty()
						|| !desired.pushProtectionPatterns.custom.isEmpty(),
				desired.privateRegistries != null,
				desired.budgets != null,
				desired.largerRunners != null,
				desired.repositories.stream()
						.anyMatch(OrgOptInReads::wantsAiScan)
		);
	}

	/** The groups that send nothing but these reads. */
	public Set<Drifty.OrgGroupName> groups() {
		var groups = EnumSet.noneOf(Drifty.OrgGroupName.class);
		if (actionsPermissions) {
			groups.add(Drifty.OrgGroupName.ORG_ACTIONS_PERMISSIONS);
		}
		if (forkPullRequestApproval) {
			groups.add(Drifty.OrgGroupName.ORG_FORK_PULL_REQUEST_APPROVAL);
		}
		if (actionsPolicies) {
			groups.add(Drifty.OrgGroupName.ORG_ACTIONS_POLICIES);
		}
		if (artifactAndLogRetention) {
			groups.add(Drifty.OrgGroupName.ORG_ARTIFACT_AND_LOG_RETENTION);
		}
		if (privateForkPullRequestWorkflows) {
			groups.add(
					Drifty.OrgGroupName.ORG_PRIVATE_FORK_PULL_REQUEST_WORKFLOWS
			);
		}
		if (selfHostedRunners) {
			groups.add(Drifty.OrgGroupName.ORG_SELF_HOSTED_RUNNERS);
		}
		if (aiScan) {
			groups.add(Drifty.OrgGroupName.ORG_AI_SCAN);
		}
		if (immutableReleases) {
			groups.add(Drifty.OrgGroupName.ORG_IMMUTABLE_RELEASES);
		}
		if (oidcSubjectClaim) {
			groups.add(Drifty.OrgGroupName.ORG_OIDC_SUBJECT_CLAIM);
		}
		if (oidcCustomProperties) {
			groups.add(Drifty.OrgGroupName.ORG_OIDC_CUSTOM_PROPERTIES);
		}
		if (actionsCacheRetention || actionsCacheSize) {
			groups.add(Drifty.OrgGroupName.ORG_ACTIONS_CACHE_LIMITS);
		}
		if (dependabotSecrets) {
			groups.add(Drifty.OrgGroupName.ORG_DEPENDABOT_SECRETS);
		}
		if (codespacesSecrets) {
			groups.add(Drifty.OrgGroupName.ORG_CODESPACES_SECRETS);
		}
		if (agentsSecrets) {
			groups.add(Drifty.OrgGroupName.ORG_AGENTS_SECRETS);
		}
		if (agentsVariables) {
			groups.add(Drifty.OrgGroupName.ORG_AGENTS_VARIABLES);
		}
		if (dependabotRepositoryAccess) {
			groups.add(Drifty.OrgGroupName.ORG_DEPENDABOT_REPOSITORY_ACCESS);
		}
		if (organizationRoles) {
			groups.add(Drifty.OrgGroupName.ORG_ROLES);
		}
		if (pullRequestLimit) {
			groups.add(Drifty.OrgGroupName.ORG_PULL_REQUEST_LIMIT);
		}
		if (issueTypes) {
			groups.add(Drifty.OrgGroupName.ORG_ISSUE_TYPES);
		}
		if (issueFields) {
			groups.add(Drifty.OrgGroupName.ORG_ISSUE_FIELDS);
		}
		if (copilotReviewPolicy || copilotReviewEffort) {
			groups.add(Drifty.OrgGroupName.ORG_COPILOT_CODE_REVIEW);
		}
		if (copilotCloudAgent) {
			groups.add(Drifty.OrgGroupName.ORG_COPILOT_CLOUD_AGENT);
		}
		if (copilotContentExclusion) {
			groups.add(Drifty.OrgGroupName.ORG_COPILOT_CONTENT_EXCLUSION);
		}
		if (pushProtectionPatterns) {
			groups.add(Drifty.OrgGroupName.ORG_PUSH_PROTECTION_PATTERNS);
		}
		if (privateRegistries) {
			groups.add(Drifty.OrgGroupName.ORG_PRIVATE_REGISTRIES);
		}
		if (budgets) {
			groups.add(Drifty.OrgGroupName.ORG_BUDGETS);
		}
		if (largerRunners) {
			groups.add(Drifty.OrgGroupName.ORG_LARGER_RUNNERS);
		}
		return groups;
	}

	private static boolean wantsAiScan(Drifty.Repository repository) {
		var scan = repository.aiScan;
		return !repository.archived && (Boolean.TRUE.equals(scan.pullRequests)
				|| Boolean.TRUE.equals(scan.repository)
				|| Boolean.TRUE.equals(scan.scheduled));
	}

}
