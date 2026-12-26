package io.github.arlol.githubcheck.drift;

import java.util.Objects;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.PklTypes;
import io.github.arlol.githubcheck.actual.ActualOrganization;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.OrganizationUpdateRequest;
import io.github.arlol.githubcheck.drift.SettingTable.Setting;
import io.github.arlol.githubcheck.pkl.Drifty;

public class OrgSettingsDriftGroup extends DriftGroup<Drifty.OrgGroupName> {

	/**
	 * Why nine of these settings are compared but never written. GitHub returns
	 * them on {@code GET /orgs/{org}} and accepts none of them on the PATCH, so
	 * reporting is all drifty can do; kept as the unfixed reason so a
	 * {@code --fix} run says the setting is still drifted instead of claiming a
	 * change it never attempted.
	 */
	private static final String NOT_WRITABLE = "cannot be changed through the API: PATCH /orgs/{org} does not accept this setting";

	private static final String HIDDEN = "GitHub shows it only to an owner of the organization, whose classic token needs the scope admin:org";

	private final Drifty.Organization desired;
	private final @Nullable ActualOrganization actual;
	private final GitHubClient client;
	private final String org;
	private final Consumer<ActualOrganization> written;

	public OrgSettingsDriftGroup(
			Drifty.Organization desired,
			@Nullable ActualOrganization actual,
			GitHubClient client,
			String org
	) {
		this(desired, actual, client, org, _ -> {
		});
	}

	/** @param written gets what GitHub has after each write */
	public OrgSettingsDriftGroup(
			Drifty.Organization desired,
			@Nullable ActualOrganization actual,
			GitHubClient client,
			String org,
			Consumer<ActualOrganization> written
	) {
		this.desired = desired;
		this.actual = actual;
		this.client = client;
		this.org = org;
		this.written = written;
	}

	/**
	 * The section this group compares. Null only for a group the config does
	 * not manage, whose read was therefore never sent — and an unmanaged group
	 * is filtered out before {@code detectDrift} runs, in
	 * {@code OrganizationChecker.createDriftGroups}. Saying so here turns a
	 * would-be NullPointerException into a named invariant.
	 */
	private ActualOrganization present() {
		return Objects.requireNonNull(actual);
	}

	@Override
	public Drifty.OrgGroupName name() {
		return Drifty.OrgGroupName.ORG_SETTINGS;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		return new SettingTable<>(
				OrganizationUpdateRequest::builder,
				this::send,
				present(),
				settings()
		).detect();
	}

	private ActualOrganization send(OrganizationUpdateRequest.Builder builder) {
		var request = builder.build();
		var after = ActualTypes
				.organization(client.updateOrganization(org, request));
		written.accept(after);
		repositories().confirm(request, present(), after);
		pages().confirm(request, present(), after);
		return after;
	}

