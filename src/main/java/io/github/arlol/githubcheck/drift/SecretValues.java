package io.github.arlol.githubcheck.drift;

import java.util.Map;
import java.util.Set;

import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.SecretStore;

/**
 * The values from {@code DRIFTY_GITHUB_SECRETS}, and the key each repository's
 * secret is looked up under. The {@code --fix} preflight and the drift groups
 * both ask here, so the key one names is the key the other reads.
 * <p>
 * Every secret has a short key, with {@code <repo>-} in it, and a full one with
 * {@code @<owner>/<repo>/}. The full one wins. A name that several accounts use
 * has no short key: it would hand one account's secret to the other.
 * <p>
 * No short or {@code org-} key can read like a full one. Neither a login nor a
 * repository's name can hold {@code @} or a slash, and every short key but
 * those of a {@link SecretStore} and of a private registry has a hyphen before
 * its first slash. A bare {@code <owner>/} would not do: an account may be
 * called {@code dependabot}, and an environment's name may hold a slash.
 *
 * @param byKey       the values as given
 * @param sharedNames the repository names several accounts of the config use
 */
public record SecretValues(
		Map<String, String> byKey,
		Set<String> sharedNames
) {

	public SecretValues {
		byKey = Map.copyOf(byKey);
		sharedNames = Set.copyOf(sharedNames);
	}

	public String actionKey(RepoRef repo, String name) {
		return key(repo, "@" + repo + "/" + name, repo.name() + "-" + name);
	}

	/**
	 * The short key starts with its prefix because {@code <repo>-dependabot-}
	 * is already an environment called {@code dependabot}.
	 */
	public String storeKey(SecretStore store, RepoRef repo, String name) {
		return store == SecretStore.ACTIONS ? actionKey(repo, name)
				: key(
						repo,
						store.path() + "/@" + repo + "/" + name,
						store.path() + "/" + repo.name() + "-" + name
				);
	}

	public String environmentKey(RepoRef repo, String env, String name) {
		return actionKey(repo, env + "-" + name);
	}

	/**
	 * The short key is also that of a secret in an environment called
	 * {@code webhook}; the full one is not.
	 */
	public String webhookKey(RepoRef repo, String name) {
		return key(
				repo,
				"webhook/@" + repo + "/" + name,
				repo.name() + "-webhook-" + name
		);
	}

	/**
	 * An organization's secret. A repository called {@code org-<org>} has the
	 * same short key, and a full one to tell it apart.
	 */
	public static String orgKey(SecretStore store, String org, String name) {
		String key = "org-" + org + "-" + name;
		return store == SecretStore.ACTIONS ? key : store.path() + "/" + key;
	}

	/**
	 * An organization's private registry, by the config's name for it. The
	 * slash after the login, which can hold none, keeps one organization's
	 * password from another's server: with a hyphen, {@code east-npm} of
	 * {@code acme} would read like {@code npm} of {@code acme-east}.
	 */
	public static String registryKey(String org, String name) {
		return "registries/" + org + "/" + name;
	}

	private String key(RepoRef repo, String full, String shortKey) {
		return sharedNames.contains(repo.name()) || byKey.containsKey(full)
				? full
				: shortKey;
	}

}
