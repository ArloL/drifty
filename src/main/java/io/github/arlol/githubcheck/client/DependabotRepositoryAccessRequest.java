package io.github.arlol.githubcheck.client;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

/** Changes the list by what is named here and leaves the rest of it. */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
@GitHubEndpoint(request = "PATCH /orgs/{org}/dependabot/repository-access")
public record DependabotRepositoryAccessRequest(
		List<Long> repositoryIdsToAdd,
		List<Long> repositoryIdsToRemove
) {

	public DependabotRepositoryAccessRequest {
		repositoryIdsToAdd = List.copyOf(repositoryIdsToAdd);
		repositoryIdsToRemove = List.copyOf(repositoryIdsToRemove);
	}

}
