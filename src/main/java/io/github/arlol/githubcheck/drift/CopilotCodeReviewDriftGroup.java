package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.PklTypes;
import io.github.arlol.githubcheck.actual.ActualCopilotCodeReview;
import io.github.arlol.githubcheck.client.CopilotCodeReviewRequest;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.drift.SettingTable.Setting;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * How Copilot reviews a repository's pull requests, compared field by field
 * where the config declares one. The fields do not depend on each other, so
 * when GitHub refuses the request each is retried on its own.
 */
public class CopilotCodeReviewDriftGroup extends DriftGroup<Drifty.GroupName> {

	private final Drifty.CopilotCodeReview desired;
	private final @Nullable ActualCopilotCodeReview actual;
	private final GitHubClient client;
	private final RepoRef ref;

	/** @param actual null when the config declares none of the fields */
	public CopilotCodeReviewDriftGroup(
			Drifty.CopilotCodeReview desired,
			@Nullable ActualCopilotCodeReview actual,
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
		return Drifty.GroupName.COPILOT_CODE_REVIEW;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		if (actual == null) {
			return List.of();
		}
		return new SettingTable<>(
				Settings::new,
				settings -> ActualTypes.copilotCodeReview(
						client.updateCopilotCodeReview(ref, settings.request())
				),
				actual,
				rows(actual)
		).detect();
	}

	private List<Setting<Settings, ActualCopilotCodeReview>> rows(
			ActualCopilotCodeReview actual
	) {
		var rows = new ArrayList<Setting<Settings, ActualCopilotCodeReview>>();
		String effort = desired.reviewEffort;
		if (effort != null) {
			rows.add(
					actual.offers(
							effort
					) ? Setting.of("review_effort", effort, ActualCopilotCodeReview::reviewEffort, settings -> settings.reviewEffort = effort) : Setting.unavailable("review_effort", effort, ActualCopilotCodeReview::reviewEffort, "GitHub offers this repository only " + String.join(", ", actual.availableReviewEfforts()))
			);
		}
		var filter = desired.severityFilter;
		if (filter != null) {
			rows.add(
					Setting.of(
							"severity_filter",
							filter.toString(),
							ActualCopilotCodeReview::severityFilter,
							settings -> settings.severityFilter = PklTypes
									.copilotReviewSeverityFilter(filter)
					)
			);
		}
		toggle(
				rows,
				"custom_instructions",
				desired.customInstructions,
				ActualCopilotCodeReview::customInstructions,
				settings -> settings.customInstructions = desired.customInstructions
		);
		toggle(
				rows,
				"mcp",
				desired.mcp,
				ActualCopilotCodeReview::mcp,
				settings -> settings.mcp = desired.mcp
		);
		toggle(
				rows,
				"public_repository_search",
				desired.publicRepositorySearch,
				ActualCopilotCodeReview::publicRepositorySearch,
				settings -> settings.publicRepositorySearch = desired.publicRepositorySearch
		);
		return rows;
	}

	private static void toggle(
			List<Setting<Settings, ActualCopilotCodeReview>> rows,
			String path,
			@Nullable Boolean wanted,
			Function<ActualCopilotCodeReview, @Nullable Object> read,
			Consumer<Settings> write
	) {
		if (wanted != null) {
			rows.add(Setting.of(path, wanted, read, write));
		}
	}

	private static final class Settings {

		private @Nullable String reviewEffort;
		private CopilotCodeReviewRequest.@Nullable SeverityFilter severityFilter;
		private @Nullable Boolean customInstructions;
		private @Nullable Boolean mcp;
		private @Nullable Boolean publicRepositorySearch;

		private CopilotCodeReviewRequest request() {
			return new CopilotCodeReviewRequest(
					reviewEffort,
					severityFilter,
					customInstructions,
					mcp,
					publicRepositorySearch
			);
		}

	}

}
