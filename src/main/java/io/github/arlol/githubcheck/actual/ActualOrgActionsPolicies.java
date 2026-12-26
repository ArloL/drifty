package io.github.arlol.githubcheck.actual;

import java.util.List;
import java.util.Set;

/**
 * An organization's own Actions policies.
 *
 * @param publicRepositories   where GitHub by itself blocks
 *                             {@code pull_request_target}
 * @param archivedRepositories those of them that run no workflow until somebody
 *                             unarchives them
 */
public record ActualOrgActionsPolicies(
		List<ActualActionsPolicy> policies,
		Set<String> publicRepositories,
		Set<String> archivedRepositories
) {

	public ActualOrgActionsPolicies {
		policies = List.copyOf(policies);
		publicRepositories = Set.copyOf(publicRepositories);
		archivedRepositories = Set.copyOf(archivedRepositories);
	}

}
