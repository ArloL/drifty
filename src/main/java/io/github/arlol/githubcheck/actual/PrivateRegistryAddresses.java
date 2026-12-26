package io.github.arlol.githubcheck.actual;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * An organization's private registries by kind and address, which is all that
 * says which is which: GitHub makes up the names, and takes one address twice.
 */
public record PrivateRegistryAddresses(
		Map<Address, List<ActualPrivateRegistry>> registries
) {

	public PrivateRegistryAddresses {
		registries = Collections
				.unmodifiableMap(new LinkedHashMap<>(registries));
	}

	/**
	 * @param name GitHub's, where the address has a login in it: {@code ***}
	 *             hides whether two of them are the same
	 */
	public record Address(
			String type,
			@Nullable String url,
			@Nullable String name
	) {

		public Address(String type, @Nullable String url) {
			this(type, url, null);
		}

	}

	public static PrivateRegistryAddresses of(
			List<ActualPrivateRegistry> registries
	) {
		return new PrivateRegistryAddresses(
				registries.stream()
						.collect(
								Collectors.groupingBy(
										PrivateRegistryAddresses::address,
										LinkedHashMap::new,
										Collectors.toList()
								)
						)
		);
	}

	private static Address address(ActualPrivateRegistry registry) {
		return new Address(
				registry.type(),
				registry.url(),
				registry.hasLoginInUrl() ? registry.name() : null
		);
	}

	public List<ActualPrivateRegistry> at(Address address) {
		return registries.getOrDefault(address, List.of());
	}

	/** Why the schema would refuse an entry for it, or null. */
	public @Nullable String undeclarable(ActualPrivateRegistry registry) {
		if (!known(registry.type(), Drifty.PrivateRegistryType.values())) {
			return "drifty does not know the kind of " + registry.name() + ", "
					+ registry.type();
		}
		if (!known(
				registry.authType(),
				Drifty.PrivateRegistryAuthType.values()
		)) {
			return "drifty does not know the login of " + registry.name() + ", "
					+ registry.authType();
		}
		String url = registry.url();
		if (url == null || url.isBlank()) {
			return registry.name() + " has no address";
		}
		if (registry.hasLoginInUrl()) {
			return "the address of " + registry.name() + " has a login in it";
		}
		return at(address(registry)).size() > 1
				? registry.name() + " is not the only " + registry.label()
				: null;
	}

	private static boolean known(String value, Enum<?>[] values) {
		return Stream.of(values).map(Enum::toString).anyMatch(value::equals);
	}

}
