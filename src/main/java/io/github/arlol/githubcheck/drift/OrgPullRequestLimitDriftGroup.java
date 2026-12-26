package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.List;

import io.github.arlol.githubcheck.actual.ActualPullRequestLimit;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * How many pull requests somebody without write access may have open in an
 * organization's public repositories, compared field by field where the config
 * declares one. {@link PullRequestLimitDriftGroup} is a repository's own limit.
 */
public class OrgPullRequestLimitDriftGroup
		extends DriftGroup<Drifty.OrgGroupName> {

	private final Drifty.PullRequestCap desired;
	private final @Nullable Reading<ActualPullRequestLimit.Cap> actual;
	private final GitHubClient client;
	private final String org;

	/** @param actual null when the config declares no field */
	public OrgPullRequestLimitDriftGroup(
			Drifty.PullRequestCap desired,
			@Nullable Reading<ActualPullRequestLimit.Cap> actual,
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
		return Drifty.OrgGroupName.ORG_PULL_REQUEST_LIMIT;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		var limit = new PullRequestCapFix(
				desired,
				cap -> client.updateOrgPullRequestCreationCap(org, cap)
		);
		return actual == null ? List.of()
				: actual.fold(
						limit::detect,
						reason -> List.of(
								DriftFix.reported(
										limit.unavailable(reason),
										reason
								)
						)
				);
	}

}
