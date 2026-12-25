package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * A repository's allow-list of Actions. A field is null when GitHub's answer
 * left it out, so that a fix of another field does not write a value nobody
 * read.
 */
public record ActualRepositorySelectedActions(
		@Nullable Boolean githubOwnedAllowed,
		@Nullable Boolean verifiedAllowed,
		@Nullable List<String> patternsAllowed
) {

	public ActualRepositorySelectedActions {
		patternsAllowed = patternsAllowed == null ? null
				: List.copyOf(patternsAllowed);
	}

}