	private List<Setting<OrganizationUpdateRequest.Builder, ActualOrganization>> settings() {
		// What GitHub lets every member do is compared only where declared: its
		// default would give back a right somebody has taken away, or report
		// that where drifty cannot write it.
		var settings = new ArrayList<Setting<OrganizationUpdateRequest.Builder, ActualOrganization>>();
		settings.add(
				Setting.of(
						"name",
						desired.displayName,
						ActualOrganization::displayName,
						b -> b.name(desired.displayName)
				)
		);
		settings.add(
				Setting.of(
						"description",
						desired.description,
						ActualOrganization::description,
						b -> b.description(desired.description)
				)
		);
		settings.add(
				Setting.of(
						"blog",
						desired.websiteUrl,
						ActualOrganization::websiteUrl,
						b -> b.blog(desired.websiteUrl)
				)
		);
		settings.add(
				Setting.of(
						"company",
						desired.company,
						ActualOrganization::company,
						b -> b.company(desired.company)
				)
		);
		settings.add(
				Setting.of(
						"email",
						desired.email,
						ActualOrganization::email,
						b -> b.email(desired.email)
				)
		);
		settings.add(
				Setting.of(
						"location",
						desired.location,
						ActualOrganization::location,
						b -> b.location(desired.location)
				)
		);
		settings.add(
				Setting.of(
						"twitter_username",
						desired.twitterUsername,
						ActualOrganization::twitterUsername,
						b -> b.twitterUsername(desired.twitterUsername)
				)
		);
		settings.add(
				Setting.of(
						"has_organization_projects",
						desired.hasOrganizationProjects,
						ActualOrganization::hasOrganizationProjects,
						b -> b.hasOrganizationProjects(
								desired.hasOrganizationProjects
						)
				)
		);
		settings.add(
				Setting.of(
						"has_repository_projects",
						desired.hasRepositoryProjects,
						ActualOrganization::hasRepositoryProjects,
						b -> b.hasRepositoryProjects(
								desired.hasRepositoryProjects
						)
				)
		);
		Drifty.RepositoryPermission permission = desired.defaultRepositoryPermission;
		if (permission != null) {
			settings.add(
					Setting.of(
							"default_repository_permission",
							PklTypes.repositoryPermission(permission),
							ActualOrganization::defaultRepositoryPermission,
							b -> b.defaultRepositoryPermission(
									PklTypes.repositoryPermission(permission)
							)
					)
			);
		}
		settings.addAll(repositories().rows(present()));
		settings.addAll(pages().rows(present()));
		settings.add(
				Setting.of(
						"members_can_fork_private_repositories",
						desired.membersCanForkPrivateRepositories,
						ActualOrganization::membersCanForkPrivateRepositories,
						b -> b.membersCanForkPrivateRepositories(
								desired.membersCanForkPrivateRepositories
						)
				)
		);
		settings.add(
				Setting.of(
						"web_commit_signoff_required",
						desired.webCommitSignoffRequired,
						ActualOrganization::webCommitSignoffRequired,
						b -> b.webCommitSignoffRequired(
								desired.webCommitSignoffRequired
						)
				)
		);
		settings.add(
				Setting.of(
						"deploy_keys_enabled_for_repositories",
						desired.deployKeysEnabledForRepositories,
						ActualOrganization::deployKeysEnabledForRepositories,
						b -> b.deployKeysEnabledForRepositories(
								desired.deployKeysEnabledForRepositories
						)
				)
		);
		Boolean membersCanCreateTeams = desired.membersCanCreateTeams;
		if (membersCanCreateTeams != null) {
			settings.add(
					Setting.of(
							"members_can_create_teams",
							membersCanCreateTeams,
							ActualOrganization::membersCanCreateTeams,
							b -> b.membersCanCreateTeams(membersCanCreateTeams)
					)
			);
		}
		String link = desired.secretScanningPushProtectionCustomLink;
		if (link != null) {
			settings.add(
					shownToOwners(
							"secret_scanning_push_protection_custom_link",
							link,
							ActualOrganization::secretScanningPushProtectionCustomLink,
							b -> b.secretScanningPushProtectionCustomLink(link)
					)
			);
		}
		String billingEmail = desired.billingEmail;
		if (billingEmail != null) {
			settings.add(
					shownToOwners(
							"billing_email",
							billingEmail,
							ActualOrganization::billingEmail,
							b -> b.billingEmail(billingEmail)
					)
			);
		}
		settings.add(
				Setting.checkOnly(
						"default_repository_branch",
						desired.defaultRepositoryBranch,
						ActualOrganization::defaultRepositoryBranch,
						NOT_WRITABLE
				)
		);
		Boolean twoFactorRequirementEnabled = desired.twoFactorRequirementEnabled;
		if (twoFactorRequirementEnabled != null) {
			settings.add(
					Setting.checkOnly(
							"two_factor_requirement_enabled",
							twoFactorRequirementEnabled,
							ActualOrganization::twoFactorRequirementEnabled,
							NOT_WRITABLE
					)
			);
		}
		Boolean membersCanDeleteRepositories = desired.membersCanDeleteRepositories;
		if (membersCanDeleteRepositories != null) {
			settings.add(
					Setting.checkOnly(
							"members_can_delete_repositories",
							membersCanDeleteRepositories,
							ActualOrganization::membersCanDeleteRepositories,
							NOT_WRITABLE
					)
			);
		}
		Boolean membersCanChangeRepoVisibility = desired.membersCanChangeRepoVisibility;
		if (membersCanChangeRepoVisibility != null) {
			settings.add(
					Setting.checkOnly(
							"members_can_change_repo_visibility",
							membersCanChangeRepoVisibility,
							ActualOrganization::membersCanChangeRepoVisibility,
							NOT_WRITABLE
					)
			);
		}
		Boolean membersCanInviteOutsideCollaborators = desired.membersCanInviteOutsideCollaborators;
		if (membersCanInviteOutsideCollaborators != null) {
			settings.add(
					Setting.checkOnly(
							"members_can_invite_outside_collaborators",
							membersCanInviteOutsideCollaborators,
							ActualOrganization::membersCanInviteOutsideCollaborators,
							NOT_WRITABLE
					)
			);
		}
		settings.add(
				Setting.checkOnly(
						"members_can_delete_issues",
						desired.membersCanDeleteIssues,
						ActualOrganization::membersCanDeleteIssues,
						NOT_WRITABLE
				)
		);
		Boolean membersCanViewDependencyInsights = desired.membersCanViewDependencyInsights;
		if (membersCanViewDependencyInsights != null) {
			settings.add(
					Setting.checkOnly(
							"members_can_view_dependency_insights",
							membersCanViewDependencyInsights,
							ActualOrganization::membersCanViewDependencyInsights,
							NOT_WRITABLE
					)
			);
		}
		Boolean readersCanCreateDiscussions = desired.readersCanCreateDiscussions;
		if (readersCanCreateDiscussions != null) {
			settings.add(
					Setting.checkOnly(
							"readers_can_create_discussions",
							readersCanCreateDiscussions,
							ActualOrganization::readersCanCreateDiscussions,
							NOT_WRITABLE
					)
			);
		}
		settings.add(
				Setting.checkOnly(
						"display_commenter_full_name_setting_enabled",
						desired.displayCommenterFullNameSettingEnabled,
						ActualOrganization::displayCommenterFullNameSettingEnabled,
						NOT_WRITABLE
				)
		);
		return settings;
	}

