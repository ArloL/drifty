package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Function;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.PklTypes;
import io.github.arlol.githubcheck.actual.ActualRepository;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.MergeCommitMessage;
import io.github.arlol.githubcheck.client.MergeCommitTitle;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.RepositoryUpdateRequest;
import io.github.arlol.githubcheck.client.RepositoryVisibility;
import io.github.arlol.githubcheck.client.SquashMergeCommitMessage;
import io.github.arlol.githubcheck.client.SquashMergeCommitTitle;
import io.github.arlol.githubcheck.drift.SettingTable.Setting;
import io.github.arlol.githubcheck.pkl.Drifty;

public class RepoSettingsDriftGroup extends DriftGroup<Drifty.GroupName> {

	/**
	 * Why {@code visibility} is compared but never written. Kept as the unfixed
	 * reason so a {@code --fix} run says the setting is still drifted instead
	 * of reporting a change it never attempted.
	 */
	private static final String VISIBILITY_CHECK_ONLY = "visibility is check-only: public to private breaks forks, private to public exposes code";

	private static final String CANNOT_FORBID_FORKS = "GitHub lets only an organization forbid forks, and only of a private or internal repository";

	/** By GitHub's description of {@code GET /repos/{owner}/{repo}}. */
	public static final String MERGE_SETTINGS_WITHHELD = "GitHub shows the merge settings only to a token that may write the repository's contents";

	private static final String ALLOW_SQUASH_MERGE = "allowSquashMerge";

	private static final String ALLOW_MERGE_COMMIT = "allowMergeCommit";

	private final Drifty.Repository desired;
	private final ActualRepository actual;
	private final @Nullable String paidUnavailable;
	private final boolean signoffRequired;
	private final GitHubClient client;
	private final String org;
	private final String name;

	public RepoSettingsDriftGroup(
			Drifty.Repository desired,
			ActualRepository actual,
			GitHubClient client,
			RepoRef ref
	) {
		this(desired, actual, null, false, client, ref);
	}

	/**
	 * @param paidUnavailable why GitHub offers this repository neither a wiki
	 *                        nor auto-merge, or {@code null} when it does or
	 *                        nobody could say: a private repository needs a
	 *                        paid plan for either
	 * @param signoffRequired whether the organization requires the commit
	 *                        sign-off, so that the repository cannot be without
	 */
	public RepoSettingsDriftGroup(
			Drifty.Repository desired,
			ActualRepository actual,
			@Nullable String paidUnavailable,
			boolean signoffRequired,
			GitHubClient client,
			RepoRef ref
	) {
		this.desired = desired;
		this.actual = actual;
		this.paidUnavailable = paidUnavailable;
		this.signoffRequired = signoffRequired;
		this.client = client;
		this.org = ref.owner();
		this.name = ref.name();
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.REPO_SETTINGS;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		return new SettingTable<>(
				RepositoryUpdateRequest::builder,
				builder -> ActualTypes.repository(
						client.updateRepository(org, name, builder.build())
				),
				actual,
				settings()
		).detect();
	}

