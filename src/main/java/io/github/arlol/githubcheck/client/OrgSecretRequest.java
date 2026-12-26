package io.github.arlol.githubcheck.client;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

import org.jspecify.annotations.Nullable;

/**
 * Body of {@code PUT /orgs/{org}/actions/secrets/{name}}. {@code
 * selectedRepositoryIds} is only meaningful when visibility is {@code
 * selected}; {@code NON_NULL} drops it otherwise instead of sending an empty
 * list GitHub would reject for any other visibility.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@GitHubEndpoint(
		request = { "PUT /orgs/{org}/actions/secrets/{secret_name}",
				"PUT /orgs/{org}/dependabot/secrets/{secret_name}",
				"PUT /orgs/{org}/codespaces/secrets/{secret_name}",
				"PUT /orgs/{org}/agents/secrets/{secret_name}" }
)
public record OrgSecretRequest(
		String encryptedValue,
		String keyId,
		SecretVisibility visibility,
		@Nullable List<Long> selectedRepositoryIds
) {

	public OrgSecretRequest {
		// Copy, but keep null null: NON_NULL is what drops the field for the
		// visibilities that must not carry it.
		selectedRepositoryIds = selectedRepositoryIds == null ? null
				: List.copyOf(selectedRepositoryIds);
	}

}