	/** What GitHub does not show is neither right nor missing. */
	private Setting<OrganizationUpdateRequest.Builder, ActualOrganization> shownToOwners(
			String path,
			String wanted,
			Function<ActualOrganization, @Nullable Object> actual,
			Consumer<OrganizationUpdateRequest.Builder> write
	) {
		return actual.apply(present()) == null
				? Setting.unavailable(path, wanted, actual, HIDDEN)
				: Setting.of(path, wanted, actual, write);
	}

	private MemberRight repositories() {
		return new MemberRight(
				new MemberRight.Switch(
						"members_can_create_repositories",
						desired.membersCanCreateRepositories,
						ActualOrganization::membersCanCreateRepositories,
						OrganizationUpdateRequest.Builder::membersCanCreateRepositories,
						true
				),
				// Public repositories switch the right on by themselves.
				null,
				OrganizationUpdateRequest::membersCanCreateRepositories,
				List.of(
						new MemberRight.Switch(
								"members_can_create_public_repositories",
								desired.membersCanCreatePublicRepositories,
								ActualOrganization::membersCanCreatePublicRepositories,
								(b, on) -> {
									b.membersCanCreatePublicRepositories(on);
									// Off is a 422 while private is on.
									if (!on && Boolean.FALSE.equals(
											desired.membersCanCreatePrivateRepositories
									)) {
										b.membersCanCreatePrivateRepositories(
												false
										);
									}
								},
								true
						),
						new MemberRight.Switch(
								"members_can_create_private_repositories",
								desired.membersCanCreatePrivateRepositories,
								ActualOrganization::membersCanCreatePrivateRepositories,
								OrganizationUpdateRequest.Builder::membersCanCreatePrivateRepositories,
								true
						),
						// Outside Enterprise `true` is a 422; `false` was not
						// tried.
						new MemberRight.Switch(
								"members_can_create_internal_repositories",
								desired.membersCanCreateInternalRepositories,
								ActualOrganization::membersCanCreateInternalRepositories,
								OrganizationUpdateRequest.Builder::membersCanCreateInternalRepositories,
								false
						)
				)
		);
	}

	private MemberRight pages() {
		return new MemberRight(
				new MemberRight.Switch(
						"members_can_create_pages",
						desired.membersCanCreatePages,
						ActualOrganization::membersCanCreatePages,
						OrganizationUpdateRequest.Builder::membersCanCreatePages,
						true
				),
				"membersCanCreatePages",
				OrganizationUpdateRequest::membersCanCreatePages,
				List.of(
						new MemberRight.Switch(
								"members_can_create_public_pages",
								desired.membersCanCreatePublicPages,
								ActualOrganization::membersCanCreatePublicPages,
								OrganizationUpdateRequest.Builder::membersCanCreatePublicPages,
								true
						),
						new MemberRight.Switch(
								"members_can_create_private_pages",
								desired.membersCanCreatePrivatePages,
								ActualOrganization::membersCanCreatePrivatePages,
								OrganizationUpdateRequest.Builder::membersCanCreatePrivatePages,
								true
						)
				)
		);
	}

}
