package io.github.arlol.githubcheck.state;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.RegistryAddress;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.ResponseCache;
import io.github.arlol.githubcheck.client.SecretStore;

/**
 * Persistent record of what drifty has observed, combining two conceptually
 * unrelated concerns with different durability:
 * <p>
 * <b>Secret baselines</b> are truth drifty cannot recover. GitHub never returns
 * a secret's value, so drifty remembers two fingerprints per secret: the
 * {@code updated_at} timestamp (detects out-of-band changes) and a salted hash
 * of the value it last pushed (detects rotation of the desired value). Losing
 * this record means drifty can no longer detect rotation.
 * <p>
 * <b>Response cache</b> (see {@link #cache} and {@link CacheEntry}) is
 * disposable: it holds {@code ETag} and body pairs to answer 304 responses
 * without re-fetching. This is not an HTTP cache in the usual sense—drifty
 * revalidates every read and ignores {@code max-age}, so an entry is only ever
 * used to fill in a 304 GitHub has just sent. Losing the cache costs one
 * uncached run; nothing drifty depends on goes missing.
 */
@JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.ANY)
public class DriftyState implements ResponseCache {

	/**
	 * @param addressHash of the kind and address of a private registry, null
	 *                    for any other secret
	 */
	public record SecretRecord(
			String updatedAt,
			String valueHash,
			@Nullable String addressHash
	) {

		public SecretRecord(String updatedAt, String valueHash) {
			this(updatedAt, valueHash, null);
		}

	}

	/**
	 * One cached response. {@code lastValidated} is an ISO date rather than a
	 * timestamp because the only question asked of it is how many days old it
	 * is.
	 */
	public record CacheEntry(
			String etag,
			String body,
			@Nullable String link,
			String lastValidated
	) {

		/**
		 * What GitHub puts into the answer for a private repository so that it
		 * can be cloned. drifty never reads it. A quote inside a JSON string is
		 * escaped, so this matches a member and never a text about one.
		 */
		private static final Pattern CLONE_TOKEN = Pattern.compile(
				"(\"temp_clone_token\"\\s*:\\s*)\"(?:[^\"\\\\]|\\\\.)*+\""
		);

		/** Here, because a file an older drifty wrote comes through too. */
		public CacheEntry {
			body = CLONE_TOKEN.matcher(body).replaceAll("$1null");
		}

	}

