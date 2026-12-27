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
		assertThat(it.declared(silent)).isNull();

		String field = it.field();
		var with = Drifty.Repository.class.getMethod(
				"with" + Character.toUpperCase(field.charAt(0))
						+ field.substring(1),
				Boolean.class
		);

		assertThat(it.declared((Drifty.Repository) with.invoke(silent, true)))
				.isTrue();
		assertThat(SecuritySwitch.of(it.group())).contains(it);
	}

	@Test
	void aPublicRepositoryHasAdvancedSecurityWhateverAConfigurationSays() {
		assertThat(
				SecuritySwitch.ADVANCED_SECURITY.declared(
						Desired.repository("widget").withAdvancedSecurity(true)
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
