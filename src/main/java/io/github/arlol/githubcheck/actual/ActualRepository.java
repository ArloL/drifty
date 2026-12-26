package io.github.arlol.githubcheck.actual;

import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.client.MergeCommitMessage;
import io.github.arlol.githubcheck.client.MergeCommitTitle;
import io.github.arlol.githubcheck.client.RepositoryVisibility;
import io.github.arlol.githubcheck.client.SquashMergeCommitMessage;
import io.github.arlol.githubcheck.client.SquashMergeCommitTitle;

/**
 * The repository settings drifty manages, as they are on GitHub.
 * <p>
 * GitHub's repository response carries some seventy fields — URLs, counters,
 * timestamps — and reports an unset description or homepage as {@code null}
 * where the config says {@code ""}. Picking out the managed settings and
 * normalising the empties is the client's business, see {@code ActualTypes};
 * the comparison sees the same vocabulary the config is written in. The enums
 * are the client's because they spell GitHub's contract values and
 * {@code PklTypes} maps the config onto the same ones.
 *
 * @param organizationOwned         whether an organisation owns the repository,
 *                                  which decides whether {@code allow_forking}
 *                                  is managed: GitHub only exposes it there
 * @param hasPullRequests           {@code null} when GitHub's answer does not
 *                                  carry it, which its spec allows
 * @param pullRequestCreationPolicy the same
 * @param allowMergeCommit          {@code null}, like everything below it, when
 *                                  the token may not write the repository's
 *                                  contents: GitHub then leaves them out
 */
public record ActualRepository(
		boolean archived,
		boolean organizationOwned,
		String description,
		String homepage,
		RepositoryVisibility visibility,
		String defaultBranch,
		List<String> topics,
		boolean hasIssues,
		boolean hasProjects,
		boolean hasWiki,
		boolean hasDiscussions,
		@Nullable Boolean hasPullRequests,
		@Nullable String pullRequestCreationPolicy,
		boolean isTemplate,
		boolean allowForking,
		boolean webCommitSignoffRequired,
		@Nullable Boolean allowMergeCommit,
		@Nullable Boolean allowSquashMerge,
		@Nullable Boolean allowRebaseMerge,
		@Nullable Boolean allowAutoMerge,
		@Nullable Boolean allowUpdateBranch,
		@Nullable Boolean deleteBranchOnMerge,
		@Nullable SquashMergeCommitTitle squashMergeCommitTitle,
		@Nullable SquashMergeCommitMessage squashMergeCommitMessage,
		@Nullable MergeCommitTitle mergeCommitTitle,
		@Nullable MergeCommitMessage mergeCommitMessage
) {

	public ActualRepository {
		topics = List.copyOf(topics);
	}

	/** Whether GitHub left out any of the merge settings. */
	public boolean mergeSettingsWithheld() {
		return Stream
				.of(
						allowMergeCommit,
						allowSquashMerge,
						allowRebaseMerge,
						allowAutoMerge,
						allowUpdateBranch,
						deleteBranchOnMerge,
						squashMergeCommitTitle,
						squashMergeCommitMessage,
						mergeCommitTitle,
						mergeCommitMessage
				)
				.anyMatch(Objects::isNull);
	}

}
