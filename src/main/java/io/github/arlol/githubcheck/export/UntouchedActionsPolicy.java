package io.github.arlol.githubcheck.export;

import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * The Actions policy GitHub gives a repository nobody has configured, which an
 * export leaves out. The schema leaves these fields unset, so it cannot say.
 * <p>
 * Sources, as of 2026-12-25: GitHub's <a href=
 * "https://docs.github.com/en/repositories/managing-your-repositorys-settings-and-features/enabling-features-for-your-repository/managing-github-actions-settings-for-a-repository">
 * Managing GitHub Actions settings for a repository</a> states the approval
 * ("By default, all first-time contributors require approval") and the
 * retention ("retained for 90 days"). It describes limiting the actions,
 * requiring pinned ones and disabling Actions only as choices to make, without
 * naming a default; those three are the maintainer's decision in pull request
 * 325. The access level and the workflows of a private repository's forks are
 * what GitHub answered that day for one nobody had configured. An organization
 * can hand its repositories other values, and then those take the place of
 * these ({@link OrganizationValues}). The page also states the caches' values
 * ("The default is 7 days", "The default is 10 GB").
 * <p>
 * An organization's settings are held against the same values, which a new one
 * on the Free plan answered with on 2026-12-26.
 */
final class UntouchedActionsPolicy {

	static final boolean ENABLED = true;
	/** An organization's {@code ENABLED}. */
	static final Drifty.ActionsEnabledRepositories ENABLED_REPOSITORIES = Drifty.ActionsEnabledRepositories.ALL;
	static final Drifty.ActionsEnabledRepositories SELF_HOSTED_RUNNERS = Drifty.ActionsEnabledRepositories.ALL;
	static final Drifty.ActionsEnabledRepositories IMMUTABLE_RELEASES = Drifty.ActionsEnabledRepositories.NONE;
	static final Drifty.AllowedActions ALLOWED_ACTIONS = Drifty.AllowedActions.ALL;
	static final boolean SHA_PINNING_REQUIRED = false;
	static final Drifty.ForkPullRequestApproval FORK_PULL_REQUEST_APPROVAL = Drifty.ForkPullRequestApproval.FIRST_TIME_CONTRIBUTORS;
	static final long ARTIFACT_AND_LOG_RETENTION_DAYS = 90;
	static final Drifty.ActionsAccessLevel ACTIONS_ACCESS_LEVEL = Drifty.ActionsAccessLevel.NONE;
	/** Each of the four fields of {@code PrivateForkPullRequestWorkflows}. */
	static final boolean PRIVATE_FORK_PULL_REQUEST_WORKFLOWS = false;

	static final long CACHE_RETENTION_DAYS = 7;
	static final long CACHE_MAX_SIZE_GB = 10;

	private UntouchedActionsPolicy() {
	}

}
