package io.github.arlol.githubcheck.drift;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

import io.github.arlol.githubcheck.actual.ActualArtifactAndLogRetention;
import io.github.arlol.githubcheck.client.ArtifactAndLogRetentionRequest;
import io.github.arlol.githubcheck.drift.SettingTable.Setting;

/**
 * The declared retention of a repository or an organization. GitHub answers the
 * most it accepts beside the current value, so a longer retention is reported
 * as unavailable rather than sent. The PUT answers without a body, so the value
 * is read again to see what was applied.
 *
 * @param entity "repository" or "organization", for the reason
 */
record ArtifactAndLogRetentionFix(
		long desiredDays,
		String entity,
		Supplier<ActualArtifactAndLogRetention> read,
		Consumer<ArtifactAndLogRetentionRequest> write
) {

	private static final String DAYS = "days";

	List<DriftFix> detect(ActualArtifactAndLogRetention actual) {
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
										+ " days in this " + entity
						)
						: Setting.of(
								DAYS,
								desiredDays,
								ActualArtifactAndLogRetention::days,
								_ -> {
								}
						);
		return new SettingTable<>(() -> request, body -> {
			write.accept(body);
			return read.get();
		}, actual, List.of(row)).detect();
	}

	List<DriftFix> unavailable(String reason) {
		return List.of(
				DriftFix.reported(
						new DriftItem.Unavailable(DAYS, desiredDays, reason),
						reason
				)
		);
	}

}
