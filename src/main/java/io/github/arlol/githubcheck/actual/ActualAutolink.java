package io.github.arlol.githubcheck.actual;

/**
 * An autolink on GitHub. The prefix is its identity, the id what deletes it.
 */
public record ActualAutolink(
		long id,
		String keyPrefix,
		String urlTemplate,
		boolean alphanumeric
) {
}
