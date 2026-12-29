package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonInclude;

import org.jspecify.annotations.Nullable;

/**
 * The delivery settings of a webhook whose secret nobody has the value of. A
 * null is not sent, and GitHub keeps what it has, as it does the secret (tried
 * on 2026-12-29).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@GitHubEndpoint(
		request = { "PATCH /repos/{owner}/{repo}/hooks/{hook_id}/config",
				"PATCH /orgs/{org}/hooks/{hook_id}/config" },
		unmanaged = {
				"secret — never add it: this request is for a webhook whose secret has to stay",
				"url — a webhook is matched by it, so it never differs" }
)
public record WebhookConfigRequest(
		@Nullable String contentType,
		@Nullable String insecureSsl
) {
}
