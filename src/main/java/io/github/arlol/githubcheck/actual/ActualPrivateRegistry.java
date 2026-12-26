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

	/** Cloudsmith's. {@link #login} leaves it out, as if it were not set. */
	public static final String DEFAULT_API_HOST = "api.cloudsmith.io";

	private static final Set<String> WITH_SECRET = Set.of(
			Drifty.PrivateRegistryAuthType.TOKEN.toString(),
			Drifty.PrivateRegistryAuthType.USERNAME_PASSWORD.toString()
	);

	/** Without the login here, or a report could show it. */
	/** The schema's {@code registryLogins}, which a test holds it to. */
	private static final Map<String, Set<String>> REQUIRED = Map.of(
			"oidc_azure",
			Set.of("tenantId", "clientId"),
			"oidc_aws",
			Set.of(
					"awsRegion",
					"accountId",
					"roleName",
					"domain",
					"domainOwner"
			),
			"oidc_jfrog",
			Set.of("jfrogOidcProviderName"),
			"oidc_cloudsmith",
			Set.of("namespace", "serviceSlug", "audience"),
			"oidc_gcp",
			Set.of("workloadIdentityProvider")
	);
	private static final Map<String, Set<String>> OPTIONAL = Map.of(
			"token",
			Set.of("username"),
			"username_password",
			Set.of("username"),
			"oidc_azure",
			Set.of("username"),
			"oidc_aws",
			Set.of("username", "audience"),
			"oidc_jfrog",
			Set.of("username", "audience", "identityMappingName"),
			"oidc_cloudsmith",
			Set.of("username", "apiHost"),
			"oidc_gcp",
			Set.of("username", "audience", "serviceAccount")
	);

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

	/**
	 * The fields a config must have with this login and {@code given} lacks.
	 */
	public static List<String> missing(String authType, Set<String> given) {
		return REQUIRED.getOrDefault(authType, Set.of())
				.stream()
				.filter(field -> !given.contains(field))
				.sorted()
				.toList();
	}

	/** The ones in {@code given} that a config cannot have with this login. */
	public static List<String> wrong(String authType, Set<String> given) {
		return given.stream()
				.filter(
						field -> !REQUIRED.getOrDefault(authType, Set.of())
								.contains(field)
								&& !OPTIONAL.getOrDefault(authType, Set.of())
										.contains(field)
				)
				.sorted()
				.toList();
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
