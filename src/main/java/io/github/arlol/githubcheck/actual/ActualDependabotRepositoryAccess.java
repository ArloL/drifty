package io.github.arlol.githubcheck.actual;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The private repositories of an organization that Dependabot may read while it
 * updates another one.
 *
 * @param repositories ids by name, or by {@code owner/name} where another
 *                     account owns the repository
 * @param unnamed      how many GitHub lists without saying which they are
 */
public record ActualDependabotRepositoryAccess(
		Map<String, Long> repositories,
		int unnamed
) {

	public ActualDependabotRepositoryAccess {
		repositories = Collections
				.unmodifiableMap(new LinkedHashMap<>(repositories));
	}

	public List<String> names() {
		return List.copyOf(repositories.keySet());
	}

	/** Why a config cannot declare the whole list. */
	public String unnamedReason() {
		return "GitHub lists " + unnamed
				+ " more without a name, which drifty can neither compare nor remove";
	}

}
