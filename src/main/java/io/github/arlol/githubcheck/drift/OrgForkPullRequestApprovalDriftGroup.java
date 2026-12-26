package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.List;

import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.ForkPullRequestApproval;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;

/** {@link ForkPullRequestApprovalDriftGroup} for an organization. */
public class OrgForkPullRequestApprovalDriftGroup
		extends DriftGroup<Drifty.OrgGroupName> {

	private final Drifty.@Nullable ForkPullRequestApproval desired;
	private final @Nullable Reading<ForkPullRequestApproval.Policy> actual;
	private final GitHubClient client;
	private final String org;

	/** @param actual null when {@code desired} is: nobody asked GitHub */
	public OrgForkPullRequestApprovalDriftGroup(
			Drifty.@Nullable ForkPullRequestApproval desired,
			@Nullable Reading<ForkPullRequestApproval.Policy> actual,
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
		return Drifty.OrgGroupName.ORG_FORK_PULL_REQUEST_APPROVAL;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		if (desired == null || actual == null) {
			return List.of();
		}
		var fix = new ForkPullRequestApprovalFix(
				desired,
				() -> client.getOrgForkPullRequestApproval(org)
						.approvalPolicy(),
				body -> client.updateOrgForkPullRequestApproval(org, body)
		);
		return actual.fold(fix::detect, fix::unavailable);
	}

}
