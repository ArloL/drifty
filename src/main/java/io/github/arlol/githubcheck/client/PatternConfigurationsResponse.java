package io.github.arlol.githubcheck.client;

import java.util.List;

import org.jspecify.annotations.Nullable;

/** The kinds of secret, and whether push protection blocks each. */
@GitHubEndpoint(
		response = "GET /orgs/{org}/secret-scanning/pattern-configurations",
		unmanaged = {
				"provider_pattern_overrides.custom_pattern_version — only a custom pattern has one",
				"provider_pattern_overrides.display_name — GitHub's name for the pattern",
				"provider_pattern_overrides.alert_total — a statistic",
				"provider_pattern_overrides.alert_total_percentage — a statistic",
				"provider_pattern_overrides.false_positives — a statistic",
				"provider_pattern_overrides.false_positive_rate — a statistic",
				"provider_pattern_overrides.bypass_rate — a statistic",
				"provider_pattern_overrides.enterprise_setting — the enterprise's to change",
				"custom_pattern_overrides.display_name — the pattern's own name, not a setting of push protection",
				"custom_pattern_overrides.alert_total — a statistic",
				"custom_pattern_overrides.alert_total_percentage — a statistic",
				"custom_pattern_overrides.false_positives — a statistic",
				"custom_pattern_overrides.false_positive_rate — a statistic",
				"custom_pattern_overrides.bypass_rate — a statistic",
				"custom_pattern_overrides.enterprise_setting — partner patterns only" }
)
public record PatternConfigurationsResponse(
		@Nullable String patternConfigVersion,
		@Nullable List<ProviderPattern> providerPatternOverrides,
		@Nullable List<CustomPattern> customPatternOverrides
) {

	public PatternConfigurationsResponse {
		providerPatternOverrides = providerPatternOverrides == null ? null
				: List.copyOf(providerPatternOverrides);
		customPatternOverrides = customPatternOverrides == null ? null
				: List.copyOf(customPatternOverrides);
	}

	public record ProviderPattern(
			String tokenType,
			@Nullable String slug,
			@Nullable String defaultSetting,
			String setting
	) {
	}

	public record CustomPattern(
			String tokenType,
			@Nullable String customPatternVersion,
			@Nullable String slug,
			@Nullable String defaultSetting,
			String setting
	) {
	}

}
