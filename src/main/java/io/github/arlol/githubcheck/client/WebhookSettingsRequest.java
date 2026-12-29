package io.github.arlol.githubcheck.client;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

import org.jspecify.annotations.Nullable;

/**
 * What of a webhook can be changed without its secret, together with
 * {@link WebhookConfigRequest}. A null is not sent, and GitHub keeps what it
 * has (tried on 2026-12-29).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@GitHubEndpoint(
		request = { "PATCH /repos/{owner}/{repo}/hooks/{hook_id}",
				"PATCH /orgs/{org}/hooks/{hook_id}" },
		unmanaged = {
				"config — never add it: a config without the secret removes the secret",
				"add_events — events replaces the whole list",
				"remove_events — as above", "name — a webhook's is always web" }
)
public record WebhookSettingsRequest(
		@Nullable List<String> events,
		@Nullable Boolean active
) {

	public WebhookSettingsRequest {
		events = events == null ? null : List.copyOf(events);
	}

}
