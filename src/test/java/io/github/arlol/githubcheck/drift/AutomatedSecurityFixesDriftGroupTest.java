package io.github.arlol.githubcheck.drift;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

@ExtendWith(LoopbackWireMock.class)
class AutomatedSecurityFixesDriftGroupTest {

	@Test
	void noDriftWhenMatches() {
		var desired = Desired.repository("repo")
				.withAutomatedSecurityFixes(true);
		var group = new AutomatedSecurityFixesDriftGroup(
				desired.automatedSecurityFixes,
				true,
				desired.vulnerabilityAlerts,
				null,
				new RepoRef("owner", "repo")
		);

		var fixes = group.detect();
		assertThat(fixes).hasSize(1);
		assertThat(fixes.getFirst().items()).isEmpty();
	}

	@Test
	void detectsDrift() {
		var desired = Desired.repository("repo")
				.withAutomatedSecurityFixes(true);
		var group = new AutomatedSecurityFixesDriftGroup(
				desired.automatedSecurityFixes,
				false,
				desired.vulnerabilityAlerts,
				null,
				new RepoRef("owner", "repo")
		);

		var items = group.detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();

		assertThat(items).hasSize(1);
		assertThat(items.getFirst())
				.isInstanceOf(DriftItem.FieldMismatch.class);
		assertThat(items.getFirst().message()).isEqualTo(
				"automated_security_fixes.enabled: want=true got=false"
		);
	}

	/** Only a declared vulnerabilityAlerts switches on what GitHub asks for. */
	@Test
	void aRefusalNamesTheAlertsUnlessTheyAreDeclared(WireMockRuntimeInfo wm) {
		stubFor(
				put(urlEqualTo("/repos/owner/repo/automated-security-fixes"))
						.willReturn(
								aResponse().withStatus(422)
										.withBody("GitHub's reason")
						)
		);
		String hint = "declare vulnerabilityAlerts = true";

		assertThatThrownBy(() -> enable(wm, null)).hasMessageContaining("422")
				.hasMessageContaining("GitHub's reason")
				.hasMessageContaining(hint);
		assertThatThrownBy(() -> enable(wm, false)).hasMessageContaining(hint);
		assertThatThrownBy(() -> enable(wm, true))
				.hasMessageContaining("GitHub's reason")
				.hasMessageNotContaining(hint);
	}

	/** A token without the right, or GitHub's own fault. */
	@ParameterizedTest
	@ValueSource(ints = { 403, 500 })
	void anotherFailureDoesNotNameTheAlerts(
			int statusCode,
			WireMockRuntimeInfo wm
	) {
		stubFor(
				put(urlEqualTo("/repos/owner/repo/automated-security-fixes"))
						.willReturn(aResponse().withStatus(statusCode))
		);

		assertThatThrownBy(() -> enable(wm, null))
				.hasMessageContaining("HTTP " + statusCode)
				.hasMessageNotContaining("vulnerabilityAlerts");
	}

	private static void enable(WireMockRuntimeInfo wm, Boolean alerts) {
		new AutomatedSecurityFixesDriftGroup(
				true,
				false,
				alerts,
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				new RepoRef("owner", "repo")
		).detect().getFirst().fix().execute();
	}

}
