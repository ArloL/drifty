package io.github.arlol.githubcheck.drift;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.PklTypes;
import io.github.arlol.githubcheck.actual.ActualPrivateRegistry;
import io.github.arlol.githubcheck.actual.PrivateRegistryAddresses;
import io.github.arlol.githubcheck.actual.PrivateRegistryAddresses.Address;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.OutcomeUnknownException;
import io.github.arlol.githubcheck.client.PrivateRegistryCreateRequest;
import io.github.arlol.githubcheck.client.PrivateRegistryResponse;
import io.github.arlol.githubcheck.client.PrivateRegistrySecretUpdateRequest;
import io.github.arlol.githubcheck.client.PrivateRegistryUpdateRequest;
import io.github.arlol.githubcheck.client.SecretRequest;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;

/**
 * An organization's private package registries, matched by kind and address:
 * GitHub makes up the names. It also takes one address twice, and such doubles
 * are only reported.
 * <p>
 * GitHub keeps the password or token whatever else a PATCH changes, so a new
 * address would hand it to another server. A declared address GitHub does not
 * have is therefore a new registry, and no update carries one. What is stored
 * is compared through the state file, as {@link OrgSecretsDriftGroup} does, and
 * goes along with every update.
 * <p>
 * An undeclared registry is deleted only if drifty wrote its password or token,
 * see {@link ExtraSecret}, and after its replacement is there. One with a login
 * that has no secret is reported: nothing says that drifty created it.
 * <p>
 * Where somebody moved a registry, the declared one is created again with the
 * same value: a value that has leaked is no safer unwritten, and the report
 * stays until the moved registry is gone.
 */
