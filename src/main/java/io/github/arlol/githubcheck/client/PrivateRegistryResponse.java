package io.github.arlol.githubcheck.client;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;

import org.jspecify.annotations.Nullable;

/**
 * An organization's private registry. The kinds are text, so that a new one is
 * reported by its name instead of ending the check.
 */
@GitHubEndpoint(
		response = { "POST /orgs/{org}/private-registries",
				"GET /orgs/{org}/private-registries/{secret_name}" },
		undocumented = "selected_repository_ids — the GET shows it, tried on 2026-12-26; the listing leaves it out"
)
public record PrivateRegistryResponse(
		@JsonProperty(required = true) String name,
		@JsonProperty(required = true) String registryType,
		@Nullable String authType,
		@Nullable String url,
		@Nullable String username,
		@Nullable Boolean replacesBase,
		@JsonProperty(required = true) SecretVisibility visibility,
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
		@Nullable String serviceAccount,
		String createdAt,
		String updatedAt
) {

	public PrivateRegistryResponse {
		selectedRepositoryIds = selectedRepositoryIds == null ? null
				: List.copyOf(selectedRepositoryIds);
	}

}
