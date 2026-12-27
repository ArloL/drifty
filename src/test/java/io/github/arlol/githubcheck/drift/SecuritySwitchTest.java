package io.github.arlol.githubcheck.drift;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;

class SecuritySwitchTest {

	/** A pair that does not belong together would hold back a write. */
	@ParameterizedTest
	@EnumSource(SecuritySwitch.class)
	void eachReadsTheFieldItNames(SecuritySwitch it) throws Exception {
		var silent = Desired.repository("widget")
				.withVisibility(Drifty.Visibility.PRIVATE);
		assertThat(it.declared(silent, false)).isNull();

		// no default: a new switch does not compile until it is here
		var with = switch (it) {
		case ADVANCED_SECURITY -> silent.withAdvancedSecurity(true);
		case DEPENDABOT_ALERTS -> silent.withVulnerabilityAlerts(true);
		case DEPENDABOT_SECURITY_UPDATES ->
			silent.withAutomatedSecurityFixes(true);
		case CODE_SCANNING_DEFAULT_SETUP ->
			silent.withCodeScanningDefaultSetup(true);
		case SECRET_SCANNING -> silent.withSecretScanning(true);
		case SECRET_SCANNING_PUSH_PROTECTION ->
			silent.withSecretScanningPushProtection(true);
		case SECRET_SCANNING_DELEGATED_BYPASS ->
			silent.withSecretScanningDelegatedBypass(true);
		case SECRET_SCANNING_VALIDITY_CHECKS ->
			silent.withSecretScanningValidityChecks(true);
		case SECRET_SCANNING_NON_PROVIDER_PATTERNS ->
			silent.withSecretScanningNonProviderPatterns(true);
		case SECRET_SCANNING_DELEGATED_ALERT_DISMISSAL ->
			silent.withSecretScanningDelegatedAlertDismissal(true);
		case PRIVATE_VULNERABILITY_REPORTING ->
			silent.withPrivateVulnerabilityReporting(true);
		};

		assertThat(Drifty.Repository.class.getField(it.field()).get(with))
				.isEqualTo(true);
		assertThat(it.declared(with, false)).isTrue();
		assertThat(SecuritySwitch.of(it.group())).contains(it);
	}

	@Test
	void aPublicRepositoryHasAdvancedSecurityWhateverAConfigurationSays() {
		assertThat(
				SecuritySwitch.ADVANCED_SECURITY.declared(
						Desired.repository("widget").withAdvancedSecurity(true),
						true
				)
		).isNull();
	}

	/** What needs Advanced Security goes with it, except on a public one. */
	@Test
	void aPrivateRepositoryHasNoScanningWithoutAdvancedSecurity() {
		var settings = Map.of("advanced_security", "disabled");

		assertThat(SecuritySwitch.SECRET_SCANNING.in(settings, false))
				.isFalse();
		assertThat(SecuritySwitch.SECRET_SCANNING.in(settings, true)).isNull();
		assertThat(SecuritySwitch.DEPENDABOT_ALERTS.in(settings, false))
				.isNull();
	}

	@Test
	void aConfigurationMayHoldPartOfAdvancedSecurity() {
		assertThat(
				SecuritySwitch.ADVANCED_SECURITY.in(
						Map.of("advanced_security", "secret_protection"),
						false
				)
		).isNull();
	}

}
