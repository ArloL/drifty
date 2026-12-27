package io.github.arlol.githubcheck.client;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * A repository or organization webhook as GitHub returns it. {@code
 * config.secret} is {@code ********} when one is set and absent otherwise;
 * {@code config.insecure_ssl} arrives as the string or number {@code "0"} or
 * {@code "1"}, which Jackson coerces to a String either way.
 */
@GitHubEndpoint(
		response = "GET /repos/{owner}/{repo}/hooks/{hook_id}",
		unmanaged = {
				"last_response — the outcome of GitHub's last delivery, not configuration" },
		strict = {
				"config.url — a webhook is matched by it; without it the hook would be deleted as an extra one" }
)
public record WebhookResponse(
		long id,
		String name,
		boolean active,
		@JsonProperty(required = true) List<String> events,
		@JsonProperty(required = true) Config config,
		String createdAt,
		String updatedAt
) {

	public WebhookResponse {
		events = events == null ? List.of() : List.copyOf(events);
	}

	public record Config(
			@JsonProperty(required = true) String url,
			String contentType,
			String secret,
			String insecureSsl
	) {
	}

}
