package io.github.arlol.githubcheck.client;

/**
 * A custom property that repositories' OIDC tokens carry.
 *
 * @param inclusionSource {@code organization} or {@code enterprise}
 */
@GitHubEndpoint(
		response = "GET /orgs/{org}/actions/oidc/customization/properties/repo"
)
public record OidcCustomPropertyResponse(
		String customPropertyName,
		String inclusionSource
) {
}