	private List<Setting<RepositoryUpdateRequest.Builder, ActualRepository>> settings() {
		var settings = new ArrayList<Setting<RepositoryUpdateRequest.Builder, ActualRepository>>();
		settings.add(
				Setting.of(
						"description",
						desired.description,
						ActualRepository::description,
						b -> b.description(desired.description)
				)
		);
		settings.add(
				Setting.of(
						"homepage_url",
						desired.homepageUrl,
						ActualRepository::homepage,
						b -> b.homepage(desired.homepageUrl)
				)
		);
		settings.add(
				Setting.checkOnly(
						"visibility",
						PklTypes.visibility(desired.visibility),
						ActualRepository::visibility,
						VISIBILITY_CHECK_ONLY
				)
		);
		settings.add(
				Setting.of(
						"default_branch",
						desired.defaultBranch,
						ActualRepository::defaultBranch,
						b -> b.defaultBranch(desired.defaultBranch)
				)
		);
		settings.add(
				Setting.of(
						"has_issues",
						desired.hasIssues,
						ActualRepository::hasIssues,
						b -> b.hasIssues(desired.hasIssues)
				)
		);
		settings.add(
				Setting.of(
						"has_projects",
						desired.hasProjects,
						ActualRepository::hasProjects,
						b -> b.hasProjects(desired.hasProjects)
				)
		);
		settings.add(
				paidUnavailable != null
						? Setting.unavailable(
								"has_wiki",
								desired.hasWiki,
								ActualRepository::hasWiki,
								paidUnavailable
						)
						: Setting.of(
								"has_wiki",
								desired.hasWiki,
								ActualRepository::hasWiki,
								b -> b.hasWiki(desired.hasWiki)
						)
		);
		settings.add(
				Setting.of(
						"has_discussions",
						desired.hasDiscussions,
						ActualRepository::hasDiscussions,
						b -> b.hasDiscussions(desired.hasDiscussions)
				)
		);
		// GitHub's spec makes both fields optional. A missing one is unknown
		// rather than false, so there is nothing to compare.
		if (actual.hasPullRequests() != null) {
			settings.add(
					Setting.of(
							"has_pull_requests",
							desired.hasPullRequests,
							ActualRepository::hasPullRequests,
							b -> b.hasPullRequests(desired.hasPullRequests)
					)
			);
		}
		// This and allow_forking only where declared: GitHub's default would
		// open
		// up what somebody has closed.
		Drifty.PullRequestCreationPolicy creationPolicy = desired.pullRequestCreationPolicy;
		if (creationPolicy != null
				&& actual.pullRequestCreationPolicy() != null) {
			settings.add(
					Setting.of(
							"pull_request_creation_policy",
							creationPolicy.toString(),
							ActualRepository::pullRequestCreationPolicy,
							b -> b.pullRequestCreationPolicy(
									PklTypes.pullRequestCreationPolicy(
											creationPolicy
									)
							)
					)
			);
		}
		settings.add(
				Setting.of(
						"is_template",
						desired.isTemplate,
						ActualRepository::isTemplate,
						b -> b.isTemplate(desired.isTemplate)
				)
		);
		// A false may be a config that says nothing about it.
		if (desired.webCommitSignoffRequired || !signoffRequired) {
			settings.add(
					Setting.of(
							"web_commit_signoff_required",
							desired.webCommitSignoffRequired,
							ActualRepository::webCommitSignoffRequired,
							b -> b.webCommitSignoffRequired(
									desired.webCommitSignoffRequired
							)
					)
			);
		}
		settings.addAll(mergeSettings());
		Boolean allowForking = desired.allowForking;
		if (allowForking != null) {
			boolean canForbid = actual.organizationOwned()
					&& actual.visibility() != RepositoryVisibility.PUBLIC;
			if (!allowForking && !canForbid) {
				settings.add(
						Setting.unavailable(
								"allow_forking",
								false,
								ActualRepository::allowForking,
								CANNOT_FORBID_FORKS
						)
				);
			} else if (actual.organizationOwned()) {
				settings.add(
						Setting.of(
								"allow_forking",
								allowForking,
								ActualRepository::allowForking,
								b -> b.allowForking(allowForking)
						)
				);
			}
		}
		return settings;
	}

