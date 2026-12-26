package io.github.arlol.githubcheck.drift;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.actual.ActualSecurityAndAnalysis;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepositoryUpdateRequest;
import io.github.arlol.githubcheck.client.SecurityAndAnalysis;

/**
 * Writes {@code security_and_analysis} and compares GitHub's answer the way the
 * check compared: where the account has no license for a switch, GitHub answers
 * 200 and leaves it off, or out of the answer.
 */
final class SecurityAndAnalysisFix {

	private SecurityAndAnalysisFix() {
	}

	/** @param drift what of a group's items differs from the given state */
	static FixResult send(
			GitHubClient client,
			String owner,
			String repo,
			SecurityAndAnalysis wanted,
			Function<ActualSecurityAndAnalysis, List<DriftItem>> drift,
			List<DriftItem> items
	) {
		var after = ActualTypes.securityAndAnalysis(
				client.updateRepository(
						owner,
						repo,
						RepositoryUpdateRequest.builder()
								.securityAndAnalysis(wanted)
								.build()
				)
		);
		Map<String, String> left = drift.apply(after)
				.stream()
				.collect(Collectors.toMap(DriftItem::path, DriftItem::message));
		return new FixResult(
				items.stream()
						.filter(item -> left.containsKey(item.path()))
						.map(
								item -> new FixResult.Unfixed(
										item,
										"GitHub accepted the change but did not apply it: "
												+ left.get(item.path())
								)
						)
						.toList()
		);
	}

}
