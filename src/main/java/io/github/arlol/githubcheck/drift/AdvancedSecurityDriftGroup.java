package io.github.arlol.githubcheck.drift;

import java.util.List;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.SecurityAndAnalysis;
import io.github.arlol.githubcheck.pkl.Drifty;

/** GitHub Advanced Security, compared only when declared. */
public class AdvancedSecurityDriftGroup extends DriftGroup<Drifty.GroupName> {

	private final @Nullable Boolean desired;
	private final @Nullable Boolean codeSecurity;
	private final boolean publicRepository;
	private final boolean actual;
	private final GitHubClient client;
	private final String owner;
	private final String repo;

	/**
	 * @param codeSecurity     what the config wants of Code Security, if
	 *                         anything. Advanced Security includes it, so a fix
	 *                         that would switch it the other way is not sent.
	 * @param publicRepository GitHub has it always on there, answers no switch
	 *                         and refuses to turn it on (seen on 2026-12-26)
	 */
	public AdvancedSecurityDriftGroup(
			@Nullable Boolean desired,
			@Nullable Boolean codeSecurity,
			boolean publicRepository,
			boolean actual,
			GitHubClient client,
			RepoRef ref
	) {
		this.desired = desired;
		this.codeSecurity = codeSecurity;
		this.publicRepository = publicRepository;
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
		if (desired == null || desired && publicRepository) {
			return List.of();
		}
		boolean wanted = desired;
		var items = compare("enabled", wanted, actual);
		if (codeSecurity != null && codeSecurity != wanted) {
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
		return List.of(
				new DriftFix(
						items,
						() -> SecurityAndAnalysisFix.send(
								client,
								owner,
								repo,
								SecurityAndAnalysis.builder()
										.advancedSecurity(wanted)
										.build(),
								after -> compare(
										"enabled",
										wanted,
										after.advancedSecurity()
								),
								items
						)
				)
		);
	}

}
