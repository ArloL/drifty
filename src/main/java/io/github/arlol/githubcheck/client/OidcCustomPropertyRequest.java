package io.github.arlol.githubcheck.client;

@GitHubEndpoint(
		request = "POST /orgs/{org}/actions/oidc/customization/properties/repo"
)
public record OidcCustomPropertyRequest(
		String customPropertyName
) {
}
