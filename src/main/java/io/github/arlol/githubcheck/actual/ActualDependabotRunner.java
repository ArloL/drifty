package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

import java.util.List;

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

}
