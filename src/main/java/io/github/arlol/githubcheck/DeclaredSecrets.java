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
	 * @param key           the one in use
	 * @param written       whether {@code --fix} could write it, which it does
	 *                      not in an unmanaged group or in a repository the
	 *                      config wants archived
	 * @param repositoryKey for an organization's secret, the full key of the
	 *                      repository's that has the same short one. Null where
	 *                      the full key can be no other secret's
	 */
	record Declared(
			String key,
			SecretValues.Keys keys,
			boolean written,
			@Nullable String repositoryKey
	) {
	}

	private static final String SEVERAL = " is the key of several secrets: ";
	private static final String RENAME = "in the config, rename an organization's webhook that is one of them";
	private static final String DELETE = "the next step is to delete the line from unknownSecrets, and --fix pushes it";
	private static final String EMPTY = " has an empty value, which would replace the secret: take the key out of DRIFTY_GITHUB_SECRETS until you have the value, and keep the line";

	private final SecretValues values;
	private final List<Declared> all = new ArrayList<>();
	/** What to do about a key whose declaration says there is no secret. */
	private final Map<String, String> withoutSecret = new HashMap<>();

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
		Set<String> ambiguous = ambiguous(declared);
		return declared.stream()
				.map(
						secret -> ambiguous.contains(secret.keys().shortForm())
								? secret.keys().full()
								: secret.key()
				)
				.distinct()
				.toList();
	}

	/**
	 * The keys {@code --fix} needs a value under. Where two secrets share the
	 * short one, each gets its full one, or one value would reach both.
	 */
	static List<String> missing(DriftyConfig config, SecretValues values) {
		List<Declared> declared = of(config, values);
		Set<String> ambiguous = ambiguous(declared);
		return declared.stream()
				.filter(Declared::written)
				.filter(secret -> !values.byKey().containsKey(secret.key()))
				.filter(secret -> !values.isUnknown(secret.key()))
				.map(secret -> {
					if (organizations(secret.key(), declared) > 1) {
						return secret.key() + SEVERAL + RENAME;
					}
					return ambiguous.contains(secret.key())
							? secret.keys().full()
							: secret.key();
				})
				.distinct()
				.toList();
	}

	/** The short keys that several secrets have. */
	private static Set<String> ambiguous(List<Declared> declared) {
		var byShortForm = new HashMap<String, Set<String>>();
		declared.forEach(
				secret -> byShortForm
						.computeIfAbsent(
								secret.keys().shortForm(),
								_ -> new HashSet<>()
						)
						.add(secret.keys().full())
		);
		byShortForm.values().removeIf(full -> full.size() < 2);
		return Set.copyOf(byShortForm.keySet());
	}

	/**
	 * How many organizations' secrets have this key, which has no longer form.
	 */
	private static long organizations(String key, List<Declared> declared) {
		return declared.stream()
				.filter(secret -> secret.repositoryKey() != null)
				.filter(secret -> key.equals(secret.keys().full()))
				.count();
	}

	/**
	 * What to change in {@code unknownSecrets} before drifty can go on: a typo
	 * would pass for a secret taken care of, and a value has to be pushed.
	 * <p>
	 * Whoever does literally as a message says must not end up with another
	 * secret's value pushed over one nobody has the value of. So a line may
	 * only go once it is clear whose value a short key has.
	 */
	static List<String> errors(DriftyConfig config, SecretValues values) {
		var declared = new DeclaredSecrets(values);
		config.organizations().forEach(declared::addOrganization);
		config.forEachRepository(declared::addRepository);
		return config.unknownSecrets()
				.stream()
				.map(declared::error)
				.filter(Objects::nonNull)
				.toList();
	}

	private @Nullable String error(String listed) {
		List<Declared> named = all.stream()
				.filter(secret -> listed.equals(secret.keys().full()))
				.toList();
		// By the full key, since a list may have a secret's name twice.
		var shortOf = new TreeMap<String, Declared>();
		all.stream()
				.filter(secret -> listed.equals(secret.keys().shortForm()))
				.filter(secret -> !listed.equals(secret.keys().full()))
				.forEach(secret -> shortOf.put(secret.keys().full(), secret));

		if (!named.isEmpty()) {
			if (organizations(listed, all) > 1) {
				return listed + SEVERAL + RENAME + ", and list its new key too";
			}
			if (isEmpty(listed)) {
				return listed + EMPTY;
			}
			String repositoryKey = named.getFirst().repositoryKey();
			return repositoryKey == null
					? hasValue(listed) ? listed + " has a value: " + DELETE
							: null
					: organizationError(listed, repositoryKey, shortOf);
		}
		if (shortOf.isEmpty()) {
			return withoutSecret.getOrDefault(
					listed,
					listed + ": the config declares no secret with this key. Correct the key, or declare the secret. Delete the line only if nobody needs the secret any more"
			);
		}
		if (shortOf.size() > 1) {
			String open = shortOf.keySet()
					.stream()
					.filter(full -> !hasValue(full) && !values.isUnknown(full))
					.collect(Collectors.joining(", "));
			return listed + SEVERAL + (open.isEmpty()
					? "each of them is listed or has a value under its full key, so delete the line of "
					: "list " + open
							+ " in its place. A value you have goes under one of these keys, not under ")
					+ listed;
		}
		String full = shortOf.firstKey();
		if (values.isUnknown(full)) {
			return listed + " is there as " + full + " too: delete the line of "
					+ listed;
		}
		if (isEmpty(full)) {
			return full + EMPTY;
		}
		if (hasValue(full)) {
			return listed + " has a value, under " + full + ": " + DELETE;
		}
		if (!listed.equals(shortOf.firstEntry().getValue().key())) {
			return listed + " does not say which account it is for: list "
					+ full + " in its place";
		}
		if (isEmpty(listed)) {
			return listed + EMPTY;
		}
		return hasValue(listed)
				? listed + " has a value. If it is the one of " + full + ", "
						+ DELETE + ". If it is another secret's, list " + full
						+ " in place of " + listed
				: null;
	}

	/**
	 * An organization's key, which a repository called {@code org-<org>} has as
	 * well, in this config or in another one with the same values.
	 */
	private @Nullable String organizationError(
			String listed,
			String repositoryKey,
			Map<String, Declared> shortOf
	) {
		String sharing = shortOf.values()
				.stream()
				.filter(secret -> listed.equals(secret.key()))
				.map(secret -> secret.keys().full())
				.collect(Collectors.joining(", "));
		if (!hasValue(listed)) {
			return sharing.isEmpty() ? null
					: listed + SEVERAL + "keep the line and list " + sharing
							+ " too, or set that one's value under its full key";
		}
		if (!sharing.isEmpty()) {
			return listed
					+ " has a value and is the key of several secrets. If it is the one of "
					+ sharing
					+ ", move it to that key and keep the line. If not, list "
					+ sharing + " too";
		}
		return listed
				+ " has a value. If it is the one of the organization's secret, "
				+ DELETE
				+ ". If it is another secret's, keep the line and move the value to that secret's own key, such as "
				+ (shortOf.isEmpty() ? repositoryKey
						: String.join(" or ", shortOf.keySet()));
	}

	private boolean hasValue(String key) {
		return values.byKey().containsKey(key) && !isEmpty(key);
	}

	private boolean isEmpty(String key) {
		return "".equals(values.byKey().get(key));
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
				String key = SecretValues.registryKey(login, name);
				String authType = registry.authType.toString();
				if (ActualPrivateRegistry.storesSecret(authType)) {
					add(
							key,
							null,
							managed.manages(
									Drifty.OrgGroupName.ORG_PRIVATE_REGISTRIES
							)
					);
				} else {
					withoutSecret.put(
							key,
							key + ": the registry " + name + " of " + login
									+ " is declared with authType = \""
									+ authType
									+ "\", which has no secret. Declare the authType GitHub has and keep the line"
					);
				}
			});
		}
		org.webhooks.forEach((name, hook) -> {
			String key = SecretValues.orgWebhookKey(login, name);
			if (hook.secret) {
				add(
						key,
						SecretValues.webhookKeys(namesake(login), name).full(),
						managed.manages(Drifty.OrgGroupName.ORG_WEBHOOKS)
				);
			} else {
				hookWithoutSecret(key, name, login);
			}
		});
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
									SecretValues
											.storeKeys(
													store,
													namesake(login),
													name
											)
											.full(),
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
		repo.webhooks.forEach((name, hook) -> {
			SecretValues.Keys keys = SecretValues.webhookKeys(ref, name);
			if (hook.secret) {
				add(ref, keys, managed.manages(Drifty.GroupName.WEBHOOKS));
			} else {
				hookWithoutSecret(keys.full(), name, ref.toString());
				hookWithoutSecret(keys.shortForm(), name, ref.toString());
			}
		});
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
		all.add(new Declared(values.key(ref, keys), keys, written, null));
	}

	private void add(
			String orgKey,
			@Nullable String repositoryKey,
			boolean written
	) {
		all.add(
				new Declared(
						orgKey,
						new SecretValues.Keys(orgKey, orgKey),
						written,
						repositoryKey
				)
		);
	}

	/** The repository whose short keys read like the organization's. */
	private static RepoRef namesake(String login) {
		return new RepoRef("<owner>", "org-" + login);
	}

	private void hookWithoutSecret(String key, String name, String of) {
		withoutSecret.merge(
				key,
				key + ": the webhook " + name + " of " + of
						+ " is declared without \"secret = true\". Add that and keep the line: without both, --fix removes the secret",
				(one, other) -> one + ". Or "
						+ other.substring(key.length() + 2)
						+ ". Add it to each that has a secret on GitHub"
		);
	}

}
