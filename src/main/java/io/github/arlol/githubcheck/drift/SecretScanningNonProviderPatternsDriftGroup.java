package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.List;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.SecurityAndAnalysis;
import io.github.arlol.githubcheck.pkl.Drifty;

/** Secret scanning for patterns of no provider, compared only when declared. */
public class SecretScanningNonProviderPatternsDriftGroup
		extends DriftGroup<Drifty.GroupName> {

	private final @Nullable Boolean desired;
	private final @Nullable Boolean actual;
	private final GitHubClient client;
	private final String owner;
	private final String repo;

	public SecretScanningNonProviderPatternsDriftGroup(
			@Nullable Boolean desired,
			@Nullable Boolean actual,
			GitHubClient client,
			RepoRef ref
	) {
		this.desired = desired;
		this.actual = actual;
		this.client = client;
		this.owner = ref.owner();
		this.repo = ref.name();
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.SECRET_SCANNING_NON_PROVIDER_PATTERNS;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		if (desired == null) {
			return List.of();
		}
		boolean wanted = desired;
		var items = compare("enabled", wanted, actual);
		return List.of(
				new DriftFix(
						items,
						() -> SecurityAndAnalysisFix.send(
								client,
								owner,
								repo,
								SecurityAndAnalysis.builder()
										.secretScanningNonProviderPatterns(
												wanted
										)
										.build(),
								after -> compare(
										"enabled",
										wanted,
										after.secretScanningNonProviderPatterns()
								),
								items
						)
				)
		);
	}

}
