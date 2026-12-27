package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

import org.jspecify.annotations.Nullable;

/**
 * The managed subset of {@code GET /orgs/{org}}. Every field is a nullable
 * wrapper: GitHub omits the policy flags entirely for a token without admin
 * rights, and {@code FAIL_ON_NULL_FOR_PRIMITIVES} is enabled on the client's
 * mapper, so a primitive here would throw on that response instead of reading
 * as unset.
 * <p>
 * Component order follows the spec's two tables, writable settings first,
 * matching {@code ActualOrganization} field for field.
 */
@GitHubEndpoint(
		response = "GET /orgs/{org}",
		unmanaged = {
				"advanced_security_enabled_for_new_repositories — a default applied to repositories created later; drifty reconciles each repository's own security settings, which is the state that actually holds",
				"dependabot_alerts_enabled_for_new_repositories — a default for new repositories, as above",
				"dependabot_security_updates_enabled_for_new_repositories — a default for new repositories, as above",
				"dependency_graph_enabled_for_new_repositories — a default for new repositories, as above",
				"secret_scanning_enabled_for_new_repositories — a default for new repositories, as above",
				"secret_scanning_push_protection_enabled_for_new_repositories — a default for new repositories, as above",
				"billing_email — billing is not configuration drifty reconciles",
				"members_allowed_repository_creation_type — deprecated by GitHub in favour of the members_can_create_* booleans, which OrgSettingsDriftGroup does compare",
				"plan.filled_seats — a plan's seats and limits are billing, not configuration; only its name says what a private repository can have",
				"plan.private_repos — a plan's limit, as above",
				"plan.seats — a plan's seats, as above",
				"plan.space — a plan's limit, as above" }
)
public record OrganizationResponse(
		@JsonProperty(required = true) String login,
		String name,
		String description,
		String blog,
		String company,
		String email,
		String location,
		String twitterUsername,
		Boolean hasOrganizationProjects,
		Boolean hasRepositoryProjects,
		String defaultRepositoryPermission,
		Boolean membersCanCreateRepositories,
		Boolean membersCanCreatePublicRepositories,
		Boolean membersCanCreatePrivateRepositories,
		Boolean membersCanCreateInternalRepositories,
		Boolean membersCanCreatePages,
		Boolean membersCanCreatePublicPages,
		Boolean membersCanCreatePrivatePages,
		Boolean membersCanForkPrivateRepositories,
		Boolean webCommitSignoffRequired,
		Boolean deployKeysEnabledForRepositories,
		@Nullable String secretScanningPushProtectionCustomLink,
		String defaultRepositoryBranch,
		Boolean twoFactorRequirementEnabled,
		Boolean membersCanDeleteRepositories,
		Boolean membersCanChangeRepoVisibility,
		Boolean membersCanInviteOutsideCollaborators,
		Boolean membersCanDeleteIssues,
		Boolean membersCanCreateTeams,
		Boolean membersCanViewDependencyInsights,
		Boolean readersCanCreateDiscussions,
		Boolean displayCommenterFullNameSettingEnabled,
		// Not a setting: present for an owner only, and read for whether the
		// organization's private repositories can have a wiki.
		@Nullable AccountPlan plan
) {
}