public class OrgPrivateRegistriesDriftGroup
		extends DriftGroup<Drifty.OrgGroupName> {

	private static final String ITS_SECRET = "its password or token";

	private final @Nullable Map<String, Drifty.PrivateRegistry> desired;
	/**
	 * In place of GitHub's {@code updated_at} while a write is under way. It
	 * equals none, so the next run writes again if the answer got lost. What
	 * {@link #broughtAlong} says until then follows it.
	 */
	private static final String UNCONFIRMED = "unconfirmed ";

	private final @Nullable Reading<List<ActualPrivateRegistry>> actual;
	private final Map<String, Long> repositoryIds;
	private final SecretValues secretValues;
	private final DriftyState state;
	private final GitHubClient client;
	private final String org;

	/**
	 * @param desired null where the config does not declare them, which is not
	 *                the same as none
	 * @param actual  null where nobody asked GitHub for that reason
	 */
	public OrgPrivateRegistriesDriftGroup(
			@Nullable Map<String, Drifty.PrivateRegistry> desired,
			@Nullable Reading<List<ActualPrivateRegistry>> actual,
			Map<String, Long> repositoryIds,
			SecretValues secretValues,
			DriftyState state,
			GitHubClient client,
			String org
	) {
		this.desired = desired == null ? null
				: Collections.unmodifiableMap(new LinkedHashMap<>(desired));
		this.actual = actual;
		this.repositoryIds = Names.map(repositoryIds);
		this.secretValues = secretValues;
		this.state = state;
		this.client = client;
		this.org = org;
	}

	@Override
	public Drifty.OrgGroupName name() {
		return Drifty.OrgGroupName.ORG_PRIVATE_REGISTRIES;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		var wanted = desired;
		if (wanted == null || actual == null) {
			return List.of();
		}
		return actual
				.fold(
						got -> compare(
								wanted,
								PrivateRegistryAddresses.of(got)
						),
						reason -> List
								.of(
										DriftFix.reported(
												new DriftItem.Unavailable(
														"",
														new TreeSet<>(
																wanted.keySet()
														),
														reason
												),
												reason
										)
								)
				);
	}

	private List<DriftFix> compare(
			Map<String, Drifty.PrivateRegistry> wanted,
			PrivateRegistryAddresses got
	) {
		var fixes = new ArrayList<DriftFix>();
		var missing = new ArrayList<Drifty.PrivateRegistry>();
		var extra = new LinkedHashMap<>(got.registries());
		wanted.values().forEach(registry -> extra.remove(address(registry)));
		wanted.forEach((name, registry) -> {
			var there = got.at(address(registry));
			if (there.size() > 1) {
				fixes.add(
						doubled(
								name,
								there,
								true,
								one -> broughtAlong(name, one)
						).holdingDeletions()
				);
			} else if (there.isEmpty()) {
				var respelled = extra.keySet()
						.stream()
						.filter(address -> samePlace(address, registry))
						.findFirst()
						.orElse(null);
				if (respelled == null && isUnknown(name, registry)) {
					fixes.add(
							UnknownSecret
									.missing(
											name,
											SecretValues.registryKey(org, name)
									)
									.holdingDeletions()
					);
				} else if (respelled == null) {
					missing.add(registry);
					fixes.add(missing(name, registry));
				} else {
					var others = Objects.requireNonNull(
							extra.remove(respelled),
							"one of its keys"
					);
					fixes.addAll(broughtAlong(name, others));
					fixes.add(respelled(name, registry, others.getFirst()));
				}
			} else {
				fixes.addAll(broughtAlong(name, there));
				fixes.addAll(changes(name, registry, there.getFirst()));
			}
		});
		var deletions = new ArrayList<DriftFix>();
		for (var there : extra.values()) {
			DriftFix fix = there.size() > 1 ? doubled(
					there.getFirst().label(),
					there,
					false,
					one -> moved(one) ? ITS_SECRET : null
			) : extra(there.getFirst());
			(fix.actionable() ? deletions : fixes).add(fix);
			if (fix.actionable()
					&& losesRepositories(there.getFirst(), missing)) {
				fixes.add(losing(there.getFirst()));
			}
		}
		return deletingLast(fixes, deletions);
	}

	private boolean isUnknown(String name, Drifty.PrivateRegistry wanted) {
		return ActualPrivateRegistry.storesSecret(wanted.authType.toString())
				&& secretValues.isUnknown(SecretValues.registryKey(org, name));
	}

	@Override
	protected List<UnknownSecret> unknownSecrets() {
		var wanted = desired;
		if (wanted == null || actual == null) {
			return List.of();
		}
		return actual.fold(got -> {
			var addresses = PrivateRegistryAddresses.of(got);
			var unknown = new ArrayList<UnknownSecret>();
			wanted.forEach((name, registry) -> {
				var there = addresses.at(address(registry));
				if (isUnknown(name, registry) && there.size() == 1
						&& there.getFirst().storesSecret()) {
					unknown.add(
							new UnknownSecret(
									SecretValues.registryKey(org, name),
									there.getFirst().updatedAt()
							)
					);
				}
			});
			return unknown;
		}, _ -> List.of());
	}

	/** Whether one of the new registries takes its place, for fewer. */
	private static boolean losesRepositories(
			ActualPrivateRegistry there,
			List<Drifty.PrivateRegistry> missing
	) {
		return !there.unseenRepositoryIds().isEmpty() && missing.stream()
				.anyMatch(
						registry -> registry.type.toString()
								.equals(there.type())
								&& registry.visibility != Drifty.SecretVisibility.ALL
				);
	}

	private static DriftFix losing(ActualPrivateRegistry there) {
		String reason = "GitHub shares " + there.name()
				+ " with repository ids " + there.unseenRepositoryIds()
				+ " too, which are not among the repositories this token can see: they lose it when --fix deletes it";
		return DriftFix.failed(
				new DriftItem.OutOfReach(
						there.label() + ".selected_repositories",
						reason
				),
				reason
		);
	}

	private static Address address(Drifty.PrivateRegistry registry) {
		return new Address(registry.type.toString(), registry.url);
	}

	/**
	 * Whether two spellings lead to one place. Creating the second would add a
	 * registry on every run, should GitHub be what changes the spelling.
	 */
	private static boolean samePlace(
			Address address,
			Drifty.PrivateRegistry registry
	) {
		return address.url() != null
				&& address.type().equals(registry.type.toString())
				&& folded(address.url()).equals(folded(registry.url));
	}

	private static String folded(String url) {
		String folded = url;
		try {
			var uri = new URI(url);
			if (uri.getScheme() != null && uri.getHost() != null
					&& uri.getRawUserInfo() == null) {
				String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
				boolean usual = uri.getPort() == -1
						|| "https".equals(scheme) && uri.getPort() == 443
						|| "http".equals(scheme) && uri.getPort() == 80;
				folded = scheme + "://" + uri.getHost().toLowerCase(Locale.ROOT)
						+ (usual ? "" : ":" + uri.getPort()) + uri.getRawPath()
						+ (uri.getRawQuery() == null ? ""
								: "?" + uri.getRawQuery());
			}
		} catch (URISyntaxException e) {
			// Spelled the same is then the same, and nothing else.
		}
		return folded.replaceFirst("/+$", "");
	}

	/**
	 * @param declared whether the config names it, and so waits for somebody
	 * @param leaked   what one of them was given that is not meant for the
	 *                 address, or null
	 */
	private static DriftFix doubled(
			String path,
			List<ActualPrivateRegistry> there,
			boolean declared,
			Function<ActualPrivateRegistry, @Nullable String> leaked
	) {
		String reason = "GitHub has "
				+ there.stream()
						.map(ActualPrivateRegistry::name)
						.sorted()
						.toList()
				+ " with this type and address, and drifty cannot tell which one is meant: delete all but one there"
				+ there.stream().map(registry -> {
					String value = leaked.apply(registry);
					return value == null ? ""
							: "; " + mayHaveGone(registry, value);
				}).sorted().collect(Collectors.joining());
		var item = new DriftItem.OutOfReach(path, reason);
		return declared || there.stream().map(leaked).anyMatch(Objects::nonNull)
				? DriftFix.failed(item, reason)
				: DriftFix.reported(item, reason);
	}

	private static DriftFix respelled(
			String name,
			Drifty.PrivateRegistry registry,
			ActualPrivateRegistry there
	) {
		return DriftFix.failed(
				new DriftItem.FieldMismatch(
						name + ".url",
						registry.url,
						there.url()
				),
				"drifty does not change an address: write it in the config as GitHub has it for "
						+ there.name()
		).holdingDeletions();
	}

	private DriftFix extra(ActualPrivateRegistry there) {
		var item = new DriftItem.SectionExtra(there.label(), there.name());
		if (moved(there)) {
			String reason = mayHaveGone(there, ITS_SECRET)
					+ " and delete the registry";
			return DriftFix.failed(
					new DriftItem.OutOfReach(there.label(), reason),
					reason
			);
		}
		String type = formerType(there);
		if (type != null) {
			String reason = typeChanged(there.name(), type, there.type())
					+ " after drifty wrote " + ITS_SECRET
					+ ", so drifty does not delete it";
			return DriftFix.reported(
					new DriftItem.OutOfReach(there.label(), reason),
					reason
			);
		}
		if (!there.storesSecret()) {
			return DriftFix.reported(
					item,
					"drifty does not delete a registry whose login has no secret: it cannot tell who created it"
			);
		}
		return ExtraSecret.fix(
				item,
				state.privateRegistryRecord(org, there.name()),
				there.updatedAt(),
				() -> {
					requireUnmoved(there);
					client.deleteOrgPrivateRegistry(org, there.name());
					state.forgetPrivateRegistry(org, there.name());
				}
		);
	}

	/**
	 * Its name is all that a deletion goes by, so its address is read again.
	 */
	private void requireUnmoved(ActualPrivateRegistry there) {
		var now = read(there.name());
		String change = change(
				there.type(),
				there.url(),
				there.authType(),
				now
		);
		if (change != null) {
			throw new GitHubApiException(
					change + " since drifty read it, so it was not deleted"
							+ (sameUrl(there.url(), now.url()) ? ""
									: "; " + ITS_SECRET + " may have gone to "
											+ now.label()
											+ ": replace it at its source")
			);
		}
	}

	/** Whether GitHub took the value drifty wrote along to another address. */
	private boolean moved(ActualPrivateRegistry there) {
		String recorded = recordedAddress(there);
		return recorded != null && formerType(there) == null
				&& (!recorded.equals(addressHash(there.type(), there.url()))
						|| unconfirmedMove(there) != null);
	}

	/**
	 * What had come along to this address before a write there that nobody
	 * confirmed, or null.
	 */
	private @Nullable String unconfirmedMove(ActualPrivateRegistry there) {
		var record = state.privateRegistryRecord(org, there.name());
		return record != null && record.updatedAt().startsWith(UNCONFIRMED)
				&& record.updatedAt().length() > UNCONFIRMED.length()
				&& addressHash(there.type(), there.url())
						.equals(record.addressHash())
								? record.updatedAt()
										.substring(UNCONFIRMED.length())
								: null;
	}

	private @Nullable String recordedAddress(ActualPrivateRegistry there) {
		var record = state.privateRegistryRecord(org, there.name());
		return record == null ? null : record.addressHash();
	}

	/**
	 * The type it had when drifty wrote its value, or null if that is not what
	 * changed. The same server has the value then.
	 */
	private @Nullable String formerType(ActualPrivateRegistry there) {
		String recorded = recordedAddress(there);
		return recorded == null ? null
				: Arrays.stream(Drifty.PrivateRegistryType.values())
						.map(Drifty.PrivateRegistryType::toString)
						.filter(type -> !type.equals(there.type()))
						.filter(
								type -> recorded
										.equals(addressHash(type, there.url()))
						)
						.findFirst()
						.orElse(null);
	}

	private static String typeChanged(String name, String from, String to) {
		return "somebody changed the type of " + name + " from " + from + " to "
				+ to;
	}

	private static String mayHaveGone(
			ActualPrivateRegistry there,
			String value
	) {
		return "somebody gave " + there.name()
				+ " another address after drifty wrote " + value
				+ ", which may have gone to this address: replace it at its source";
	}

	/**
	 * What went along to the address of a declared registry, or null if that is
	 * the value declared for it.
	 */
	private @Nullable String broughtAlong(
			String name,
			ActualPrivateRegistry there
	) {
		var record = state.privateRegistryRecord(org, there.name());
		// The record of an unknown secret says nothing about it, and stays for
		// the day somebody has the value.
		if (record == null || desired == null || !moved(there) || secretValues
				.isUnknown(SecretValues.registryKey(org, name))) {
			return null;
		}
		String before = unconfirmedMove(there);
		if (before != null) {
			return before;
		}
		var keys = desired.entrySet()
				.stream()
				.filter(
						other -> ActualPrivateRegistry.storesSecret(
								other.getValue().authType.toString()
						)
				)
				.map(Map.Entry::getKey)
				.map(other -> SecretValues.registryKey(org, other))
				.filter(key -> {
					String value = secretValues.get(key);
					return value != null
							&& record.valueHash().equals(state.hash(value));
				})
				.toList();
		if (keys.contains(SecretValues.registryKey(org, name))) {
			return null;
		}
		return keys.isEmpty() ? ITS_SECRET
				: "the value under " + keys.getFirst();
	}

	/** Said in the run that writes over the record, or nobody would know. */
	private List<DriftFix> broughtAlong(
			String name,
			List<ActualPrivateRegistry> registries
	) {
		var fixes = new ArrayList<DriftFix>();
		for (var there : registries) {
			String value = broughtAlong(name, there);
			if (value != null) {
				String reason = mayHaveGone(there, value);
				fixes.add(
						DriftFix.failed(
								new DriftItem.OutOfReach(name + ".url", reason),
								reason
						)
				);
			}
		}
		return fixes;
	}

	private DriftFix missing(String name, Drifty.PrivateRegistry registry) {
		List<DriftItem> items = List.of(new DriftItem.SectionMissing(name));
		return new DriftFix(items, () -> create(name, registry, items));
	}

	private List<DriftFix> changes(
			String name,
			Drifty.PrivateRegistry wanted,
			ActualPrivateRegistry there
	) {
		var differences = differences(name, wanted, there);
		String key = SecretValues.registryKey(org, name);
		boolean unknown = isUnknown(name, wanted);
		if (!wanted.authType.toString().equals(there.authType())) {
			var items = new ArrayList<DriftItem>();
			items.add(
					new DriftItem.FieldMismatch(
							name + ".auth_type",
							wanted.authType,
							there.authType()
					)
			);
			items.addAll(differences);
			return List.of(
					DriftFix.reported(
							items,
							unknown ? "GitHub cannot change how a registry logs in, and drifty cannot create it again: it "
									+ UnknownSecret.needsValue(key)
									: "GitHub cannot change how a registry logs in: delete "
											+ there.name()
											+ " there, and --fix creates it as declared"
					).holdingDeletions()
			);
		}
		var fixes = new ArrayList<DriftFix>();
		var writable = new ArrayList<DriftItem>();
		if (unknown) {
			if (!differences.isEmpty()) {
				fixes.add(
						UnknownSecret.leftAlone(differences, key)
								.holdingDeletions()
				);
			}
		} else if (there.storesSecret()) {
			writable.addAll(secretDrift(name, there));
			writable.addAll(differences);
		} else {
			for (DriftItem item : differences) {
				if (item instanceof DriftItem.FieldMismatch mismatch
						&& mismatch.wanted() == null) {
					fixes.add(
							DriftFix.reported(
									item,
									"GitHub has no way to unset this: delete "
											+ there.name()
											+ " there, and --fix creates it as declared"
							)
					);
				} else {
					writable.add(item);
				}
			}
		}
		if (!there.unseenRepositoryIds().isEmpty()
				&& wanted.visibility == Drifty.SecretVisibility.SELECTED) {
			String reason = "GitHub shares it with repository ids "
					+ there.unseenRepositoryIds()
					+ " too, which are not among the repositories this token can see: drifty leaves them on the list";
			fixes.add(
					DriftFix.reported(
							new DriftItem.OutOfReach(
									name + ".selected_repositories",
									reason
							),
							reason
					)
			);
		}
		if (!writable.isEmpty()) {
			fixes.add(
					new DriftFix(
							writable,
							() -> update(name, wanted, there.name(), writable)
					)
			);
		}
		return fixes;
	}

	private List<DriftItem> secretDrift(
			String name,
			ActualPrivateRegistry there
	) {
		String path = name + ".secret";
		var record = state.privateRegistryRecord(org, there.name());
		if (record == null || record.updatedAt().startsWith(UNCONFIRMED)) {
			return List.of(new DriftItem.SecretMissingBaseline(path));
		}
		if (!record.updatedAt().equals(there.updatedAt())) {
			return List.of(
					new DriftItem.SecretChanged(
							path,
							record.updatedAt(),
							there.updatedAt()
					)
			);
		}
		String value = secretValues.get(SecretValues.registryKey(org, name));
		return value == null || record.valueHash().equals(state.hash(value))
				? List.of()
				: List.of(new DriftItem.SecretValueChanged(path));
	}

	/** All but the kind, the address, the kind of login and the secret. */
	private static List<DriftItem> differences(
			String name,
			Drifty.PrivateRegistry wanted,
			ActualPrivateRegistry there
	) {
		var items = new ArrayList<DriftItem>(
				combine(
						compare(
								name + ".username",
								wanted.username,
								there.username()
						),
						compare(
								name + ".replaces_base",
								wanted.replacesBase,
								there.replacesBase()
						),
						compare(
								name + ".visibility",
								PklTypes.secretVisibility(wanted.visibility),
								there.visibility()
						),
						compareNames(
								name + ".selected_repositories",
								wanted.selectedRepositories,
								there.selectedRepositories()
						)
				)
		);
		var login = login(wanted);
		if (!there.login().containsKey("apiHost")) {
			login.remove("apiHost", ActualPrivateRegistry.DEFAULT_API_HOST);
		}
		var fields = new TreeSet<>(login.keySet());
		fields.addAll(there.login().keySet());
		for (String field : fields) {
			items.addAll(
					compare(
							name + "."
									+ field.replaceAll("([A-Z])", "_$1")
											.toLowerCase(Locale.ROOT),
							login.get(field),
							there.login().get(field)
					)
			);
		}
		return items;
	}

	/** {@link ActualPrivateRegistry#login}, as declared. */
	private static Map<String, String> login(Drifty.PrivateRegistry wanted) {
		var login = new HashMap<String, @Nullable String>();
		login.put("tenantId", wanted.tenantId);
		login.put("clientId", wanted.clientId);
		login.put("awsRegion", wanted.awsRegion);
		login.put("accountId", wanted.accountId);
		login.put("roleName", wanted.roleName);
		login.put("domain", wanted.domain);
		login.put("domainOwner", wanted.domainOwner);
		login.put("jfrogOidcProviderName", wanted.jfrogOidcProviderName);
		login.put("audience", wanted.audience);
		login.put("identityMappingName", wanted.identityMappingName);
		login.put("namespace", wanted.namespace);
		login.put("serviceSlug", wanted.serviceSlug);
		login.put("apiHost", wanted.apiHost);
		login.put("workloadIdentityProvider", wanted.workloadIdentityProvider);
		login.put("serviceAccount", wanted.serviceAccount);
		var given = new HashMap<String, String>();
		login.forEach((field, value) -> {
			if (value != null) {
				given.put(field, value);
			}
		});
		return given;
	}

	private FixResult create(
			String name,
			Drifty.PrivateRegistry wanted,
			List<DriftItem> items
	) {
		boolean secret = ActualPrivateRegistry
				.storesSecret(wanted.authType.toString());
		String value = secret
				? secretValues.get(SecretValues.registryKey(org, name))
				: null;
		String obstacle = obstacle(name, wanted, secret, value);
		if (obstacle != null) {
			return unfixAll(items, obstacle);
		}
		SecretRequest sealed = value == null ? null
				: client.encryptForPrivateRegistry(org, value);
		PrivateRegistryResponse answer;
		try {
			answer = client.createOrgPrivateRegistry(
					org,
					new PrivateRegistryCreateRequest(
							PklTypes.privateRegistryType(wanted.type),
							wanted.url,
							PklTypes.privateRegistryAuthType(wanted.authType),
							wanted.username,
							sealed == null ? null : sealed.encryptedValue(),
							sealed == null ? null : sealed.keyId(),
							wanted.replacesBase,
							PklTypes.secretVisibility(wanted.visibility),
							ids(wanted, List.of()),
							wanted.tenantId,
							wanted.clientId,
							wanted.awsRegion,
							wanted.accountId,
							wanted.roleName,
							wanted.domain,
							wanted.domainOwner,
							wanted.jfrogOidcProviderName,
							wanted.audience,
							wanted.identityMappingName,
							wanted.namespace,
							wanted.serviceSlug,
							wanted.apiHost,
							wanted.workloadIdentityProvider,
							wanted.serviceAccount
					)
			);
		} catch (OutcomeUnknownException e) {
			return unfixAll(
					items,
					e.getMessage() + ". GitHub may have created it all the same"
							+ (value == null ? ""
									: ", with the value under " + SecretValues
											.registryKey(org, name))
			);
		}
		var created = ActualTypes.privateRegistry(answer, repositoryNames());
		if (value != null) {
			record(created, value);
		}
		var left = new ArrayList<>(
				combine(
						compare(name + ".url", wanted.url, created.url()),
						compare(
								name + ".auth_type",
								wanted.authType.toString(),
								created.authType()
						)
				)
		);
		left.addAll(differences(name, wanted, created));
		return left.isEmpty() ? FixResult.success()
				: unfixAll(
						items,
						"GitHub created it as " + created.name()
								+ ", but not as declared: "
								+ String.join("; ", DriftFixer.render(left))
				);
	}

	/**
	 * @param there GitHub's name for the registry. It may have gone to another
	 *              address since drifty read it, so that is asked again first.
	 */
	private FixResult update(
			String name,
			Drifty.PrivateRegistry wanted,
			String there,
			List<DriftItem> items
	) {
		boolean secret = ActualPrivateRegistry
				.storesSecret(wanted.authType.toString());
		String value = secret
				? secretValues.get(SecretValues.registryKey(org, name))
				: null;
		String obstacle = obstacle(name, wanted, secret, value);
		if (obstacle != null) {
			return unfixAll(items, obstacle);
		}
		var before = read(there);
		String change = change(wanted, before);
		if (change != null) {
			return unfixAll(
					items,
					change + " since drifty read it, so nothing was written"
			);
		}
		if (value == null) {
			client.updateOrgPrivateRegistry(
					org,
					there,
					new PrivateRegistryUpdateRequest(
							wanted.username,
							wanted.replacesBase,
							PklTypes.secretVisibility(wanted.visibility),
							ids(wanted, before.unseenRepositoryIds()),
							wanted.tenantId,
							wanted.clientId,
							wanted.awsRegion,
							wanted.accountId,
							wanted.roleName,
							wanted.domain,
							wanted.domainOwner,
							wanted.jfrogOidcProviderName,
							wanted.audience,
							wanted.identityMappingName,
							wanted.namespace,
							wanted.serviceSlug,
							wanted.apiHost,
							wanted.workloadIdentityProvider,
							wanted.serviceAccount
					)
			);
		} else {
			SecretRequest sealed = client.encryptForPrivateRegistry(org, value);
			// First, as the answer may get lost after the value has arrived.
			var recorded = state.privateRegistryRecord(org, there);
			record(
					before,
					UNCONFIRMED + Objects
							.requireNonNullElse(broughtAlong(name, before), ""),
					value
			);
			try {
				client.updateOrgPrivateRegistry(
						org,
						there,
						new PrivateRegistrySecretUpdateRequest(
								wanted.username,
								sealed.encryptedValue(),
								sealed.keyId(),
								wanted.replacesBase,
								PklTypes.secretVisibility(wanted.visibility),
								ids(wanted, before.unseenRepositoryIds())
						)
				);
			} catch (OutcomeUnknownException e) {
				throw e;
			} catch (GitHubApiException e) {
				state.restorePrivateRegistry(org, there, recorded);
				throw e;
			}
		}
		var after = read(there);
		change = change(wanted, after);
		if (change != null) {
			// The record stays as it is, so the next run says it too.
			return unfixAll(
					items,
					change + " during the write" + (value == null
							|| sameUrl(before.url(), after.url())
									? ""
									: ", so the value under "
											+ SecretValues
													.registryKey(org, name)
											+ " may have gone to "
											+ after.label() + ": replace it")
			);
		}
		if (value != null) {
			record(after, value);
		}
		var left = new HashSet<String>();
		differences(name, wanted, after).forEach(item -> left.add(item.path()));
		return new FixResult(
				items.stream()
						.filter(item -> left.contains(item.path()))
						.map(
								item -> new FixResult.Unfixed(
										item,
										"GitHub accepted the change but did not apply it"
								)
						)
						.toList()
		);
	}

	/** What keeps drifty from writing, found before the first request. */
	private @Nullable String obstacle(
			String name,
			Drifty.PrivateRegistry wanted,
			boolean secret,
			@Nullable String value
	) {
		if (secret && value == null) {
			return "no value for " + SecretValues.registryKey(org, name)
					+ " in DRIFTY_GITHUB_SECRETS";
		}
		// GitHub takes any id, so a name that has none must not get past here.
		return wanted.selectedRepositories.stream()
				.filter(repository -> !repositoryIds.containsKey(repository))
				.findFirst()
				.map(repository -> "no repository " + repository + " in " + org)
				.orElse(null);
	}

	/** Null for a visibility that takes none. */
	private @Nullable List<Long> ids(
			Drifty.PrivateRegistry wanted,
			List<Long> unseen
	) {
		if (wanted.visibility != Drifty.SecretVisibility.SELECTED) {
			return null;
		}
		var ids = new ArrayList<Long>();
		for (String repository : wanted.selectedRepositories) {
			ids.add(
					Objects.requireNonNull(
							repositoryIds.get(repository),
							"obstacle() has looked"
					)
			);
		}
		ids.addAll(unseen);
		return ids;
	}

	private ActualPrivateRegistry read(String there) {
		return ActualTypes.privateRegistry(
				client.getOrgPrivateRegistry(org, there),
				repositoryNames()
		);
	}

	private Map<Long, String> repositoryNames() {
		var names = new HashMap<Long, String>();
		repositoryIds.forEach((name, id) -> names.put(id, name));
		return names;
	}

	private static @Nullable String change(
			Drifty.PrivateRegistry wanted,
			ActualPrivateRegistry there
	) {
		return change(
				wanted.type.toString(),
				wanted.url,
				wanted.authType.toString(),
				there
		);
	}

	/** What somebody has changed that no request of drifty's does, or null. */
	private static @Nullable String change(
			String type,
			@Nullable String url,
			String authType,
			ActualPrivateRegistry there
	) {
		if (!Objects.equals(url, there.url())) {
			return "somebody gave " + there.name() + " another address";
		}
		if (!type.equals(there.type())) {
			return typeChanged(there.name(), type, there.type());
		}
		return authType.equals(there.authType()) ? null
				: "somebody changed the login of " + there.name() + " from "
						+ authType + " to " + there.authType();
	}

	private static boolean sameUrl(@Nullable String a, @Nullable String b) {
		return Objects.equals(a, b)
				|| a != null && b != null && folded(a).equals(folded(b));
	}

	private void record(ActualPrivateRegistry there, String value) {
		record(there, there.updatedAt(), value);
	}

	private void record(
			ActualPrivateRegistry there,
			String updatedAt,
			String value
	) {
		state.recordPrivateRegistry(
				org,
				there.name(),
				updatedAt,
				state.hash(value),
				addressHash(there.type(), there.url())
		);
	}

	/** The same for every spelling that leads to one place. */
	private String addressHash(String type, @Nullable String url) {
		return state.hash(type + " " + (url == null ? "" : folded(url)));
	}

	private static FixResult unfixAll(List<DriftItem> items, String reason) {
		return new FixResult(FixResult.Unfixed.together(items, reason));
	}

}
