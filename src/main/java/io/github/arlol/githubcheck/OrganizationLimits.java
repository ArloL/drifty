package io.github.arlol.githubcheck;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.actual.ActualAiScan;

/**
 * What an organization decides for all its repositories, so that GitHub refuses
 * another value there.
 *
 * @param signoffRequired whether it requires the commit sign-off
 * @param aiScan          what is off here no repository can switch on; null
 *                        where nobody could or had to ask
 */
record OrganizationLimits(
		boolean signoffRequired,
		@Nullable ActualAiScan aiScan
) {

	/** A personal account limits nothing. */
	static final OrganizationLimits NONE = new OrganizationLimits(false, null);

}
