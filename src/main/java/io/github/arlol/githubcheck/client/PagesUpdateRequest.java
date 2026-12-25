package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonInclude;

import org.jspecify.annotations.Nullable;

@JsonInclude(JsonInclude.Include.NON_NULL)
@GitHubEndpoint(
		request = "PUT /repos/{owner}/{repo}/pages",
		unmanaged = {
				"cname — PagesDomainRequest sends it, because a null here would remove a site's domain" }
)
public record PagesUpdateRequest(
		@Nullable PagesBuildType buildType,
		@Nullable Source source,
		@Nullable Boolean httpsEnforced
) {

	public record Source(
			String branch,
			String path
	) {
	}

}
