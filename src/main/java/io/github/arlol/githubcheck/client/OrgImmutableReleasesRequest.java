package io.github.arlol.githubcheck.client;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

import org.jspecify.annotations.Nullable;

/** @param selectedRepositoryIds only under {@code selected} */
@JsonInclude(JsonInclude.Include.NON_NULL)
@GitHubEndpoint(request = "PUT /orgs/{org}/settings/immutable-releases")
public record OrgImmutableReleasesRequest(
		ActionsEnabledRepositories enforcedRepositories,
		@Nullable List<Long> selectedRepositoryIds
) {

	public OrgImmutableReleasesRequest {
		selectedRepositoryIds = selectedRepositoryIds == null ? null
				: List.copyOf(selectedRepositoryIds);
	}

}
