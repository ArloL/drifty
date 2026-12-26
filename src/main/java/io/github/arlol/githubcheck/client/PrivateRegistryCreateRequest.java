package io.github.arlol.githubcheck.client;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

import org.jspecify.annotations.Nullable;

/**
 * The only request that carries an address, and always with the credential that
 * goes with it.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@GitHubEndpoint(request = "POST /orgs/{org}/private-registries")
public record PrivateRegistryCreateRequest(
		PrivateRegistryType registryType,
		String url,
		PrivateRegistryAuthType authType,
		@Nullable String username,
		@Nullable String encryptedValue,
		@Nullable String keyId,
		boolean replacesBase,
		SecretVisibility visibility,
		@Nullable List<Long> selectedRepositoryIds,
		@Nullable String tenantId,
		@Nullable String clientId,
		@Nullable String awsRegion,
		@Nullable String accountId,
		@Nullable String roleName,
		@Nullable String domain,
		@Nullable String domainOwner,
		@Nullable String jfrogOidcProviderName,
		@Nullable String audience,
		@Nullable String identityMappingName,
		@Nullable String namespace,
		@Nullable String serviceSlug,
		@Nullable String apiHost,
		@Nullable String workloadIdentityProvider,
		@Nullable String serviceAccount
) {

	public PrivateRegistryCreateRequest {
		selectedRepositoryIds = selectedRepositoryIds == null ? null
				: List.copyOf(selectedRepositoryIds);
	}

}
