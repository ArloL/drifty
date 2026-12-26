package io.github.arlol.githubcheck.actual;

import java.util.List;
import java.util.Set;

/**
 * An organization's own Actions policies.
 *
 * @param publicRepositories where GitHub by itself blocks
 *                           {@code pull_request_target}: without the archived
 *                           ones, which run no workflow
 */
public record ActualOrgActionsPolicies(
		List<ActualActionsPolicy> policies,
		Set<String> publicRepositories
) {

	public ActualOrgActionsPolicies {
		policies = List.copyOf(policies);
		publicRepositories = Set.copyOf(publicRepositories);
	}

}
