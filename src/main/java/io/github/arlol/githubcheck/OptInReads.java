package io.github.arlol.githubcheck;

import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Which settings to read of those that are compared only when declared.
 * <p>
 * Beside {@code ManagedGroups} rather than inside it: a check reports the
 * groups the config leaves unmanaged, and leaving a field unset is not that. An
 * export reads {@link #ALL}, since the file it writes is where somebody
 * declares from.
 *
 * @param selectedActions the allow-list, which is a request of its own behind
 *                        the one for {@code actionsPermissions}
 */
record OptInReads(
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
		boolean pullRequestBypassUsers
) {

	static final OptInReads ALL = new OptInReads(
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

	static OptInReads declaredBy(Drifty.Repository desired) {
		var actions = desired.actionsPermissions;
		var list = actions.selectedActions;
		boolean selectedActions = list != null
				&& (list.githubOwnedAllowed != null
						|| list.verifiedAllowed != null
						|| list.patternsAllowed != null);
		var forks = desired.privateForkPullRequestWorkflows;
		var oidc = desired.oidcSubjectClaim;
		var limit = desired.pullRequestLimit;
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
				limit.bypassUsers != null
		);
	}

}
