package io.github.arlol.githubcheck.client;

import java.util.HashSet;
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

	/** What either of two rules for the same pattern has. */
	ProtectionBeyondRest or(ProtectionBeyondRest other) {
		var environments = new HashSet<>(deploymentEnvironments);
		environments.addAll(other.deploymentEnvironments);
		return new ProtectionBeyondRest(
				requiresDeployments || other.requiresDeployments,
				environments,
				Math.max(forcePushBypassers, other.forcePushBypassers)
		);
	}

}
