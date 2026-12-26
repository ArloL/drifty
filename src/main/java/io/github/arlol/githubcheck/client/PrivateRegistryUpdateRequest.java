package io.github.arlol.githubcheck.client;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

import org.jspecify.annotations.Nullable;

/** A change to a registry GitHub has no secret for. */
@JsonInclude(JsonInclude.Include.NON_NULL)
@GitHubEndpoint(
		request = "PATCH /orgs/{org}/private-registries/{secret_name}",
		unmanaged = {
				"url — an address changed under a stored credential would send it to another server",
				"registry_type — with the address what tells which registry it is",
				"auth_type — GitHub cannot change it",
				"encrypted_value — there is none",
				"key_id — there is no secret" }
)
public record PrivateRegistryUpdateRequest(
		@Nullable String username,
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

	public PrivateRegistryUpdateRequest {
		selectedRepositoryIds = selectedRepositoryIds == null ? null
				: List.copyOf(selectedRepositoryIds);
	}

}
