package io.github.arlol.githubcheck.client;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Whether AI Scan reads an organization's pull requests and whole repositories.
 * The PATCH keeps what it does not carry; the answer may leave out
 * {@code repositoryScan}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@GitHubEndpoint(
		request = "PATCH /orgs/{org}/code-scanning/ai-scan",
		response = { "GET /orgs/{org}/code-scanning/ai-scan",
				"PATCH /orgs/{org}/code-scanning/ai-scan" }
)
public record AiScanSettings(
		@JsonProperty(required = true) @Nullable Scan prScan,
		@Nullable Scan repositoryScan
) {

	public enum Scan {

		@JsonProperty("enabled")
		ENABLED,

		@JsonProperty("disabled")
		DISABLED;

		public static Scan of(boolean enabled) {
			return enabled ? ENABLED : DISABLED;
		}

	}

}
