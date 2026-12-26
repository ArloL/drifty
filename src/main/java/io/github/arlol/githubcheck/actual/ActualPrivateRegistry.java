package io.github.arlol.githubcheck.actual;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.RegistryAddress;
import io.github.arlol.githubcheck.client.SecretVisibility;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * A private package registry of an organization. Its password or token is never
 * readable; the update timestamp is what drifty compares.
 *
 * @param name                 GitHub's own, which changes with the registry
 * @param selectedRepositories the ones the token can see
 * @param unseenRepositoryIds  the others
 * @param login                what a login without a secret consists of, by the
 *                             name of the config's field
 */
public record ActualPrivateRegistry(
		String name,
		String updatedAt,
		String type,
		String authType,
		@Nullable String url,
		@Nullable String username,
		boolean replacesBase,
		SecretVisibility visibility,
		List<String> selectedRepositories,
		List<Long> unseenRepositoryIds,
		Map<String, String> login
) {

	private static final Set<String> WITH_SECRET = Set.of(
			Drifty.PrivateRegistryAuthType.TOKEN.toString(),
			Drifty.PrivateRegistryAuthType.USERNAME_PASSWORD.toString()
	);

	/** Without the login here, or a report could show it. */
	public ActualPrivateRegistry {
		url = url == null ? null : RegistryAddress.withoutLogin(url);
		selectedRepositories = List.copyOf(selectedRepositories);
		unseenRepositoryIds = List.copyOf(unseenRepositoryIds);
		login = Collections.unmodifiableMap(new LinkedHashMap<>(login));
	}

	/** Whether GitHub has a password or token for it. */
	public boolean storesSecret() {
		return storesSecret(authType);
	}

	/** By its spelling in the config, which is GitHub's too. */
	public static boolean storesSecret(String authType) {
		return WITH_SECRET.contains(authType);
	}

	/** Kind and address, for a report. */
	public String label() {
		return type + " " + (url == null ? name : url);
	}

	/** It has {@code ***} in its place. */
	public boolean hasLoginInUrl() {
		return url != null && RegistryAddress.hasLogin(url);
	}

}
