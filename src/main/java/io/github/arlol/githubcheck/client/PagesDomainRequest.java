package io.github.arlol.githubcheck.client;

import org.jspecify.annotations.Nullable;

/**
 * Sets or removes a Pages site's own domain, and nothing else.
 * <p>
 * GitHub removes the domain on a null {@code cname} and keeps it when the field
 * is absent, so this record writes the null and {@link PagesUpdateRequest} has
 * no such field to write by accident.
 */
@GitHubEndpoint(
		request = "PUT /repos/{owner}/{repo}/pages",
		unmanaged = { "build_type — PagesUpdateRequest sends it",
				"https_enforced — PagesUpdateRequest sends it",
				"source — PagesUpdateRequest sends it" }
)
public record PagesDomainRequest(
		@Nullable String cname
) {
}
