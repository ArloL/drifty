package io.github.arlol.githubcheck.client;

@GitHubEndpoint(
		response = { "GET /orgs/{org}/actions/secrets/{secret_name}",
				"GET /orgs/{org}/dependabot/secrets/{secret_name}",
				"GET /orgs/{org}/codespaces/secrets/{secret_name}",
				"GET /orgs/{org}/agents/secrets/{secret_name}" }
)
public record OrgSecretResponse(
		String name,
		String createdAt,
		String updatedAt,
		SecretVisibility visibility
) {
}
