package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

/** For which repositories an organization enforces immutable releases. */
@GitHubEndpoint(response = "GET /orgs/{org}/settings/immutable-releases")
public record OrgImmutableReleasesResponse(
		@JsonProperty(
				required = true
		) ActionsEnabledRepositories enforcedRepositories
) {
}
