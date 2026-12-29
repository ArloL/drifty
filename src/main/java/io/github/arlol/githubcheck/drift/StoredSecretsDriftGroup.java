package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.List;

import io.github.arlol.githubcheck.actual.ActualSecret;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.SecretStore;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;

/**
 * A repository's secrets in one {@link SecretStore}, compared the way
 * {@link SecretReconciler} says, which also decides the extra ones
 * {@code --fix} deletes.
 */
public class StoredSecretsDriftGroup extends DriftGroup<Drifty.GroupName> {

	private final SecretStore store;
	private final @Nullable SecretReconciler reconciler;

	/**
	 * @param desired null where the config does not declare them, which is not
	 *                the same as none
	 * @param actual  null where nobody asked GitHub for that reason
	 */
	public StoredSecretsDriftGroup(
			SecretStore store,
			@Nullable List<String> desired,
			@Nullable List<ActualSecret> actual,
			SecretValues secretValues,
			DriftyState state,
			GitHubClient client,
			RepoRef ref
	) {
		this.store = store;
		this.reconciler = desired == null || actual == null ? null
				: new SecretReconciler(
						desired,
						actual,
						secretValues,
						state,
						new Store(store, secretValues, state, client, ref)
				);
	}

	@Override
	public Drifty.GroupName name() {
		return switch (store) {
		case ACTIONS -> Drifty.GroupName.ACTION_SECRETS;
		case DEPENDABOT -> Drifty.GroupName.DEPENDABOT_SECRETS;
		case CODESPACES -> Drifty.GroupName.CODESPACES_SECRETS;
		case AGENTS -> Drifty.GroupName.AGENTS_SECRETS;
		};
	}

	@Override
	protected List<DriftFix> detectDrift() {
		return reconciler == null ? List.of() : reconciler.fixes();
	}

	@Override
	protected List<UnknownSecret> unknownSecrets() {
		return reconciler == null ? List.of() : reconciler.unknownSecrets();
	}

	private record Store(
			SecretStore store,
			SecretValues secretValues,
			DriftyState state,
			GitHubClient client,
			RepoRef ref
	) implements SecretReconciler.Store {

		@Override
		public String valueKey(String name) {
			return secretValues.storeKey(store, ref, name);
		}

		@Override
		public DriftyState.@Nullable SecretRecord record(String name) {
			return state.secretRecord(store, ref, name);
		}

		@Override
		public void record(String name, String updatedAt, String valueHash) {
			state.recordSecret(store, ref, name, updatedAt, valueHash);
		}

		@Override
		public void forget(String name) {
			state.forgetSecret(store, ref, name);
		}

		@Override
		public String push(String name, String value) {
			client.createOrUpdateSecret(ref, store, name, value);
			return client.getSecret(ref, store, name).updatedAt();
		}

		@Override
		public void delete(String name) {
			client.deleteSecret(ref, store, name);
		}

	}

}
