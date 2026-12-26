package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.List;

import io.github.arlol.githubcheck.client.ForkPullRequestApproval;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Whose pull requests from a fork wait for a maintainer before workflows run,
 * compared when the config declares it.
 */
public class ForkPullRequestApprovalDriftGroup
		extends DriftGroup<Drifty.GroupName> {

	private final Drifty.@Nullable ForkPullRequestApproval desired;
	private final ForkPullRequestApproval.@Nullable Policy actual;
	private final @Nullable String unavailable;
	private final GitHubClient client;
	private final RepoRef ref;

	/**
	 * @param actual      null when nobody asked GitHub, because the config does
	 *                    not declare it or the repository cannot have it
	 * @param unavailable why the repository cannot have it, or null
	 */
	public ForkPullRequestApprovalDriftGroup(
			Drifty.@Nullable ForkPullRequestApproval desired,
			ForkPullRequestApproval.@Nullable Policy actual,
			@Nullable String unavailable,
			GitHubClient client,
			RepoRef ref
	) {
		this.desired = desired;
		this.actual = actual;
		this.unavailable = unavailable;
		this.client = client;
		this.ref = ref;
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.FORK_PULL_REQUEST_APPROVAL;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		if (desired == null) {
			return List.of();
		}
		var fix = new ForkPullRequestApprovalFix(
				desired,
				() -> client.getForkPullRequestApproval(ref).approvalPolicy(),
				body -> client.updateForkPullRequestApproval(ref, body)
		);
		if (unavailable != null) {
			return fix.unavailable(unavailable);
		}
		return actual == null ? List.of() : fix.detect(actual);
	}

}
