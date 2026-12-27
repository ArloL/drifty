package io.github.arlol.githubcheck;

import java.util.Collections;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.actual.ActualAiScan;
import io.github.arlol.githubcheck.drift.SecurityConfiguration;

/**
 * What an organization decides for all its repositories, so that GitHub refuses
 * another value there.
 *
 * @param signoffRequired whether it requires the commit sign-off
 * @param aiScan          what is off here no repository can switch on; null
 *                        where nobody could or had to ask
 * @param configurations  the code security configuration each repository is
 *                        attached to, by its name in any case
 */
record OrganizationLimits(
		boolean signoffRequired,
		@Nullable ActualAiScan aiScan,
		Map<String, SecurityConfiguration> configurations
) {

	OrganizationLimits {
		configurations = Collections.unmodifiableMap(Names.map(configurations));
	}

	/** One without code security configurations. */
	OrganizationLimits(boolean signoffRequired, @Nullable ActualAiScan aiScan) {
		this(signoffRequired, aiScan, Map.of());
	}

	/** A personal account limits nothing. */
	static final OrganizationLimits NONE = new OrganizationLimits(false, null);

}
