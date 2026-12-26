package io.github.arlol.githubcheck.client;

/**
 * An organization's billing plan, which GitHub shows only to its owners
 * ({@code GET /orgs/{org}}).
 * <p>
 * Read for {@code name} alone: {@code "free"} is what says a private repository
 * of that organization can have no wiki, and nothing else here is
 * configuration.
 */
public record AccountPlan(
		String name
) {
}
