package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.PklTypes;
import io.github.arlol.githubcheck.actual.ActualDependabotRunner;
import io.github.arlol.githubcheck.client.DependabotRunnerSettingsRequest;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.drift.SettingTable.Setting;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * The runner Dependabot uses, compared when the config declares it. The PUT
 * replaces type, label and group, so it always carries all that is declared.
 */
public class DependabotRunnerDriftGroup extends DriftGroup<Drifty.GroupName> {

	private static final String STANDARD = Drifty.DependabotRunnerType.STANDARD
			.toString();

	private final Drifty.@Nullable DependabotRunner desired;
	private final @Nullable ActualDependabotRunner actual;
	private final @Nullable String unavailable;
	private final GitHubClient client;
	private final RepoRef ref;

	/**
	 * @param actual      null when nobody asked GitHub, because the config does
	 *                    not declare it or the repository cannot have it
	 * @param unavailable why the repository cannot have a labeled runner, or
	 *                    null
	 */
	public DependabotRunnerDriftGroup(
			Drifty.@Nullable DependabotRunner desired,
			@Nullable ActualDependabotRunner actual,
			@Nullable String unavailable,
			GitHubClient client,
			RepoRef ref
	) {
		this.desired = desired;
		this.actual = actual;
		this.unavailable = unavailable;
		this.client = client;
		this.ref = ref;
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.DEPENDABOT_RUNNER;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		if (desired == null) {
			return List.of();
		}
		String type = desired.runnerType.toString();
		if (unavailable != null) {
			// Such a repository always has the standard runner.
			return STANDARD.equals(type) ? List.of()
					: List.of(
							DriftFix.reported(
									new DriftItem.Unavailable(
											"runner_type",
											type,
											unavailable
									),
									unavailable
							)
					);
		}
		if (actual == null) {
			return List.of();
		}
		String label = desired.runnerLabel;
		String group = desired.runnerGroup;
		var rows = new ArrayList<Setting<DependabotRunnerSettingsRequest, ActualDependabotRunner>>();
		rows.add(row("runner_type", type, ActualDependabotRunner::runnerType));
		if (label != null) {
			rows.add(
					row("runner_label", label, runner -> label(runner, label))
			);
			rows.add(
					row(
							"runner_group",
							group,
							ActualDependabotRunner::runnerGroup
					)
			);
		}
		var request = new DependabotRunnerSettingsRequest(
				PklTypes.dependabotRunnerType(desired.runnerType),
				label == null ? null : List.of(label),
				group
		);
		return new SettingTable<>(() -> request, this::send, actual, rows)
				.detectAllOrNothing();
	}

	/** GitHub ignores the case of a runner's labels, and so does this. */
	private static @Nullable Object label(
			ActualDependabotRunner runner,
			String wanted
	) {
		List<String> labels = runner.runnerLabels();
		if (labels.size() > 1) {
			return labels;
		}
		String label = labels.isEmpty() ? null : labels.getFirst();
		return Names.same(wanted, label) ? wanted : label;
	}

	/**
	 * GitHub's description says the answer shows {@code standard} where a
	 * labeled runner does not take effect. Seen was only a 422, which throws
	 * already.
	 */
	private ActualDependabotRunner send(
			DependabotRunnerSettingsRequest request
	) {
		ActualDependabotRunner after = ActualTypes.dependabotRunner(
				client.updateDependabotRunnerSettings(ref, request)
		);
		if (request
				.runnerType() == DependabotRunnerSettingsRequest.RunnerType.LABELED
				&& STANDARD.equals(after.runnerType())) {
			throw new GitHubApiException(
					"GitHub accepted the change but still reports the standard runner: a labeled one takes effect only in a private or internal repository with GitHub Actions enabled"
			);
		}
		return after;
	}

	/** One request writes every row, so none adds to it. */
	private static Setting<DependabotRunnerSettingsRequest, ActualDependabotRunner> row(
			String path,
			@Nullable String wanted,
			Function<ActualDependabotRunner, @Nullable Object> read
	) {
		return new Setting<>(path, wanted, read, _ -> {
		}, null, false, false);
	}

}
