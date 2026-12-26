package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;

import io.github.arlol.githubcheck.actual.ActualRepositorySelection;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.ActionsEnabledRepositories;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.SelectedRepositoriesResponse;
import io.github.arlol.githubcheck.client.CopilotCloudAgentPermissions;
import io.github.arlol.githubcheck.pkl.Drifty;

/** In which repositories Copilot's cloud agent may work. */
public class OrgCopilotCloudAgentDriftGroup
		extends OrgRepositorySelectionDriftGroup {

	private final GitHubClient client;
	private final String org;

	public OrgCopilotCloudAgentDriftGroup(
			Drifty.CopilotCloudAgent desired,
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
		return Drifty.OrgGroupName.ORG_COPILOT_CLOUD_AGENT;
	}

	@Override
	ActionsEnabledRepositories read() {
		return client.getOrgCopilotCloudAgent(org).enabledRepositories();
	}

	@Override
	void write(ActionsEnabledRepositories enabled) {
		client.updateOrgCopilotCloudAgent(
				org,
				new CopilotCloudAgentPermissions(enabled)
		);
	}

	@Override
	List<SelectedRepositoriesResponse.Repository> readList() {
		return client.getOrgCopilotCloudAgentRepositories(org);
	}

	@Override
	void writeList(List<Long> repositoryIds) {
		client.setOrgCopilotCloudAgentRepositories(org, repositoryIds);
	}

}
