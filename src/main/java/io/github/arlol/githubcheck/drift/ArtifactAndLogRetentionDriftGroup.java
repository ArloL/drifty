package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.List;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.actual.ActualArtifactAndLogRetention;
import io.github.arlol.githubcheck.client.ArtifactAndLogRetentionRequest;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.drift.SettingTable.Setting;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * How many days GitHub keeps logs and artifacts, compared when the config
 * declares it. GitHub answers the most it accepts beside the current value, so
 * a longer retention is reported as unavailable rather than sent.
 */
public class ArtifactAndLogRetentionDriftGroup
		extends DriftGroup<Drifty.GroupName> {

	private static final String DAYS = "days";

	private final @Nullable Long desiredDays;
	private final @Nullable ActualArtifactAndLogRetention actual;
	private final GitHubClient client;
	private final RepoRef ref;

	/** @param actual null when {@code desiredDays} is: nobody asked GitHub */
	public ArtifactAndLogRetentionDriftGroup(
			@Nullable Long desiredDays,
			@Nullable ActualArtifactAndLogRetention actual,
			GitHubClient client,
			RepoRef ref
	) {
		this.desiredDays = desiredDays;
		this.actual = actual;
		this.client = client;
		this.ref = ref;
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.ARTIFACT_AND_LOG_RETENTION;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		if (desiredDays == null || actual == null) {
			return List.of();
		}
		var request = new ArtifactAndLogRetentionRequest(desiredDays);
		// One setting, so the request is whole before the row is written.
		Setting<ArtifactAndLogRetentionRequest, ActualArtifactAndLogRetention> row = desiredDays > actual
				.maximumAllowedDays()
						? Setting.unavailable(
								DAYS,
								desiredDays,
								ActualArtifactAndLogRetention::days,
								"GitHub keeps them at most "
										+ actual.maximumAllowedDays()
										+ " days in this repository"
						)
						: Setting.of(
								DAYS,
								desiredDays,
								ActualArtifactAndLogRetention::days,
								_ -> {
								}
						);
		return new SettingTable<>(() -> request, body -> {
			client.updateArtifactAndLogRetention(ref, body);
			return ActualTypes.artifactAndLogRetention(
					client.getArtifactAndLogRetention(ref)
			);
		}, actual, List.of(row)).detect();
	}

}
