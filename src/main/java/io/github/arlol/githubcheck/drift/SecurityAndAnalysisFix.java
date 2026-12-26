package io.github.arlol.githubcheck.drift;

import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Function;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.actual.ActualSecurityAndAnalysis;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepositoryUpdateRequest;
import io.github.arlol.githubcheck.client.SecurityAndAnalysis;
import io.github.arlol.githubcheck.drift.SettingTable.Setting;

/**
 * Writes {@code security_and_analysis} and reads GitHub's answer: where the
 * account has no license for a switch, GitHub answers 200 and leaves it off, or
 * out of the answer.
 */
final class SecurityAndAnalysisFix {

	private record Switch(
			@Nullable Boolean on
	) {
	}

	private SecurityAndAnalysisFix() {
	}

	/** The drift of a group that is a single switch. */
	static List<DriftFix> detectSwitch(
			GitHubClient client,
			String owner,
			String repo,
			boolean wanted,
			@Nullable Boolean actual,
			BiConsumer<SecurityAndAnalysis.Builder, Boolean> write,
			Function<ActualSecurityAndAnalysis, Boolean> read
	) {
		return new SettingTable<SecurityAndAnalysis.Builder, Switch>(
				SecurityAndAnalysis::builder,
				body -> new Switch(read.apply(send(client, owner, repo, body))),
				new Switch(actual),
				List.of(
						Setting.of(
								"enabled",
								wanted,
								Switch::on,
								body -> write.accept(body, wanted)
						)
				)
		).detect();
	}

	static ActualSecurityAndAnalysis send(
			GitHubClient client,
			String owner,
			String repo,
			SecurityAndAnalysis.Builder body
	) {
		return ActualTypes.securityAndAnalysis(
				client.updateRepository(
						owner,
						repo,
						RepositoryUpdateRequest.builder()
								.securityAndAnalysis(body.build())
								.build()
				)
		);
	}

}
