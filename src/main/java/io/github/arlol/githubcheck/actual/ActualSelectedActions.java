package io.github.arlol.githubcheck.actual;

import java.util.List;

import org.jspecify.annotations.Nullable;

/**
 * A repository's or an organization's allow-list of Actions. A field is null
 * when GitHub's answer left it out, so that a fix of another field does not
 * write a value nobody read.
 */
public record ActualSelectedActions(
		@Nullable Boolean githubOwnedAllowed,
		@Nullable Boolean verifiedAllowed,
		@Nullable List<String> patternsAllowed
) {

	public ActualSelectedActions {
		patternsAllowed = patternsAllowed == null ? null
				: List.copyOf(patternsAllowed);
	}

}
