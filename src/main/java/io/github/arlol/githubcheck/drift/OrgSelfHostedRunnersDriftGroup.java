package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;

import io.github.arlol.githubcheck.actual.ActualRepositorySelection;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.ActionsEnabledRepositories;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.SelectedRepositoriesResponse;
import io.github.arlol.githubcheck.client.SelfHostedRunnersPermissions;
import io.github.arlol.githubcheck.pkl.Drifty;

/** Which repositories may have self-hosted runners of their own. */
public class OrgSelfHostedRunnersDriftGroup
		extends OrgRepositorySelectionDriftGroup {

	private final GitHubClient client;
	private final String org;

	public OrgSelfHostedRunnersDriftGroup(
			Drifty.SelfHostedRunners desired,
			@Nullable Reading<ActualRepositorySelection> actual,
			Map<String, Long> repositoryIds,
			GitHubClient client,
			String org
	) {
		super(
				desired.enabledRepositories,
				desired.selectedRepositories,
				actual,
				repositoryIds,
				org
		);
		this.client = client;
		this.org = org;
	}

	@Override
	public Drifty.OrgGroupName name() {
		return Drifty.OrgGroupName.ORG_SELF_HOSTED_RUNNERS;
	}

	@Override
	ActionsEnabledRepositories read() {
		return client.getOrgSelfHostedRunners(org).enabledRepositories();
	}

	@Override
	void write(ActionsEnabledRepositories enabled) {
		client.updateOrgSelfHostedRunners(
				org,
				new SelfHostedRunnersPermissions(enabled)
		);
	}

	@Override
	List<SelectedRepositoriesResponse.Repository> readList() {
		return client.getOrgSelfHostedRunnersRepositories(org);
	}

	@Override
	void writeList(List<Long> repositoryIds) {
		client.setOrgSelfHostedRunnersRepositories(org, repositoryIds);
	}

}
