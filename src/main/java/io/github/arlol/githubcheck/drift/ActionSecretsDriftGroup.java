package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;

import io.github.arlol.githubcheck.actual.ActualSecret;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;

/**
 * Repository Actions secrets — see {@link SecretReconciler} for how they are
 * compared and which extra ones {@code --fix} deletes.
 */
public class ActionSecretsDriftGroup extends DriftGroup<Drifty.GroupName> {

	private final SecretReconciler reconciler;

	public ActionSecretsDriftGroup(
			List<String> desired,
			List<ActualSecret> actual,
			Map<String, String> secretValues,
			DriftyState state,
			GitHubClient client,
			RepoRef ref
	) {
		String owner = ref.owner();
		String repo = ref.name();
		this.reconciler = new SecretReconciler(
				desired,
				actual,
				secretValues,
				state,
				new SecretReconciler.Store() {

					@Override
					public String valueKey(String name) {
						return repo + "-" + name;
					}

					@Override
					public DriftyState.@Nullable SecretRecord record(
							String name
					) {
						return state.actionSecretRecord(repo, name);
					}

					@Override
					public void record(
							String name,
							String updatedAt,
							String valueHash
					) {
						state.recordActionSecret(
								repo,
								name,
								updatedAt,
								valueHash
						);
					}

					@Override
					public void forget(String name) {
						state.forgetActionSecret(repo, name);
					}

					@Override
					public String push(String name, String value) {
						client.createOrUpdateActionSecret(
								owner,
								repo,
								name,
								value
						);
						return client.getActionSecret(owner, repo, name)
								.updatedAt();
					}

					@Override
					public void delete(String name) {
						client.deleteActionSecret(owner, repo, name);
					}

				}
		);
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.ACTION_SECRETS;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		return reconciler.fixes();
	}

}
