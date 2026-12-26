package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

import java.util.List;

import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Where Dependabot's jobs run.
 *
 * @param runnerType   in the config's spelling, or a sentence naming a type the
 *                     config cannot
 * @param runnerLabels empty on GitHub's own runners. GitHub takes one label but
 *                     answers a list
 * @param runnerGroup  null when no group is set
 */
public record ActualDependabotRunner(
		String runnerType,
		List<String> runnerLabels,
		@Nullable String runnerGroup
) {

	public ActualDependabotRunner {
		runnerLabels = List.copyOf(runnerLabels);
	}

	public boolean standard() {
		return Drifty.DependabotRunnerType.STANDARD.toString()
				.equals(runnerType);
	}

	/** Null where the config has no way to declare this runner as labeled. */
	public @Nullable String label() {
		return Drifty.DependabotRunnerType.LABELED.toString().equals(runnerType)
				&& runnerLabels.size() == 1
				&& !runnerLabels.getFirst().isBlank() ? runnerLabels.getFirst()
						: null;
	}

}
