package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonInclude;

import org.jspecify.annotations.Nullable;

/**
 * How a Pages site is built and served.
 *
 * @param cname the domain a site keeps when its source changes. A null is left
 *              out, and cannot remove one: that is {@link PagesDomainRequest}'s
 *              to do.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@GitHubEndpoint(request = "PUT /repos/{owner}/{repo}/pages")
public record PagesUpdateRequest(
		@Nullable PagesBuildType buildType,
		@Nullable Source source,
		@Nullable String cname,
		@Nullable Boolean httpsEnforced
) {

	public record Source(
			String branch,
			String path
	) {
	}

}
