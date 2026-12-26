package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

/**
 * The organization settings drifty manages, as they are on GitHub.
 * <p>
 * GitHub returns {@code null} for an unset description, blog, company, email,
 * location or twitter handle where the config says {@code ""}, and omits what
 * comes after {@code hasRepositoryProjects} for a token without owner rights.
 * That reads here as {@code ""} and {@code false}, which an export must not
 * write down: see {@link #showsMemberSettings}. Normalising both is
 * {@code ActualTypes}'s business, see
 * {@link io.github.arlol.githubcheck.ActualTypes#organization}; the comparison
 * sees the same vocabulary the config is written in.
 *
 * @param secretScanningPushProtectionCustomLink {@code ""} for none, null where
 *                                               GitHub does not show it
 * @param billingEmail                           null where GitHub does not show
 *                                               it
 */
public record ActualOrganization(
		String displayName,
		String description,
		String websiteUrl,
		String company,
		String email,
		String location,
		String twitterUsername,
		boolean hasOrganizationProjects,
		boolean hasRepositoryProjects,
		@Nullable String defaultRepositoryPermission,
		boolean membersCanCreateRepositories,
		boolean membersCanCreatePublicRepositories,
		boolean membersCanCreatePrivateRepositories,
		boolean membersCanCreateInternalRepositories,
		boolean membersCanCreatePages,
		boolean membersCanCreatePublicPages,
		boolean membersCanCreatePrivatePages,
		boolean membersCanForkPrivateRepositories,
		boolean webCommitSignoffRequired,
		boolean deployKeysEnabledForRepositories,
		@Nullable String secretScanningPushProtectionCustomLink,
		@Nullable String billingEmail,
		String defaultRepositoryBranch,
		boolean twoFactorRequirementEnabled,
		boolean membersCanDeleteRepositories,
		boolean membersCanChangeRepoVisibility,
		boolean membersCanInviteOutsideCollaborators,
		boolean membersCanDeleteIssues,
		boolean membersCanCreateTeams,
		boolean membersCanViewDependencyInsights,
		boolean readersCanCreateDiscussions,
		boolean displayCommenterFullNameSettingEnabled
) {

	/** Whether GitHub showed more than the profile and the projects. */
	public boolean showsMemberSettings() {
		return !"".equals(defaultRepositoryPermission);
	}

}
