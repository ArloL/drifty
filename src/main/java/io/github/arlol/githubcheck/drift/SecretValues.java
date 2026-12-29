package io.github.arlol.githubcheck.drift;

import java.util.Map;
import java.util.Set;

import org.jspecify.annotations.Nullable;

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
 * @param unknown     the keys nobody has the value for
 */
public record SecretValues(
		Map<String, String> byKey,
		Set<String> sharedNames,
		Set<String> unknown
) {

	public SecretValues(Map<String, String> byKey, Set<String> sharedNames) {
		this(byKey, sharedNames, Set.of());
	}

	public SecretValues {
		byKey = Map.copyOf(byKey);
		sharedNames = Set.copyOf(sharedNames);
		unknown = Set.copyOf(unknown);
	}

	@Nullable
	String get(String key) {
		return byKey.get(key);
	}

	/** Whether a write without the value would lose this secret for good. */
	public boolean isUnknown(String key) {
		return unknown.contains(key);
	}

	/** The two forms the key of one secret can have. */
	public record Keys(
			String full,
			String shortForm
	) {
	}

	public String actionKey(RepoRef repo, String name) {
		return storeKey(SecretStore.ACTIONS, repo, name);
	}

	public String storeKey(SecretStore store, RepoRef repo, String name) {
		return key(repo, storeKeys(store, repo, name));
	}

	/**
	 * The short key starts with its prefix because {@code <repo>-dependabot-}
	 * is already an environment called {@code dependabot}.
	 */
	public static Keys storeKeys(SecretStore store, RepoRef repo, String name) {
		String prefix = store == SecretStore.ACTIONS ? "" : store.path() + "/";
		return new Keys(
				prefix + "@" + repo + "/" + name,
				prefix + repo.name() + "-" + name
		);
	}

	public String environmentKey(RepoRef repo, String env, String name) {
		return key(repo, environmentKeys(repo, env, name));
	}

	public static Keys environmentKeys(RepoRef repo, String env, String name) {
		return storeKeys(SecretStore.ACTIONS, repo, env + "-" + name);
	}

	public String webhookKey(RepoRef repo, String name) {
		return key(repo, webhookKeys(repo, name));
	}

	/**
	 * The short key is also that of a secret in an environment called
	 * {@code webhook}; the full one is not.
	 */
	public static Keys webhookKeys(RepoRef repo, String name) {
		return new Keys(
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

	public static String orgWebhookKey(String org, String name) {
		return "org-" + org + "-webhook-" + name;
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

	public String key(RepoRef repo, Keys keys) {
		return sharedNames.contains(repo.name())
				|| byKey.containsKey(keys.full())
				|| unknown.contains(keys.full()) ? keys.full()
						: keys.shortForm();
	}

}
