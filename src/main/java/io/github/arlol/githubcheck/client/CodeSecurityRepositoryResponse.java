package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * One entry of {@code GET .../code-security/configurations/{id}/repositories}:
 * a repository and the state of its attachment.
 */
@GitHubEndpoint(
		response = "GET /orgs/{org}/code-security/configurations/{configuration_id}/repositories",
		strict = "status — whether the configuration is attached; without it the answer says nothing",
		unmanaged = {
				"repository.* — an attachment is compared by repository id; the repository itself is RepositoryChecker's, and checking it twice would report the same drift under two names" }
)
public record CodeSecurityRepositoryResponse(
		@JsonProperty(required = true) String status,
		Repository repository
) {

	public record Repository(
			Long id,
			@JsonProperty(required = true) String name
	) {
	}

}
