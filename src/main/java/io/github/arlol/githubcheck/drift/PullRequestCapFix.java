package io.github.arlol.githubcheck.drift;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.actual.ActualPullRequestLimit;
import io.github.arlol.githubcheck.client.PullRequestCreationCapRequest;
import io.github.arlol.githubcheck.client.PullRequestCreationCapResponse;
import io.github.arlol.githubcheck.drift.SettingTable.Setting;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * The limit on outsiders' open pull requests, of a repository or an
 * organization, field by field where the config declares one.
 */
record PullRequestCapFix(
		Drifty.PullRequestCap desired,
		Function<PullRequestCreationCapRequest, PullRequestCreationCapResponse> write
) {

	/** On its own, enabled would apply the number GitHub had before. */
	List<DriftFix> detect(ActualPullRequestLimit.Cap actual) {
		return new SettingTable<>(
				() -> new Cap(actual),
				wanted -> ActualTypes
						.pullRequestCap(write.apply(wanted.request())),
				actual,
				rows()
		).detectAllOrNothing();
	}

	/** One item for each declared field. */
	List<DriftItem> unavailable(String reason) {
		return rows().stream()
				.<DriftItem>map(
						row -> new DriftItem.Unavailable(
								row.path(),
								row.wanted(),
								reason
						)
				)
				.toList();
	}

	private List<Setting<Cap, ActualPullRequestLimit.Cap>> rows() {
		var rows = new ArrayList<Setting<Cap, ActualPullRequestLimit.Cap>>();
		Boolean enabled = desired.enabled;
		if (enabled != null) {
			rows.add(
					Setting.of(
							"enabled",
							enabled,
							ActualPullRequestLimit.Cap::enabled,
							cap -> cap.enabled = enabled
					)
			);
			if (!enabled) {
				// The others say nothing about a limit that is off.
				return rows;
			}
		}
		Long max = desired.maxOpenPullRequests;
		if (max != null) {
			rows.add(
					Setting.of(
							"max_open_pull_requests",
							max,
							ActualPullRequestLimit.Cap::maxOpenPullRequests,
							cap -> cap.maxOpenPullRequests = max
					)
			);
		}
		Boolean drafts = desired.includeDrafts;
		if (drafts != null) {
			rows.add(
					Setting.of(
							"include_drafts",
							drafts,
							ActualPullRequestLimit.Cap::includeDrafts,
							cap -> cap.includeDrafts = drafts
					)
			);
		}
		return rows;
	}

	/** The cap to PATCH, starting from the one GitHub has. */
	private static final class Cap {

		private boolean enabled;
		private long maxOpenPullRequests;
		private boolean includeDrafts;

		private Cap(ActualPullRequestLimit.Cap from) {
			enabled = from.enabled();
			maxOpenPullRequests = from.maxOpenPullRequests();
			includeDrafts = from.includeDrafts();
		}

		private PullRequestCreationCapRequest request() {
			return new PullRequestCreationCapRequest(
					enabled,
					maxOpenPullRequests,
					includeDrafts
			);
		}

	}

}
