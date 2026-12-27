package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

/** {@code GET|PUT .../actions/permissions/access}. */
@GitHubEndpoint(
		request = "PUT /repos/{owner}/{repo}/actions/permissions/access",
		response = "GET /repos/{owner}/{repo}/actions/permissions/access",
		undocumented = {
				"access_level#enterprise — GitHub's Enterprise Cloud description of the same endpoint has it; the one for github.com omits it" }
)
public record ActionsAccessLevel(
		@JsonProperty(required = true) Level accessLevel
) {

	public enum Level {

		@JsonProperty("none")
		NONE,

		@JsonProperty("user")
		USER,

		@JsonProperty("organization")
		ORGANIZATION,

		@JsonProperty("enterprise")
		ENTERPRISE

	}

}
