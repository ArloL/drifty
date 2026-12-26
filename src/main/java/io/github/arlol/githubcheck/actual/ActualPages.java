package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

import java.util.Locale;
import java.util.Optional;

/**
 * A GitHub Pages site as it is configured, reduced to what drifty compares.
 *
 * @param buildType     {@code "workflow"} or {@code "legacy"} in the config's
 *                      spelling, or {@code null} for a site so old that GitHub
 *                      reports no build type at all
 * @param source        the branch and path a legacy build publishes from,
 *                      absent for workflow builds
 * @param httpsEnforced whether GitHub redirects to HTTPS, or {@code null} when
 *                      its answer does not say
 * @param cname         the site's own domain as {@link #domain} spells it,
 *                      {@code ""} for a site without one
 * @param address       where the site is, for the report on one the config does
 *                      not declare, or {@code null} when GitHub does not say
 */
public record ActualPages(
		@Nullable String buildType,
		Optional<Source> source,
		@Nullable Boolean httpsEnforced,
		String cname,
		@Nullable String address
) {

	/**
	 * One spelling for the names DNS does not tell apart: case and a trailing
	 * dot make no difference. Both sides of the comparison go through it.
	 */
	public static String domain(String name) {
		String lower = name.toLowerCase(Locale.ROOT);
		return lower.endsWith(".") ? lower.substring(0, lower.length() - 1)
				: lower;
	}

	public record Source(
			String branch,
			String path
	) {
	}

}
