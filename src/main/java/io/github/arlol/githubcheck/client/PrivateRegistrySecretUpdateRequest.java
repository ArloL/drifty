package io.github.arlol.githubcheck.client;

import java.util.List;
import java.util.Objects;

import com.fasterxml.jackson.annotation.JsonInclude;

import org.jspecify.annotations.Nullable;

/**
 * A change to a registry with a password or token, which goes along each time.
 * The PATCH keeps what it leaves out, so a username is removed with null.
 */
@GitHubEndpoint(
		request = "PATCH /orgs/{org}/private-registries/{secret_name}",
		unmanaged = {
				"url — an address changed under a stored credential would send it to another server",
				"registry_type — with the address what tells which registry it is",
				"auth_type — GitHub cannot change it",
				"tenant_id — only a login without a secret has it",
				"client_id — only a login without a secret has it",
				"aws_region — only a login without a secret has it",
				"account_id — only a login without a secret has it",
				"role_name — only a login without a secret has it",
				"domain — only a login without a secret has it",
				"domain_owner — only a login without a secret has it",
				"jfrog_oidc_provider_name — only a login without a secret has it",
				"audience — only a login without a secret has it",
				"identity_mapping_name — only a login without a secret has it",
				"namespace — only a login without a secret has it",
				"service_slug — only a login without a secret has it",
				"api_host — only a login without a secret has it",
				"workload_identity_provider — only a login without a secret has it",
				"service_account — only a login without a secret has it" }
)
public record PrivateRegistrySecretUpdateRequest(
		@Nullable String username,
		String encryptedValue,
		String keyId,
		boolean replacesBase,
		SecretVisibility visibility,
		@JsonInclude(
			JsonInclude.Include.NON_NULL
		) @Nullable List<Long> selectedRepositoryIds
) {

	public PrivateRegistrySecretUpdateRequest {
		Objects.requireNonNull(encryptedValue, "a password or token");
		Objects.requireNonNull(keyId, "the key it is sealed with");
		selectedRepositoryIds = selectedRepositoryIds == null ? null
				: List.copyOf(selectedRepositoryIds);
	}

}
