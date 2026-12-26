package io.github.arlol.githubcheck;

import java.util.EnumSet;
import java.util.Set;

import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Which settings to read of those that are compared only when declared.
 * <p>
 * Beside {@code ManagedGroups} rather than inside it: a check reports the
 * groups the config leaves unmanaged, and leaving a field unset is not that. An
 * export reads {@link #ALL}, since the file it writes is where somebody
 * declares from.
 *
 * @param selectedActions         the allow-list, which is a request of its own
 *                                behind the one for {@code actionsPermissions}
 * @param collaboratorCustomRoles whether to read the collaborators where GitHub
 *                                names a custom role
 * @param teamCustomRoles         the teams to ask GitHub for by themselves,
 *                                whose answer names a custom role. An export
 *                                knows of none and takes the teams' listing
 * @param vulnerabilityAlerts     the alerts, which share a request with three
 *                                groups that are always compared
 * @param automatedSecurityFixes  a request only where the repository's details
 *                                leave the switch out
 */
public record OptInReads(
		boolean actionsPermissions,
		boolean selectedActions,
		boolean forkPullRequestApproval,
		boolean artifactAndLogRetention,
		boolean actionsAccessLevel,
		boolean privateForkPullRequestWorkflows,
		boolean autolinks,
		boolean labels,
		boolean oidcSubjectClaim,
		boolean actionsCacheRetention,
		boolean actionsCacheSize,
		boolean pullRequestCap,
		boolean pullRequestBypassUsers,
		boolean deployKeys,
		boolean codespacesSecrets,
		boolean agentsSecrets,
		boolean agentsVariables,
		boolean dependabotRunner,
		boolean copilotCodeReview,
		boolean codeQuality,
		boolean issueCreationPolicy,
		boolean sponsorships,
		boolean vulnerabilityAlerts,
		boolean automatedSecurityFixes,
		boolean immutableReleases,
		boolean privateVulnerabilityReporting,
		boolean codeScanningDefaultSetup,
		boolean actionsPolicies,
		boolean collaboratorCustomRoles,
		Set<String> teamCustomRoles,
		boolean aiScan
) {

	public OptInReads {
		teamCustomRoles = Set.copyOf(teamCustomRoles);
	}

	public static final OptInReads ALL = new OptInReads(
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
			Set.of(),
			true
	);

	public static OptInReads declaredBy(Drifty.Repository desired) {
		var actions = desired.actionsPermissions;
		var list = actions.selectedActions;
		boolean selectedActions = list != null
				&& (list.githubOwnedAllowed != null
						|| list.verifiedAllowed != null
						|| list.patternsAllowed != null);
		var forks = desired.privateForkPullRequestWorkflows;
		var oidc = desired.oidcSubjectClaim;
		var limit = desired.pullRequestLimit;
		var review = desired.copilotCodeReview;
		var quality = desired.codeQuality;
		var scan = desired.aiScan;
		// A runner's label needs its type.
		var scanning = desired.codeScanningDefaultSetupOptions;
		return new OptInReads(
				actions.enabled != null || actions.allowedActions != null
						|| actions.shaPinningRequired != null
						|| selectedActions,
				selectedActions,
				desired.forkPullRequestApproval != null,
				desired.artifactAndLogRetentionDays != null,
				desired.actionsAccessLevel != null,
				forks.runWorkflows != null || forks.sendWriteTokens != null
						|| forks.sendSecretsAndVariables != null
						|| forks.requireApproval != null,
				desired.autolinks != null,
				// Only the labels it names are compared, so none need none.
				desired.labels != null && !desired.labels.isEmpty(),
				oidc.useDefault != null || oidc.includeClaimKeys != null
						|| oidc.useImmutableSubject != null,
				desired.actionsCache.retentionDays != null,
				desired.actionsCache.maxSizeGb != null,
				limit.enabled != null || limit.maxOpenPullRequests != null
						|| limit.includeDrafts != null,
				limit.bypassUsers != null,
				desired.deployKeys != null,
				desired.codespacesSecrets != null,
				desired.agentsSecrets != null,
				desired.agentsVariables != null,
				desired.dependabotRunner != null,
				review.reviewEffort != null || review.severityFilter != null
						|| review.customInstructions != null
						|| review.mcp != null
						|| review.publicRepositorySearch != null,
				quality.enabled != null || quality.runnerType != null
						|| quality.runnerLabel != null
						|| quality.aiFindings != null,
				desired.issueCreationPolicy != null,
				desired.hasSponsorships != null,
				desired.vulnerabilityAlerts != null,
				desired.automatedSecurityFixes != null,
				desired.immutableReleases != null,
				desired.privateVulnerabilityReporting != null,
				desired.codeScanningDefaultSetup != null
						|| scanning.querySuite != null
						|| scanning.threatModel != null
						|| scanning.runnerType != null,
				desired.actionsPolicies != null,
				!desired.collaboratorCustomRoles.isEmpty(),
				desired.teamCustomRoles.keySet(),
				scan.pullRequests != null || scan.repository != null
						|| scan.scheduled != null
		);
	}

	/**
	 * The groups that send at least one of these reads. {@code code_security},
	 * {@code advanced_security} and the switches of secret scanning are
	 * compared only when declared too, but have no read that could fail by
	 * itself: the repository's own details carry them.
	 */
	public Set<Drifty.GroupName> groups() {
		var groups = EnumSet.noneOf(Drifty.GroupName.class);
		if (actionsPermissions || selectedActions) {
			groups.add(Drifty.GroupName.ACTIONS_PERMISSIONS);
		}
		if (forkPullRequestApproval) {
			groups.add(Drifty.GroupName.FORK_PULL_REQUEST_APPROVAL);
		}
		if (artifactAndLogRetention) {
			groups.add(Drifty.GroupName.ARTIFACT_AND_LOG_RETENTION);
		}
		if (actionsAccessLevel) {
			groups.add(Drifty.GroupName.ACTIONS_ACCESS_LEVEL);
		}
		if (privateForkPullRequestWorkflows) {
			groups.add(Drifty.GroupName.PRIVATE_FORK_PULL_REQUEST_WORKFLOWS);
		}
		if (autolinks) {
			groups.add(Drifty.GroupName.AUTOLINKS);
		}
		if (labels) {
			groups.add(Drifty.GroupName.LABELS);
		}
		if (oidcSubjectClaim) {
			groups.add(Drifty.GroupName.OIDC_SUBJECT_CLAIM);
		}
		if (actionsCacheRetention || actionsCacheSize) {
			groups.add(Drifty.GroupName.ACTIONS_CACHE);
		}
		if (pullRequestCap || pullRequestBypassUsers) {
			groups.add(Drifty.GroupName.PULL_REQUEST_LIMIT);
		}
		if (deployKeys) {
			groups.add(Drifty.GroupName.DEPLOY_KEYS);
		}
		if (codespacesSecrets) {
			groups.add(Drifty.GroupName.CODESPACES_SECRETS);
		}
		if (agentsSecrets) {
			groups.add(Drifty.GroupName.AGENTS_SECRETS);
		}
		if (agentsVariables) {
			groups.add(Drifty.GroupName.AGENTS_VARIABLES);
		}
		if (dependabotRunner) {
			groups.add(Drifty.GroupName.DEPENDABOT_RUNNER);
		}
		if (copilotCodeReview) {
			groups.add(Drifty.GroupName.COPILOT_CODE_REVIEW);
		}
		if (codeQuality) {
			groups.add(Drifty.GroupName.CODE_QUALITY);
		}
		if (issueCreationPolicy) {
			groups.add(Drifty.GroupName.ISSUE_CREATION_POLICY);
		}
		if (sponsorships) {
			groups.add(Drifty.GroupName.SPONSORSHIPS);
		}
		if (vulnerabilityAlerts) {
			groups.add(Drifty.GroupName.VULNERABILITY_ALERTS);
		}
		if (automatedSecurityFixes) {
			groups.add(Drifty.GroupName.AUTOMATED_SECURITY_FIXES);
		}
		if (immutableReleases) {
			groups.add(Drifty.GroupName.IMMUTABLE_RELEASES);
		}
		if (privateVulnerabilityReporting) {
			groups.add(Drifty.GroupName.PRIVATE_VULNERABILITY_REPORTING);
		}
		if (codeScanningDefaultSetup) {
			groups.add(Drifty.GroupName.CODE_SCANNING_DEFAULT_SETUP);
		}
		if (actionsPolicies) {
			groups.add(Drifty.GroupName.ACTIONS_POLICIES);
		}
		if (aiScan) {
			groups.add(Drifty.GroupName.AI_SCAN);
		}
		return groups;
	}

}
