package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

/**
 * A deploy key on GitHub. The public key is its identity, the id what deletes
 * it.
 *
 * @param switchedOff whether the organization or enterprise has disabled deploy
 *                    keys, which leaves this one in place without access
 * @param createdAt   as GitHub writes it, like {@code lastUsed}
 * @param addedBy     login, {@code null} where GitHub names nobody
 * @param lastUsed    {@code null} where GitHub knows of no use
 */
public record ActualDeployKey(
		long id,
		String title,
		SshPublicKey key,
		boolean readOnly,
		boolean switchedOff,
		@Nullable String createdAt,
		@Nullable String addedBy,
		@Nullable String lastUsed
) {

	public static final String SWITCHED_OFF = "the organization or its enterprise has disabled deploy keys, so none gives access";

}
