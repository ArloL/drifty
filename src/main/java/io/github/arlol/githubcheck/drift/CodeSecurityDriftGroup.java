package io.github.arlol.githubcheck.drift;

import java.util.List;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.actual.ActualSecurityAndAnalysis;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.RepositoryUpdateRequest;
import io.github.arlol.githubcheck.client.SecurityAndAnalysis;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * GitHub Code Security, the product GitHub sells apart from Advanced Security.
 * <p>
 * Compared only when declared: it costs money on a private repository, and
 * GitHub documents no default. A public repository has it for free, and GitHub
 * answers no switch there, so there is nothing to compare. Where a private one
 * has none, the switch counts as off, and GitHub's answer to the PATCH decides
 * whether switching it on worked.
 */
public class CodeSecurityDriftGroup extends DriftGroup<Drifty.GroupName> {

	private final @Nullable Boolean desired;
	private final boolean advancedSecurity;
	private final boolean publicRepository;
	private final ActualSecurityAndAnalysis actual;
	private final GitHubClient client;
	private final RepoRef ref;

	/**
	 * @param advancedSecurity whether Advanced Security, which includes this
	 *                         product, is to be on: what the config wants, or
	 *                         what GitHub has where the config leaves it open
	 */
	public CodeSecurityDriftGroup(
			@Nullable Boolean desired,
			boolean advancedSecurity,
			boolean publicRepository,
			ActualSecurityAndAnalysis actual,
			GitHubClient client,
			RepoRef ref
	) {
		this.desired = desired;
		this.advancedSecurity = advancedSecurity;
		this.publicRepository = publicRepository;
		this.actual = actual;
		this.client = client;
		this.ref = ref;
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.CODE_SECURITY;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		if (desired == null
				|| publicRepository && actual.codeSecurity() == null) {
			return List.of();
		}
		boolean wanted = desired;
		if (!wanted && advancedSecurity) {
			return compare("enabled", false, isOn(actual)).stream()
					.map(
							item -> DriftFix.reported(
									item,
									"advancedSecurity is on or wanted, and includes code security: declare it as false to switch off both"
							)
					)
					.toList();
		}
		return new SettingTable<SecurityAndAnalysis.Builder, ActualSecurityAndAnalysis>(
				SecurityAndAnalysis::builder,
				this::send,
				actual,
				List.of(
						SettingTable.Setting.of(
								"enabled",
								wanted,
								CodeSecurityDriftGroup::isOn,
								builder -> builder.codeSecurity(wanted)
						)
				)
		).detect();
	}

	private static boolean isOn(ActualSecurityAndAnalysis security) {
		return Boolean.TRUE.equals(security.codeSecurity());
	}

	private ActualSecurityAndAnalysis send(
			SecurityAndAnalysis.Builder builder
	) {
		return ActualTypes.securityAndAnalysis(
				client.updateRepository(
						ref.owner(),
						ref.name(),
						RepositoryUpdateRequest.builder()
								.securityAndAnalysis(builder.build())
								.build()
				)
		);
	}

}
