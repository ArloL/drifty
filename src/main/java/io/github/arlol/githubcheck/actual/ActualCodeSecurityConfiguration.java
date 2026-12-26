package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.Set;

/**
 * A code security configuration on an organization. The security settings sit
 * in one map keyed by GitHub's field name, since all nineteen are the same
 * three-valued toggle and the drift group compares them from a table; the
 * default-for-new-repositories value and the attached repositories come from
 * their own requests. The description is {@code ""} when GitHub has none.
 * <p>
 * The option sub-objects arrive flattened: the code scanning runner is
 * {@code not_set} with a null label when GitHub has no options object, the
 * bypass reviewers are null when it has none and empty when it names nobody,
 * and {@code codeScanningAllowAdvanced} is null when GitHub omits
 * {@code code_scanning_options} or answers the field within it as null. The
 * labeled dependency-submission runner is a plain boolean instead: GitHub
 * returns its options object on every configuration.
 */
public record ActualCodeSecurityConfiguration(
		long id,
		String name,
		String description,
		Map<String, String> settings,
		String enforcement,
		boolean dependencyGraphAutosubmitLabeledRunners,
		@Nullable String codeScanningRunnerType,
		@Nullable String codeScanningRunnerLabel,
		@Nullable Boolean codeScanningAllowAdvanced,
		@Nullable Set<BypassReviewer> secretScanningDelegatedBypassReviewers,
		String defaultForNewRepos,
		Set<String> repositories
) {

	/**
	 * A secret scanning delegated bypass reviewer. Rendered as
	 * {@code <type>:<id>:<mode>} when compared.
	 */
	public record BypassReviewer(
			String reviewerType,
			long reviewerId,
			String mode
	) {

		@Override
		public String toString() {
			return reviewerType + ":" + reviewerId + ":" + mode;
		}

	}

	/** Why the schema would refuse this configuration, or null. */
	public @Nullable String undeclarable() {
		return "disabled".equals(settings.get("advanced_security")) && settings
				.entrySet()
				.stream()
				.anyMatch(
						setting -> setting.getKey()
								.startsWith("secret_scanning")
								&& "enabled".equals(setting.getValue())
				) ? "it has secret scanning enabled without Advanced Security"
						: null;
	}

	public ActualCodeSecurityConfiguration {
		settings = Map.copyOf(settings);
		secretScanningDelegatedBypassReviewers = secretScanningDelegatedBypassReviewers == null
				? null
				: Set.copyOf(secretScanningDelegatedBypassReviewers);
		repositories = Set.copyOf(repositories);
	}

}
