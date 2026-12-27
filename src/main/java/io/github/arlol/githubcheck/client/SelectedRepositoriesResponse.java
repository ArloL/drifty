package io.github.arlol.githubcheck.client;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * The repositories a setting applies to under {@code selected}. Not a
 * {@link RepositorySummaryResponse}: some of these lists leave out
 * {@code archived}.
 */
@GitHubEndpoint(
		response = { "GET /orgs/{org}/actions/permissions/repositories",
				"GET /orgs/{org}/actions/permissions/self-hosted-runners/repositories",
				"GET /orgs/{org}/actions/runner-groups/{runner_group_id}/repositories",
				"GET /orgs/{org}/actions/secrets/{secret_name}/repositories",
				"GET /orgs/{org}/actions/variables/{name}/repositories",
				"GET /orgs/{org}/agents/secrets/{secret_name}/repositories",
				"GET /orgs/{org}/agents/variables/{name}/repositories",
				"GET /orgs/{org}/codespaces/secrets/{secret_name}/repositories",
				"GET /orgs/{org}/copilot/coding-agent/permissions/repositories",
				"GET /orgs/{org}/dependabot/secrets/{secret_name}/repositories",
				"GET /orgs/{org}/settings/immutable-releases/repositories" },
		unmanaged = { "total_count — the pages are followed to the end",
				"repositories.* — a reference to a repository; the list is compared by name" }
)
public record SelectedRepositoriesResponse(
		List<Repository> repositories
) {

	public SelectedRepositoriesResponse {
		repositories = List.copyOf(repositories);
	}

	public record Repository(
			@JsonProperty(required = true) String name
	) {
	}

}
