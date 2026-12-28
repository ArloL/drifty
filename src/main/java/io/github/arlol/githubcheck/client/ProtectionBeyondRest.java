package io.github.arlol.githubcheck.client;

import java.util.Set;

/**
 * What GraphQL shows of a classic protection rule and REST does not have, in
 * neither its answers nor its requests.
 *
 * @param forcePushBypassers how many may bypass the force-push block
 */
public record ProtectionBeyondRest(
		boolean requiresDeployments,
		Set<String> deploymentEnvironments,
		int forcePushBypassers
) {

	public ProtectionBeyondRest {
		deploymentEnvironments = Set.copyOf(deploymentEnvironments);
	}

}
