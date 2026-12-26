package io.github.arlol.githubcheck.client;

/**
 * What GraphQL answers about one setting of a repository.
 *
 * @param repositoryId the node id a mutation names the repository by
 */
public record RepositorySetting<T>(
		String repositoryId,
		T value
) {
}
