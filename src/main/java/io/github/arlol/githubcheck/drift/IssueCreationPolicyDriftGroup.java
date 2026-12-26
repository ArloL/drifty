package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.List;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.PklTypes;
import io.github.arlol.githubcheck.actual.ActualIssueCreationPolicy;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.IssueCreationPolicy;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.drift.SettingTable.Setting;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Who may open issues, compared when the config declares it. GitHub keeps the
 * policy while issues are switched off, so it is compared then too.
 */
public class IssueCreationPolicyDriftGroup
		extends DriftGroup<Drifty.GroupName> {

	private final Drifty.@Nullable IssueCreationPolicy desired;
	private final @Nullable ActualIssueCreationPolicy actual;
	private final GitHubClient client;
	private final RepoRef ref;

	/** @param actual null when the config does not declare it */
	public IssueCreationPolicyDriftGroup(
			Drifty.@Nullable IssueCreationPolicy desired,
			@Nullable ActualIssueCreationPolicy actual,
			GitHubClient client,
			RepoRef ref
	) {
		this.desired = desired;
		this.actual = actual;
		this.client = client;
		this.ref = ref;
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.ISSUE_CREATION_POLICY;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		if (desired == null || actual == null) {
			return List.of();
		}
		IssueCreationPolicy wanted = PklTypes.issueCreationPolicy(desired);
		String id = actual.repositoryId();
		// One setting, so the request is whole before the row is written.
		Setting<IssueCreationPolicy, String> row = Setting
				.of("", desired.toString(), policy -> policy, _ -> {
				});
		return new SettingTable<>(
				() -> wanted,
				policy -> ActualTypes.issueCreationPolicy(
						client.updateIssueCreationPolicy(ref, id, policy)
				),
				actual.policy(),
				List.of(row)
		).detect();
	}

}
