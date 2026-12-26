package io.github.arlol.githubcheck.client;

/** For which repositories an organization enforces immutable releases. */
@GitHubEndpoint(response = "GET /orgs/{org}/settings/immutable-releases")
public record OrgImmutableReleasesResponse(
		ActionsEnabledRepositories enforcedRepositories
) {
}
