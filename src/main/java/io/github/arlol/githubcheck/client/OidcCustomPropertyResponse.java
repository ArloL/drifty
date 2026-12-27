package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * A custom property that repositories' OIDC tokens carry.
 *
 * @param inclusionSource {@code organization} or {@code enterprise}
 */
@GitHubEndpoint(
		response = "GET /orgs/{org}/actions/oidc/customization/properties/repo"
)
public record OidcCustomPropertyResponse(
		@JsonProperty(required = true) String customPropertyName,
		@JsonProperty(required = true) String inclusionSource
) {
}
