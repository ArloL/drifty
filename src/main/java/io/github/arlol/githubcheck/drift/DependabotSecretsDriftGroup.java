package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.List;

import io.github.arlol.githubcheck.actual.ActualSecret;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;

/**
 * Repository Dependabot secrets: what Dependabot's own pull requests and
 * updates get in place of the Actions secrets, which they cannot see.
 */
public class DependabotSecretsDriftGroup extends DriftGroup<Drifty.GroupName> {

	private final SecretReconciler reconciler;

	public DependabotSecretsDriftGroup(
			List<String> desired,
			List<ActualSecret> actual,
			SecretValues secretValues,
			DriftyState state,
			GitHubClient client,
			RepoRef ref
	) {
		String owner = ref.owner();
		String repo = ref.name();
		this.reconciler = new SecretReconciler(
				desired,
				actual,
				secretValues.byKey(),
				state,
				new SecretReconciler.Store() {

					@Override
					public String valueKey(String name) {
						return secretValues.dependabotKey(ref, name);
					}

					@Override
					public DriftyState.@Nullable SecretRecord record(
							String name
					) {
						return state.dependabotSecretRecord(ref, name);
					}

					@Override
					public void record(
							String name,
							String updatedAt,
							String valueHash
					) {
						state.recordDependabotSecret(
								ref,
								name,
								updatedAt,
								valueHash
						);
					}

					@Override
					public void forget(String name) {
						state.forgetDependabotSecret(ref, name);
					}

					@Override
					public String push(String name, String value) {
						client.createOrUpdateDependabotSecret(
								owner,
								repo,
								name,
								value
						);
						return client.getDependabotSecret(owner, repo, name)
								.updatedAt();
					}

					@Override
					public void delete(String name) {
						client.deleteDependabotSecret(owner, repo, name);
					}

				}
		);
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.DEPENDABOT_SECRETS;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		return reconciler.fixes();
	}

}