	@JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.ANY)
	public static class RepoState {

		ConcurrentHashMap<String, SecretRecord> actionSecrets = new ConcurrentHashMap<>();
		ConcurrentHashMap<String, ConcurrentHashMap<String, SecretRecord>> environmentSecrets = new ConcurrentHashMap<>();
		/**
		 * Webhook secrets, keyed by the config's name for the hook. Added
		 * without a version bump, like {@code organizations}.
		 */
		ConcurrentHashMap<String, SecretRecord> webhookSecrets = new ConcurrentHashMap<>();
		/** Added without a version bump, like {@code webhookSecrets}. */
		ConcurrentHashMap<String, SecretRecord> dependabotSecrets = new ConcurrentHashMap<>();
		/** Added without a version bump, like {@code webhookSecrets}. */
		ConcurrentHashMap<String, SecretRecord> codespacesSecrets = new ConcurrentHashMap<>();
		/** Added without a version bump, like {@code webhookSecrets}. */
		ConcurrentHashMap<String, SecretRecord> agentsSecrets = new ConcurrentHashMap<>();
		/** See {@link DriftyState#unknown}. */
		@JsonAnyGetter
		@JsonAnySetter
		Map<String, Object> unknown = new LinkedHashMap<>();

		private ConcurrentHashMap<String, SecretRecord> secrets(
				SecretStore store
		) {
			return switch (store) {
			case ACTIONS -> actionSecrets;
			case DEPENDABOT -> dependabotSecrets;
			case CODESPACES -> codespacesSecrets;
			case AGENTS -> agentsSecrets;
			};
		}

	}

	@JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.ANY)
	public static class OrgState {

		ConcurrentHashMap<String, SecretRecord> actionSecrets = new ConcurrentHashMap<>();
		ConcurrentHashMap<String, SecretRecord> webhookSecrets = new ConcurrentHashMap<>();
		/** Added without a version bump, like {@code webhookSecrets}. */
		ConcurrentHashMap<String, SecretRecord> dependabotSecrets = new ConcurrentHashMap<>();
		/** Added without a version bump, like {@code webhookSecrets}. */
		ConcurrentHashMap<String, SecretRecord> codespacesSecrets = new ConcurrentHashMap<>();
		/** Added without a version bump, like {@code webhookSecrets}. */
		ConcurrentHashMap<String, SecretRecord> agentsSecrets = new ConcurrentHashMap<>();
		/**
		 * The passwords and tokens of private registries, by GitHub's name for
		 * the registry: the config's may move to another address. Added without
		 * a version bump, like {@code webhookSecrets}.
		 */
		ConcurrentHashMap<String, SecretRecord> privateRegistries = new ConcurrentHashMap<>();
		/** See {@link DriftyState#unknown}. */
		@JsonAnyGetter
		@JsonAnySetter
		Map<String, Object> unknown = new LinkedHashMap<>();

		private ConcurrentHashMap<String, SecretRecord> secrets(
				SecretStore store
		) {
			return switch (store) {
			case ACTIONS -> actionSecrets;
			case DEPENDABOT -> dependabotSecrets;
			case CODESPACES -> codespacesSecrets;
			case AGENTS -> agentsSecrets;
			};
		}

	}

	private static final SecureRandom SECURE_RANDOM = new SecureRandom();

	private static final ObjectMapper JSON = new ObjectMapper();
	private static final Pattern PRIVATE_REGISTRIES = Pattern
			.compile("/orgs/[^/]+/private-registries(?![^/?])");

	static final int CURRENT_VERSION = 1;

	int version = CURRENT_VERSION;
	@Nullable
	String salt;
	/**
	 * Keyed by {@code <owner>/<name>}. Files from before the owner was recorded
	 * have the bare name, which {@link #assignOwners} replaces.
	 */
	ConcurrentHashMap<String, RepoState> repositories = new ConcurrentHashMap<>();
	/**
	 * Organization secrets, added without a version bump: a file written before
	 * this simply has no key here, and the reader tolerates unknown properties
	 * in the other direction.
	 */
	ConcurrentHashMap<String, OrgState> organizations = new ConcurrentHashMap<>();
	/**
	 * Bodies behind ETags, keyed by the URL without its host. Added without a
	 * version bump, like {@code organizations}: an older drifty ignores the key
	 * and a newer one treats a file without it as a cold cache.
	 */
	ConcurrentHashMap<String, CacheEntry> cache = new ConcurrentHashMap<>();
	/**
	 * Properties a newer drifty wrote, written back as they were read. A new
	 * section is added without a version bump, and dropping one loses baselines
	 * nothing can recover. Releases before this one do drop them.
	 */
	@JsonAnyGetter
	@JsonAnySetter
	Map<String, Object> unknown = new LinkedHashMap<>();

	/**
	 * Gives the records of an older drifty, which name no owner, to the one
	 * account of the config that has a repository of that name. Where several
	 * do, the record is whichever was pushed last and nothing says which that
	 * was, so it is dropped: kept, it would pass for the remaining account's
	 * once the config names only one. A name the config does not declare stays
	 * as it is.
	 */
	public void assignOwners(Map<String, Set<String>> ownersByRepositoryName) {
		ownersByRepositoryName.forEach((name, owners) -> {
			RepoState ownerless = repositories.remove(name);
			if (ownerless != null && owners.size() == 1) {
				var repo = new RepoRef(owners.iterator().next(), name);
				repositories.putIfAbsent(repo.toString(), ownerless);
			}
		});
	}

	/**
	 * Whether the state holds nothing worth persisting: no secret records, no
	 * cached responses, nothing a newer drifty added. A salt generated during
	 * this run does not count: nothing recorded depends on it yet, so the next
	 * run is free to generate a different one.
	 */
	@JsonIgnore
	public boolean isEmpty() {
		return cache.isEmpty() && unknown.isEmpty()
				&& repositories.values().stream().allMatch(DriftyState::isEmpty)
				&& organizations.values()
						.stream()
						.allMatch(
								orgState -> Arrays.stream(SecretStore.values())
										.allMatch(
												store -> orgState.secrets(store)
														.isEmpty()
										) && orgState.webhookSecrets.isEmpty()
										&& orgState.privateRegistries.isEmpty()
										&& orgState.unknown.isEmpty()
						);
	}

	private static boolean isEmpty(RepoState repoState) {
		return repoState.webhookSecrets.isEmpty()
				&& Arrays.stream(SecretStore.values())
						.allMatch(store -> repoState.secrets(store).isEmpty())
				&& repoState.unknown.isEmpty()
				&& repoState.environmentSecrets.values()
						.stream()
						.allMatch(Map::isEmpty);
	}

	public @Nullable SecretRecord webhookSecretRecord(
			RepoRef repo,
			String name
	) {
		return latest(
				inAnyCase(repositories, repo.toString())
						.map(repoState -> repoState.webhookSecrets.get(name))
		);
	}

	public @Nullable SecretRecord orgWebhookSecretRecord(
			String org,
			String name
	) {
		return latest(
				inAnyCase(organizations, org)
						.map(orgState -> orgState.webhookSecrets.get(name))
		);
	}

	public void recordWebhookSecret(
			RepoRef repo,
			String name,
			String updatedAt,
			String valueHash
	) {
		repoState(repo).webhookSecrets
				.put(name, new SecretRecord(updatedAt, valueHash));
	}

	public void recordOrgWebhookSecret(
			String org,
			String name,
			String updatedAt,
			String valueHash
	) {
		organizations.computeIfAbsent(org, key -> new OrgState()).webhookSecrets
				.put(name, new SecretRecord(updatedAt, valueHash));
	}

	public @Nullable SecretRecord actionSecretRecord(
			RepoRef repo,
			String name
	) {
		return record(actionSecrets(repo), name);
	}

	public @Nullable SecretRecord environmentSecretRecord(
			RepoRef repo,
			String env,
			String name
	) {
		return record(environmentSecrets(repo, env), name);
	}

	public @Nullable SecretRecord orgSecretRecord(
			SecretStore store,
			String org,
			String name
	) {
		return record(orgSecrets(store, org), name);
	}

	public void recordActionSecret(
			RepoRef repo,
			String name,
			String updatedAt,
			String valueHash
	) {
		forgetActionSecret(repo, name);
		repoState(repo).actionSecrets
				.put(name, new SecretRecord(updatedAt, valueHash));
	}

	public void recordEnvironmentSecret(
			RepoRef repo,
			String env,
			String name,
			String updatedAt,
			String valueHash
	) {
		forgetEnvironmentSecret(repo, env, name);
		repoState(repo).environmentSecrets
				.computeIfAbsent(env, key -> new ConcurrentHashMap<>())
				.put(name, new SecretRecord(updatedAt, valueHash));
	}

	public void recordOrgSecret(
			SecretStore store,
			String org,
			String name,
			String updatedAt,
			String valueHash
	) {
		forgetOrgSecret(store, org, name);
		organizations.computeIfAbsent(org, key -> new OrgState())
				.secrets(store)
				.put(name, new SecretRecord(updatedAt, valueHash));
	}

	public @Nullable SecretRecord privateRegistryRecord(
			String org,
			String name
	) {
		return record(privateRegistries(org), name);
	}

	public void recordPrivateRegistry(
			String org,
			String name,
			String updatedAt,
			String valueHash,
			String addressHash
	) {
		forgetPrivateRegistry(org, name);
		organizations
				.computeIfAbsent(org, key -> new OrgState()).privateRegistries
				.put(name, new SecretRecord(updatedAt, valueHash, addressHash));
	}

	/** @param record as {@link #privateRegistryRecord} gave it, or null */
	public void restorePrivateRegistry(
			String org,
			String name,
			@Nullable SecretRecord record
	) {
		forgetPrivateRegistry(org, name);
		if (record != null) {
			organizations.computeIfAbsent(
					org,
					key -> new OrgState()
			).privateRegistries.put(name, record);
		}
	}

	public void forgetPrivateRegistry(String org, String name) {
		forget(privateRegistries(org), name);
	}

	private Stream<Map<String, SecretRecord>> privateRegistries(String org) {
		return inAnyCase(organizations, org)
				.map(orgState -> orgState.privateRegistries);
	}

	public void forgetActionSecret(RepoRef repo, String name) {
		forget(actionSecrets(repo), name);
	}

	public @Nullable SecretRecord secretRecord(
			SecretStore store,
			RepoRef repo,
			String name
	) {
		return record(secrets(store, repo), name);
	}

	public void recordSecret(
			SecretStore store,
			RepoRef repo,
			String name,
			String updatedAt,
			String valueHash
	) {
		forgetSecret(store, repo, name);
		repoState(repo).secrets(store)
				.put(name, new SecretRecord(updatedAt, valueHash));
	}

	public void forgetSecret(SecretStore store, RepoRef repo, String name) {
		forget(secrets(store, repo), name);
	}

	public void forgetEnvironmentSecret(RepoRef repo, String env, String name) {
		forget(environmentSecrets(repo, env), name);
	}

	public void forgetOrgSecret(SecretStore store, String org, String name) {
		forget(orgSecrets(store, org), name);
	}

	private Stream<Map<String, SecretRecord>> actionSecrets(RepoRef repo) {
		return inAnyCase(repositories, repo.toString())
				.map(repoState -> repoState.actionSecrets);
	}

	private Stream<Map<String, SecretRecord>> secrets(
			SecretStore store,
			RepoRef repo
	) {
		return inAnyCase(repositories, repo.toString())
				.map(repoState -> repoState.secrets(store));
	}

	private Stream<Map<String, SecretRecord>> environmentSecrets(
			RepoRef repo,
			String env
	) {
		return inAnyCase(repositories, repo.toString()).flatMap(
				repoState -> inAnyCase(repoState.environmentSecrets, env)
		);
	}

	private Stream<Map<String, SecretRecord>> orgSecrets(
			SecretStore store,
			String org
	) {
		return inAnyCase(organizations, org)
				.map(orgState -> orgState.secrets(store));
	}

	/**
	 * A record has the config's spelling and is asked for in GitHub's, which is
	 * upper case for a secret.
	 */
	private static <V> Stream<V> inAnyCase(
			Map<String, ? extends V> byName,
			String name
	) {
		return byName.entrySet()
				.stream()
				.filter(entry -> Names.same(entry.getKey(), name))
				.map(Map.Entry::getValue);
	}

	private static @Nullable SecretRecord record(
			Stream<Map<String, SecretRecord>> stores,
			String name
	) {
		return latest(stores.flatMap(records -> inAnyCase(records, name)));
	}

	/**
	 * Releases that told spellings apart left a record for each. Only the last
	 * push can be what GitHub has now.
	 */
	private static @Nullable SecretRecord latest(
			Stream<@Nullable SecretRecord> records
	) {
		return records.filter(Objects::nonNull)
				.max(Comparator.comparing(SecretRecord::updatedAt))
				.orElse(null);
	}

	private static void forget(
			Stream<Map<String, SecretRecord>> stores,
			String name
	) {
		stores.forEach(
				records -> records.keySet()
						.removeIf(key -> Names.same(key, name))
		);
	}

	/**
	 * Returns the salted SHA-256 hex of {@code value}, generating the random
	 * salt on first use. The salt defeats rainbow tables and hides equal values
	 * across secrets; it does not make a low-entropy secret uncrackable
	 * offline.
	 */
	public synchronized String hash(String value) {
		if (salt == null) {
			byte[] saltBytes = new byte[16];
			SECURE_RANDOM.nextBytes(saltBytes);
			salt = HexFormat.of().formatHex(saltBytes);
		}
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			digest.update(salt.getBytes(StandardCharsets.UTF_8));
			byte[] hashed = digest
					.digest(value.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(hashed);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("SHA-256 unavailable", e);
		}
	}

	private RepoState repoState(RepoRef repo) {
		return repositories
				.computeIfAbsent(repo.toString(), key -> new RepoState());
	}

	@Override
	public ResponseCache.@Nullable Entry lookup(String key) {
		CacheEntry entry = cache.get(key);
		return entry == null ? null
				: new ResponseCache.Entry(
						entry.etag(),
						entry.body(),
						entry.link()
				);
	}

	@Override
	public void store(
			String key,
			String etag,
			String body,
			@Nullable String link
	) {
		String kept = PRIVATE_REGISTRIES.matcher(key).lookingAt()
				? withoutLogins(body)
				: body;
		if (kept != null) {
			cache.put(key, new CacheEntry(etag, kept, link, today()));
		}
	}

	/**
	 * GitHub shows an address with the login somebody gave in it. Not for every
	 * {@code url}: a webhook's is compared, login and all.
	 *
	 * @return null for what cannot be read, and may then have a login
	 */
	private static @Nullable String withoutLogins(String body) {
		try {
			JsonNode answer = JSON.readTree(body);
			boolean clean = true;
			for (JsonNode registry : answer.findParents("url")) {
				String url = registry.path("url").asText();
				if (RegistryAddress.hasLogin(url)) {
					((ObjectNode) registry)
							.put("url", RegistryAddress.withoutLogin(url));
					clean = false;
				}
			}
			return clean ? body : answer.toString();
		} catch (JsonProcessingException e) {
			return null;
		}
	}

	@Override
	public void confirm(String key) {
		cache.computeIfPresent(
				key,
				(unused, entry) -> new CacheEntry(
						entry.etag(),
						entry.body(),
						entry.link(),
						today()
				)
		);
	}

	@Override
	public void forget(String key) {
		cache.remove(key);
	}

	private static String today() {
		return LocalDate.now().toString();
	}

	/**
	 * Forgets every entry no run has confirmed since {@code cutoff}, and every
	 * entry whose date cannot be read — a stamp drifty cannot parse is one it
	 * cannot age out, so it goes now rather than never.
	 */
	public void pruneCache(LocalDate cutoff) {
		cache.values().removeIf(entry -> validatedBefore(entry, cutoff));
	}

	private static boolean validatedBefore(CacheEntry entry, LocalDate cutoff) {
		try {
			return LocalDate.parse(entry.lastValidated()).isBefore(cutoff);
		} catch (RuntimeException e) {
			return true;
		}
	}

}
