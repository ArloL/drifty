package io.github.arlol.githubcheck.drift;

import java.util.List;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.RepositoryUpdateRequest;
import io.github.arlol.githubcheck.client.SecurityAndAnalysis;
import io.github.arlol.githubcheck.pkl.Drifty;

public class AdvancedSecurityDriftGroup extends DriftGroup<Drifty.GroupName> {

	private final boolean desired;
	private final @Nullable Boolean codeSecurity;
	private final boolean actual;
	private final GitHubClient client;
	private final String owner;
	private final String repo;

	/**
	 * @param codeSecurity what the config wants of Code Security, if anything.
	 *                     Advanced Security includes it, so a fix that would
	 *                     switch it the other way is not sent.
	 */
	public AdvancedSecurityDriftGroup(
			boolean desired,
			@Nullable Boolean codeSecurity,
			boolean actual,
			GitHubClient client,
			RepoRef ref
	) {
		this.desired = desired;
		this.codeSecurity = codeSecurity;
		this.actual = actual;
		this.client = client;
		this.owner = ref.owner();
		this.repo = ref.name();
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.ADVANCED_SECURITY;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		var items = compare("enabled", desired, actual);
		if (codeSecurity != null && codeSecurity != desired) {
			return items.stream()
					.map(
							item -> DriftFix.reported(
									item,
									"advancedSecurity includes code security, and the config wants codeSecurity = "
											+ codeSecurity
							)
					)
					.toList();
		}
		return List.of(new DriftFix(items, () -> {
			var sa = SecurityAndAnalysis.builder()
					.advancedSecurity(desired)
					.build();
			client.updateRepository(
					owner,
					repo,
					RepositoryUpdateRequest.builder()
							.securityAndAnalysis(sa)
							.build()
			);
			return FixResult.success();
		}));
	}

}
