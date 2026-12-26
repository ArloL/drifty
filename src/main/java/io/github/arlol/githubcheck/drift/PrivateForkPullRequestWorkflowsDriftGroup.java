package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.List;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.actual.ActualPrivateForkPullRequestWorkflows;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * What pull requests from a fork may do with the workflows of a private or
 * internal repository, compared field by field where the config declares one.
 */
public class PrivateForkPullRequestWorkflowsDriftGroup
		extends DriftGroup<Drifty.GroupName> {

	private final Drifty.PrivateForkPullRequestWorkflows desired;
	private final @Nullable ActualPrivateForkPullRequestWorkflows actual;
	private final @Nullable String unavailable;
	private final GitHubClient client;
	private final RepoRef ref;

	/**
	 * @param actual      null when nobody asked GitHub, because the config
	 *                    declares none of the fields or the repository cannot
	 *                    have them
	 * @param unavailable why the repository cannot have them, or null
	 */
	public PrivateForkPullRequestWorkflowsDriftGroup(
			Drifty.PrivateForkPullRequestWorkflows desired,
			@Nullable ActualPrivateForkPullRequestWorkflows actual,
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
		return Drifty.GroupName.PRIVATE_FORK_PULL_REQUEST_WORKFLOWS;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		var fix = new PrivateForkPullRequestWorkflowsFix(
				desired,
				() -> ActualTypes.privateForkPullRequestWorkflows(
						client.getPrivateForkPullRequestWorkflows(ref)
				),
				body -> client.updatePrivateForkPullRequestWorkflows(ref, body)
		);
		if (unavailable != null) {
			return fix.unavailableWherePublic(unavailable);
		}
		return actual == null ? List.of() : fix.detect(actual);
	}

}
