package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

@GitHubEndpoint(
		response = { "GET /repos/{owner}/{repo}/actions/secrets/public-key",
				"GET /repos/{owner}/{repo}/dependabot/secrets/public-key",
				"GET /repos/{owner}/{repo}/codespaces/secrets/public-key",
				"GET /repos/{owner}/{repo}/agents/secrets/public-key" },
		unmanaged = {
				"title — the key is used to encrypt a secret and discarded; nothing names it" }
)
public record SecretPublicKeyResponse(
		@JsonProperty(required = true) String keyId,
		@JsonProperty(required = true) String key
) {
}
