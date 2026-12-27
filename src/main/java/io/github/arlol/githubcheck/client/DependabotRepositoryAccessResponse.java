package io.github.arlol.githubcheck.client;

import java.util.Collections;
import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;

import org.jspecify.annotations.Nullable;

/** GitHub's description says that an entry may be null. */
@GitHubEndpoint(
		response = "GET /orgs/{org}/dependabot/repository-access",
		unmanaged = {
				"default_level — chooses between public and internal repositories, and only Enterprise Cloud has internal ones",
				"accessible_repositories.* — a reference to a repository; what it is called and its id is all the list needs" }
)
public record DependabotRepositoryAccessResponse(
		List<@Nullable AccessibleRepository> accessibleRepositories
) {

	public DependabotRepositoryAccessResponse {
		accessibleRepositories = Collections
				.unmodifiableList(new ArrayList<>(accessibleRepositories));
	}

	public record AccessibleRepository(
			@JsonProperty(required = true) Long id,
			@JsonProperty(required = true) String name,
			@JsonProperty(required = true) String fullName
	) {
	}

}