	/**
	 * One GitHub left out is neither compared nor written: what is there is not
	 * known. All of them are reported in one row, with what the config wants.
	 */
	private List<Setting<RepositoryUpdateRequest.Builder, ActualRepository>> mergeSettings() {
		var merge = new ArrayList<Setting<RepositoryUpdateRequest.Builder, ActualRepository>>();
		merge.add(
				Setting.of(
						"allow_merge_commit",
						desired.allowMergeCommit,
						ActualRepository::allowMergeCommit,
						b -> b.allowMergeCommit(desired.allowMergeCommit)
				)
		);
		merge.add(
				Setting.of(
						"allow_squash_merge",
						desired.allowSquashMerge,
						ActualRepository::allowSquashMerge,
						b -> b.allowSquashMerge(desired.allowSquashMerge)
				)
		);
		merge.add(
				Setting.of(
						"allow_rebase_merge",
						desired.allowRebaseMerge,
						ActualRepository::allowRebaseMerge,
						b -> b.allowRebaseMerge(desired.allowRebaseMerge)
				)
		);
		merge.add(
				paidUnavailable != null
						? Setting.unavailable(
								"allow_auto_merge",
								desired.allowAutoMerge,
								ActualRepository::allowAutoMerge,
								paidUnavailable
						)
						: Setting.of(
								"allow_auto_merge",
								desired.allowAutoMerge,
								ActualRepository::allowAutoMerge,
								b -> b.allowAutoMerge(desired.allowAutoMerge)
						)
		);
		merge.add(
				Setting.of(
						"allow_update_branch",
						desired.allowUpdateBranch,
						ActualRepository::allowUpdateBranch,
						b -> b.allowUpdateBranch(desired.allowUpdateBranch)
				)
		);
		merge.add(
				Setting.of(
						"delete_branch_on_merge",
						desired.deleteBranchOnMerge,
						ActualRepository::deleteBranchOnMerge,
						b -> b.deleteBranchOnMerge(desired.deleteBranchOnMerge)
				)
		);
		addMergeText(
				merge,
				"squash_merge_commit_title",
				PklTypes.squashMergeCommitTitle(desired.squashMergeCommitTitle),
				SquashMergeCommitTitle.COMMIT_OR_PR_TITLE,
				ActualRepository::squashMergeCommitTitle,
				RepositoryUpdateRequest.Builder::squashMergeCommitTitle,
				desired.allowSquashMerge,
				ALLOW_SQUASH_MERGE
		);
		addMergeText(
				merge,
				"squash_merge_commit_message",
				PklTypes.squashMergeCommitMessage(
						desired.squashMergeCommitMessage
				),
				SquashMergeCommitMessage.COMMIT_MESSAGES,
				ActualRepository::squashMergeCommitMessage,
				RepositoryUpdateRequest.Builder::squashMergeCommitMessage,
				desired.allowSquashMerge,
				ALLOW_SQUASH_MERGE
		);
		addMergeText(
				merge,
				"merge_commit_title",
				PklTypes.mergeCommitTitle(desired.mergeCommitTitle),
				MergeCommitTitle.MERGE_MESSAGE,
				ActualRepository::mergeCommitTitle,
				RepositoryUpdateRequest.Builder::mergeCommitTitle,
				desired.allowMergeCommit,
				ALLOW_MERGE_COMMIT
		);
		addMergeText(
				merge,
				"merge_commit_message",
				PklTypes.mergeCommitMessage(desired.mergeCommitMessage),
				MergeCommitMessage.PR_TITLE,
				ActualRepository::mergeCommitMessage,
				RepositoryUpdateRequest.Builder::mergeCommitMessage,
				desired.allowMergeCommit,
				ALLOW_MERGE_COMMIT
		);
		List<String> withheld = merge.stream()
				.filter(setting -> setting.read().apply(actual) == null)
				.map(setting -> setting.path() + "=" + setting.wanted())
				.toList();
		if (!withheld.isEmpty()) {
			merge.removeIf(setting -> setting.read().apply(actual) == null);
			merge.add(
					Setting.unavailable(
							"merge_settings",
							withheld,
							repository -> null,
							MERGE_SETTINGS_WITHHELD
					)
			);
		}
		return merge;
	}

	/**
	 * GitHub refuses the title and message of a merge method that is off, so
	 * whatever they were stays. The schema's default may be a config that says
	 * nothing about them, and is not compared then.
	 */
	private static <T> void addMergeText(
			List<Setting<RepositoryUpdateRequest.Builder, ActualRepository>> settings,
			String path,
			T wanted,
			T schemaDefault,
			Function<ActualRepository, @Nullable Object> read,
			BiConsumer<RepositoryUpdateRequest.Builder, T> write,
			boolean methodAllowed,
			String method
	) {
		if (methodAllowed) {
			settings.add(
					Setting.of(path, wanted, read, b -> write.accept(b, wanted))
			);
		} else if (!wanted.equals(schemaDefault)) {
			settings.add(
					Setting.unavailable(
							path,
							wanted,
							read,
							"GitHub takes this only while " + method
									+ " is true"
					)
			);
		}
	}

}
