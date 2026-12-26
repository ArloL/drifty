package io.github.arlol.githubcheck.client;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

import org.jspecify.annotations.Nullable;

/**
 * @param patternConfigVersion the version last read. GitHub answers 409 if
 *                             somebody else has changed something since. Left
 *                             out where there is none yet, as GitHub asks.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@GitHubEndpoint(
		request = "PATCH /orgs/{org}/secret-scanning/pattern-configurations"
)
public record PatternConfigurationsRequest(
		@Nullable String patternConfigVersion,
		List<ProviderPattern> providerPatternSettings,
		List<CustomPattern> customPatternSettings
) {

	public PatternConfigurationsRequest {
		providerPatternSettings = List.copyOf(providerPatternSettings);
		customPatternSettings = List.copyOf(customPatternSettings);
	}

	public record ProviderPattern(
			String tokenType,
			String pushProtectionSetting
	) {
	}

	public record CustomPattern(
			String tokenType,
			String customPatternVersion,
			String pushProtectionSetting
	) {
	}

}
