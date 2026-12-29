package io.github.arlol.githubcheck;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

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

	/**
	 * A key for every secret that is the key of no other: the full one where
	 * the short one is.
	 */
	static List<String> distinctKeys(DriftyConfig config) {
		List<Declared> declared = of(
				config,
				new SecretValues(Map.of(), config.sharedRepositoryNames())
		);
		var byShortForm = new HashMap<String, Set<String>>();
		declared.forEach(
				secret -> byShortForm
						.computeIfAbsent(
								secret.keys().shortForm(),
								_ -> new HashSet<>()
						)
						.add(secret.keys().full())
		);
		return declared.stream()
				.map(
						secret -> byShortForm
								.getOrDefault(
										secret.keys().shortForm(),
										Set.of()
								)
								.size() > 1 ? secret.keys().full()
										: secret.key()
				)
				.distinct()
				.toList();
	}

	/**
	 * What in {@code unknownSecrets} does not fit the rest of the config, or
	 * the values given. A typo would otherwise pass for a secret taken care of.
	 */
	static List<String> errors(DriftyConfig config, SecretValues values) {
		List<Declared> declared = of(config, values);
		return config.unknownSecrets()
				.stream()
				.map(key -> error(key, declared, values))
				.filter(Objects::nonNull)
				.toList();
	}

	private static @Nullable String error(
			String listed,
			List<Declared> declared,
			SecretValues values
	) {
		String several = listed + " is the key of several secrets: ";
		String hasValue = listed
				+ " has a value: delete it from unknownSecrets";
		List<Declared> named = declared.stream()
				.filter(secret -> listed.equals(secret.keys().full()))
				.toList();
		// By the full key, since a list may have a secret's name twice.
		var shortOf = new TreeMap<String, Declared>();
		declared.stream()
				.filter(secret -> listed.equals(secret.keys().shortForm()))
				.filter(secret -> !listed.equals(secret.keys().full()))
				.forEach(secret -> shortOf.put(secret.keys().full(), secret));

		if (!named.isEmpty()) {
			if (named.size() > 1) {
				return several
						+ "rename the organization's webhook that is one of them";
			}
			// An organization's key, and a repository org-<org> has it too.
			String other = shortOf.values()
					.stream()
					.filter(secret -> listed.equals(secret.key()))
					.map(secret -> secret.keys().full())
					.collect(Collectors.joining(", "));
			if (!other.isEmpty()) {
				return several + "list " + other
						+ " too, or set its value under that key";
			}
			return values.byKey().containsKey(listed) ? hasValue : null;
		}
		if (shortOf.isEmpty()) {
			return listed
					+ ": the config declares no secret with this key. Correct it, or delete it from unknownSecrets";
		}
		if (shortOf.size() > 1) {
			return several + "write " + String.join(", ", shortOf.keySet())
					+ ", or only those without a value";
		}
		String full = shortOf.firstKey();
		if (values.byKey().containsKey(full)) {
			return listed + " has a value, under " + full
					+ ": delete it from unknownSecrets";
		}
		if (values.isUnknown(full)) {
			return listed + " is there as " + full
					+ " too: delete one of them from unknownSecrets";
		}
		if (!listed.equals(shortOf.firstEntry().getValue().key())) {
			return listed + " does not say which account it is for: write "
					+ full;
		}
		return values.byKey().containsKey(listed)
				? hasValue + ", or if the value is another config's, list "
						+ full + " in its place"
				: null;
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
