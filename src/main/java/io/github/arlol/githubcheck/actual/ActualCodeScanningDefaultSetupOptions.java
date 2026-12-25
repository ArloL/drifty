package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

/**
 * How code scanning default setup runs, in the config's spelling. A field
 * GitHub did not answer is null.
 */
public record ActualCodeScanningDefaultSetupOptions(
		@Nullable String querySuite,
		@Nullable String threatModel,
		@Nullable String runnerType,
		@Nullable String runnerLabel
) {
}
