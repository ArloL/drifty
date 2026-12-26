package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.github.arlol.githubcheck.actual.ActualVariable;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * The variables Copilot's cloud agent gets, when the config declares them.
 * Compared and written like those of Actions, so an extra one is reported and
 * left alone.
 */
public class AgentsVariablesDriftGroup extends DriftGroup<Drifty.GroupName> {

	private final @Nullable Map<String, String> desired;
	private final @Nullable List<ActualVariable> actual;
	private final GitHubClient client;
	private final RepoRef ref;

	/**
	 * @param desired null where the config does not declare them, which is not
	 *                the same as none
	 * @param actual  null where nobody asked GitHub for that reason
	 */
	public AgentsVariablesDriftGroup(
			@Nullable Map<String, String> desired,
			@Nullable List<ActualVariable> actual,
			GitHubClient client,
			RepoRef ref
	) {
		this.desired = desired == null ? null : new LinkedHashMap<>(desired);
		this.actual = actual == null ? null : List.copyOf(actual);
		this.client = client;
		this.ref = ref;
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.AGENTS_VARIABLES;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		if (desired == null || actual == null) {
			return List.of();
		}
		return ActionVariablesDriftGroup.variableFixes(
				"",
				desired,
				ActionVariablesDriftGroup.byName(actual),
				variable -> client.createAgentsVariable(ref, variable),
				variable -> client.updateAgentsVariable(ref, variable)
		);
	}

}
