package io.github.arlol.githubcheck.actual;

import java.util.List;

import org.jspecify.annotations.Nullable;

/**
 * Which kinds of secret push protection blocks in an organization's
 * repositories.
 *
 * @param version     what GitHub wants back with a change, to refuse one based
 *                    on an outdated state; null if nobody has changed anything
 * @param provider    the patterns GitHub maintains with the service providers
 * @param custom      the organization's own
 * @param unavailable why GitHub does not offer this here, or null
 */
public record ActualPushProtectionPatterns(
		@Nullable String version,
		List<Pattern> provider,
		List<Pattern> custom,
		@Nullable String unavailable
) {

	/**
	 * @param type           GitHub's identifier, such as {@code cp_2}
	 * @param version        a custom pattern's own version, or null
	 * @param defaultSetting what applies while {@code setting} is
	 *                       {@code not-set}
	 */
	public record Pattern(
			String type,
			@Nullable String slug,
			@Nullable String version,
			@Nullable String defaultSetting,
			String setting
	) {

		/** Whether the organization has decided on this kind itself. */
		public boolean decided() {
			return "enabled".equals(setting) || "disabled".equals(setting);
		}

	}

	public ActualPushProtectionPatterns {
		provider = List.copyOf(provider);
		custom = List.copyOf(custom);
	}

	public static ActualPushProtectionPatterns unavailable(String reason) {
		return new ActualPushProtectionPatterns(
				null,
				List.of(),
				List.of(),
				reason
		);
	}

}
