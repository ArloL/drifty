package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.List;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.actual.ActualPrivateForkPullRequestWorkflows;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;

/** {@link PrivateForkPullRequestWorkflowsDriftGroup} for an organization. */
public class OrgPrivateForkPullRequestWorkflowsDriftGroup
		extends DriftGroup<Drifty.OrgGroupName> {

	private final Drifty.PrivateForkPullRequestWorkflows desired;
	private final @Nullable Reading<ActualPrivateForkPullRequestWorkflows> actual;
	private final GitHubClient client;
	private final String org;

	/**
	 * @param actual null when the config declares none of the fields, so nobody
	 *               asked GitHub
	 */
	public OrgPrivateForkPullRequestWorkflowsDriftGroup(
			Drifty.PrivateForkPullRequestWorkflows desired,
			@Nullable Reading<ActualPrivateForkPullRequestWorkflows> actual,
			GitHubClient client,
			String org
	) {
		this.desired = desired;
		this.actual = actual;
		this.client = client;
		this.org = org;
	}

	@Override
	public Drifty.OrgGroupName name() {
		return Drifty.OrgGroupName.ORG_PRIVATE_FORK_PULL_REQUEST_WORKFLOWS;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		if (actual == null) {
			return List.of();
		}
		var fix = new PrivateForkPullRequestWorkflowsFix(
				desired,
				() -> ActualTypes.privateForkPullRequestWorkflows(
						client.getOrgPrivateForkPullRequestWorkflows(org)
				),
				body -> client
						.updateOrgPrivateForkPullRequestWorkflows(org, body)
		);
		return actual.fold(fix::detect, fix::unavailable);
	}

}
