package io.github.arlol.githubcheck.drift;

import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.RepositoryState;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * The switches both a code security configuration and a repository have, by
 * GitHub's name in the configuration. {@code codeSecurity} and
 * {@code secretScanningAiDetection} are left out: GitHub does not say which
 * setting of a configuration is theirs.
 */
public enum SecuritySwitch {

	/** A public repository always has it, whatever a configuration says. */
	ADVANCED_SECURITY(Drifty.GroupName.ADVANCED_SECURITY, "advanced_security",
			"advancedSecurity", it -> it.advancedSecurity,
			it -> it.securityAndAnalysis().advancedSecurity()), //
	DEPENDABOT_ALERTS(Drifty.GroupName.VULNERABILITY_ALERTS,
			"dependabot_alerts", "vulnerabilityAlerts",
			it -> it.vulnerabilityAlerts, it -> it.vulnerabilityAlerts()), //
	DEPENDABOT_SECURITY_UPDATES(Drifty.GroupName.AUTOMATED_SECURITY_FIXES,
			"dependabot_security_updates", "automatedSecurityFixes",
			it -> it.automatedSecurityFixes, it -> it.automatedSecurityFixes()), //
	CODE_SCANNING_DEFAULT_SETUP(Drifty.GroupName.CODE_SCANNING_DEFAULT_SETUP,
			"code_scanning_default_setup", "codeScanningDefaultSetup",
			it -> it.codeScanningDefaultSetup,
			it -> it.codeScanningDefaultSetup()), //
	SECRET_SCANNING(Drifty.GroupName.SECRET_SCANNING, "secret_scanning",
			"secretScanning", it -> it.secretScanning,
			it -> it.securityAndAnalysis().secretScanning()), //
	SECRET_SCANNING_PUSH_PROTECTION(
			Drifty.GroupName.SECRET_SCANNING_PUSH_PROTECTION,
			"secret_scanning_push_protection", "secretScanningPushProtection",
			it -> it.secretScanningPushProtection,
			it -> it.securityAndAnalysis().secretScanningPushProtection()), //
	SECRET_SCANNING_DELEGATED_BYPASS(
			Drifty.GroupName.SECRET_SCANNING_DELEGATED_BYPASS,
			"secret_scanning_delegated_bypass", "secretScanningDelegatedBypass",
			it -> it.secretScanningDelegatedBypass,
			it -> it.securityAndAnalysis().secretScanningDelegatedBypass()), //
	SECRET_SCANNING_VALIDITY_CHECKS(
			Drifty.GroupName.SECRET_SCANNING_VALIDITY_CHECKS,
			"secret_scanning_validity_checks", "secretScanningValidityChecks",
			it -> it.secretScanningValidityChecks,
			it -> it.securityAndAnalysis().secretScanningValidityChecks()), //
	SECRET_SCANNING_NON_PROVIDER_PATTERNS(
			Drifty.GroupName.SECRET_SCANNING_NON_PROVIDER_PATTERNS,
			"secret_scanning_non_provider_patterns",
			"secretScanningNonProviderPatterns",
			it -> it.secretScanningNonProviderPatterns,
			it -> it.securityAndAnalysis().secretScanningNonProviderPatterns()), //
	SECRET_SCANNING_DELEGATED_ALERT_DISMISSAL(
			Drifty.GroupName.SECRET_SCANNING_DELEGATED_ALERT_DISMISSAL,
			"secret_scanning_delegated_alert_dismissal",
			"secretScanningDelegatedAlertDismissal",
			it -> it.secretScanningDelegatedAlertDismissal,
			it -> it.securityAndAnalysis()
					.secretScanningDelegatedAlertDismissal()), //
	PRIVATE_VULNERABILITY_REPORTING(
			Drifty.GroupName.PRIVATE_VULNERABILITY_REPORTING,
			"private_vulnerability_reporting", "privateVulnerabilityReporting",
			it -> it.privateVulnerabilityReporting,
			it -> it.privateVulnerabilityReporting());

	private final Drifty.GroupName group;
	private final String wire;
	private final String field;
	private final Function<Drifty.Repository, @Nullable Boolean> declared;
	private final Function<RepositoryState, @Nullable Boolean> actual;

	SecuritySwitch(
			Drifty.GroupName group,
			String wire,
			String field,
			Function<Drifty.Repository, @Nullable Boolean> declared,
			Function<RepositoryState, @Nullable Boolean> actual
	) {
		this.group = group;
		this.wire = wire;
		this.field = field;
		this.declared = declared;
		this.actual = actual;
	}

	/** The one a group compares, if any. */
	static Optional<SecuritySwitch> of(Drifty.GroupName group) {
		return Arrays.stream(values())
				.filter(it -> it.group == group)
				.findAny();
	}

	/** The group that compares it. */
	Drifty.GroupName group() {
		return group;
	}

	/** The name in the schema's {@code Repository}. */
	public String field() {
		return field;
	}

	/**
	 * What the config wants of the repository, null if it does not say.
	 *
	 * @param publicRepository whether it is on GitHub, whatever its entry says
	 */
	public @Nullable Boolean declared(
			Drifty.Repository repository,
			boolean publicRepository
	) {
		return this == ADVANCED_SECURITY && publicRepository ? null
				: declared.apply(repository);
	}

	/**
	 * Whether a configuration can switch it off without the config having said
	 * so.
	 *
	 * @param repository null for one without an entry
	 */
	boolean silentlyLost(
			Drifty.@Nullable Repository repository,
			boolean publicRepository
	) {
		if (this == ADVANCED_SECURITY && publicRepository) {
			return false;
		}
		return repository == null
				|| declared(repository, publicRepository) == null;
	}

	/** What GitHub answers for the repository, null if it was not read. */
	public @Nullable Boolean actual(RepositoryState repository) {
		return actual.apply(repository);
	}

	/** Whether the repository has it on while the config does not say. */
	public boolean onByDefault() {
		return this == SECRET_SCANNING
				|| this == SECRET_SCANNING_PUSH_PROTECTION;
	}

	/** Whether the group that compares it compares nothing else. */
	boolean alone() {
		return this != CODE_SCANNING_DEFAULT_SETUP
				&& this != SECRET_SCANNING_DELEGATED_BYPASS;
	}

	/**
	 * What a configuration with these settings makes of it, null if it leaves
	 * the repository's alone. GitHub has no push protection without the
	 * scanning (tried on 2026-12-26), and on a repository that is not public no
	 * scanning without Advanced Security.
	 */
	@Nullable
	Boolean in(Map<String, String> settings, boolean publicRepository) {
		if (this == SECRET_SCANNING_PUSH_PROTECTION && Boolean.FALSE
				.equals(SECRET_SCANNING.in(settings, publicRepository))) {
			return false;
		}
		if (!publicRepository && wire.startsWith("secret_scanning")
				&& withoutSecretProtection(
						settings.get(ADVANCED_SECURITY.wire)
				)) {
			return false;
		}
		return switch (settings.getOrDefault(wire, "not_set")) {
		case "enabled" -> true;
		case "disabled" -> false;
		default -> null;
		};
	}

	/**
	 * Whether this value of {@code advanced_security} holds no secret scanning.
	 */
	static boolean withoutSecretProtection(@Nullable String advancedSecurity) {
		return "disabled".equals(advancedSecurity)
				|| "code_security".equals(advancedSecurity);
	}

}
