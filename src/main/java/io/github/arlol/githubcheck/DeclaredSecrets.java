package io.github.arlol.githubcheck;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.actual.ActualPrivateRegistry;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.SecretStore;
import io.github.arlol.githubcheck.drift.ManagedGroups;
import io.github.arlol.githubcheck.drift.SecretValues;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Every secret a config declares, by its key in {@code DRIFTY_GITHUB_SECRETS},
 * in the order the config has them.
 */
final class DeclaredSecrets {

	/**
	 * @param key     the one in use
	 * @param written whether {@code --fix} could write it, which it does not in
	 *                an unmanaged group or in a repository the config wants
	 *                archived
	 */
	record Declared(
			String key,
			SecretValues.Keys keys,
			boolean written
	) {
	}

	private final SecretValues values;
	private final List<Declared> all = new ArrayList<>();

	private DeclaredSecrets(SecretValues values) {
		this.values = values;
	}

	static List<Declared> of(DriftyConfig config, SecretValues values) {
		var declared = new DeclaredSecrets(values);
		config.organizations().forEach(declared::addOrganization);
		config.forEachRepository(declared::addRepository);
		return List.copyOf(declared.all);
	}

	private void addOrganization(String login, Drifty.Organization org) {
		var managed = ManagedGroups.of(org.managed);
		addOrgSecrets(
				login,
				SecretStore.ACTIONS,
				org.actionsSecrets,
				managed.manages(Drifty.OrgGroupName.ORG_ACTION_SECRETS)
		);
		addOrgSecrets(
				login,
				SecretStore.DEPENDABOT,
				org.dependabotSecrets,
				managed.manages(Drifty.OrgGroupName.ORG_DEPENDABOT_SECRETS)
		);
		addOrgSecrets(
				login,
				SecretStore.CODESPACES,
				org.codespacesSecrets,
				managed.manages(Drifty.OrgGroupName.ORG_CODESPACES_SECRETS)
		);
		addOrgSecrets(
				login,
				SecretStore.AGENTS,
				org.agentsSecrets,
				managed.manages(Drifty.OrgGroupName.ORG_AGENTS_SECRETS)
		);
		if (org.privateRegistries != null) {
			org.privateRegistries.forEach((name, registry) -> {
				if (ActualPrivateRegistry
						.storesSecret(registry.authType.toString())) {
					add(
							SecretValues.registryKey(login, name),
							managed.manages(
									Drifty.OrgGroupName.ORG_PRIVATE_REGISTRIES
							)
					);
				}
			});
		}
		for (String name : hooksWithSecret(org.webhooks)) {
			add(
					SecretValues.orgWebhookKey(login, name),
					managed.manages(Drifty.OrgGroupName.ORG_WEBHOOKS)
			);
		}
	}

	private void addOrgSecrets(
			String login,
			SecretStore store,
			@Nullable Map<String, Drifty.OrgSecret> secrets,
			boolean written
	) {
		if (secrets != null) {
			secrets.keySet()
					.forEach(
							name -> add(
									SecretValues.orgKey(store, login, name),
									written
							)
					);
		}
	}

	private void addRepository(RepoRef ref, Drifty.Repository repo) {
		// The same narrowing RepositoryChecker.checkOne applies, for the
		// same reason: a repository the config wants archived is compared
		// on `archived` alone, so none of its declared secrets is ever
		// written and demanding a value for one aborts a --fix over work
		// it was never going to do.
		ManagedGroups<Drifty.GroupName> managed = repo.archived
				? ManagedGroups.of(repo.managed)
						.and(RepositoryStateReader.ARCHIVED_ONLY)
				: ManagedGroups.of(repo.managed);
		addSecrets(
				ref,
				SecretStore.ACTIONS,
				repo.actionsSecrets,
				managed.manages(Drifty.GroupName.ACTION_SECRETS)
		);
		addSecrets(
				ref,
				SecretStore.DEPENDABOT,
				repo.dependabotSecrets,
				managed.manages(Drifty.GroupName.DEPENDABOT_SECRETS)
		);
		addSecrets(
				ref,
				SecretStore.CODESPACES,
				repo.codespacesSecrets,
				managed.manages(Drifty.GroupName.CODESPACES_SECRETS)
		);
		addSecrets(
				ref,
				SecretStore.AGENTS,
				repo.agentsSecrets,
				managed.manages(Drifty.GroupName.AGENTS_SECRETS)
		);
		for (String name : hooksWithSecret(repo.webhooks)) {
			add(
					ref,
					SecretValues.webhookKeys(ref, name),
					managed.manages(Drifty.GroupName.WEBHOOKS)
			);
		}
		repo.environments.forEach(
				(env, environment) -> environment.secrets.forEach(
						name -> add(
								ref,
								SecretValues.environmentKeys(ref, env, name),
								managed.manages(
										Drifty.GroupName.ENVIRONMENT_SECRETS
								)
						)
				)
		);
	}

	private void addSecrets(
			RepoRef ref,
			SecretStore store,
			@Nullable List<String> names,
			boolean written
	) {
		if (names != null) {
			names.forEach(
					name -> add(
							ref,
							SecretValues.storeKeys(store, ref, name),
							written
					)
			);
		}
	}

	private void add(RepoRef ref, SecretValues.Keys keys, boolean written) {
		all.add(new Declared(values.key(ref, keys), keys, written));
	}

	private void add(String orgKey, boolean written) {
		all.add(
				new Declared(
						orgKey,
						new SecretValues.Keys(orgKey, orgKey),
						written
				)
		);
	}

	private static List<String> hooksWithSecret(
			Map<String, Drifty.Webhook> webhooks
	) {
		return webhooks.entrySet()
				.stream()
				.filter(entry -> entry.getValue().secret)
				.map(Map.Entry::getKey)
				.toList();
	}

}
