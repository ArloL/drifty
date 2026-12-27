package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.extension.ResponseDefinitionTransformerV2;
import com.github.tomakehurst.wiremock.http.ResponseDefinition;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.pkl.Drifty.SecurityEnforcement;
import io.github.arlol.githubcheck.pkl.Drifty.SecuritySetting;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;

/**
 * An organization's code security configurations and the switches of the
 * repository one is attached to.
 */
class SecurityConfigurationTest {

	private static final String SCANNING = "secret_scanning";
	private static final String PUSH = "secret_scanning_push_protection";
	private static final String VALIDITY = "secret_scanning_validity_checks";

	private static final Server SERVER = new Server();

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(SERVER))
			.build();

	/** What a new configuration has off, beside what is tested by name. */
	private static final String REST = "secretScanningDelegatedBypass, secretScanningValidityChecks, secretScanningNonProviderPatterns, secretScanningDelegatedAlertDismissal, privateVulnerabilityReporting";
	private static final String ALL = "vulnerabilityAlerts, automatedSecurityFixes, codeScanningDefaultSetup, secretScanning, secretScanningPushProtection, "
			+ REST;

	@BeforeEach
	void setUp() {
		SERVER.reset();
		wm.stubFor(
				any(anyUrl()).willReturn(
						aResponse().withTransformers(SERVER.getName())
				)
		);
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme"))
						.willReturn(okJson(PatchResponse.ORGANIZATION))
		);
	}

	// ─── A repository that says nothing

	/** Faults C and D of the trial of 2026-12-26. */
	@ParameterizedTest
	@EnumSource(SecurityEnforcement.class)
	void aSilentRepositoryIsLeftToItsConfiguration(
			SecurityEnforcement enforcement
	) throws Exception {
		var organization = organization(
				Map.of("off", off().withEnforcement(enforcement))
		);

		var fixed = check(true, organization, silent());

		assertThat(fixed.hasDrift()).isFalse();
		assertThat(SERVER.writes).containsExactly(
				"POST /orgs/acme/code-security/configurations",
				"POST /orgs/acme/code-security/configurations/1/attach"
		);
		assertSettled(organization, silent());
	}

	/** Nothing goes off without a word about it. */
	@Test
	void whatAnAttachmentSwitchesOffIsSaid() throws Exception {
		var organization = organization(Map.of("off", off()));

		assertThat(
				repository(check(false, organization, silent())).diffs()
		).containsExactly(
				"secret_scanning.enabled: on, but the code security configuration \"off\" switches it off once --fix attaches or changes it",
				"secret_scanning_push_protection.enabled: on, but the code security configuration \"off\" switches it off once --fix attaches or changes it"
		);

		assertThat(
				check(true, organization, silent()).orgs()
						.getFirst()
						.fixReports()
		).singleElement()
				.asString()
				.contains(
						"now off in widget: vulnerabilityAlerts",
						"secretScanning, secretScanningPushProtection"
				);
	}

	private static List<String> organizationDiffs(
			Drifty.Organization organization,
			Drifty.Repository repository
	) throws Exception {
		return check(false, organization, repository).orgs().getFirst().diffs();
	}

	/** Also what drifty does not ask GitHub for. */
	@Test
	void whatAnAttachmentMaySwitchOffIsSaidInTheOrganization()
			throws Exception {
		var organization = organization(Map.of("off", off()));

		assertThat(organizationDiffs(organization, silent())).containsExactly(
				"org_code_security_configurations.off: missing; goes off where it is on, in widget: "
						+ ALL
		);

		SERVER.configuration("off", "enforced", Map.of());
		assertThat(organizationDiffs(organization, silent())).containsExactly(
				"org_code_security_configurations.off.repositories missing: [widget]; goes off where it is on, in widget: "
						+ ALL
		);
		assertThat(
				check(true, organization, silent()).orgs()
						.getFirst()
						.fixReports()
		).singleElement().asString().contains("now off in widget: " + ALL);

		assertSettled(organization, silent());
	}

	@Test
	void aRepositoryWithoutAnEntryOrWithTheGroupUnmanagedCountsToo()
			throws Exception {
		var organization = organization(Map.of("off", off()));

		assertThat(organizationDiffs(organization, Desired.repository("other")))
				.singleElement()
				.asString()
				.endsWith("in widget: " + ALL);
		assertThat(
				organizationDiffs(
						organization,
						silent().withManaged(
								managed(Drifty.GroupName.VULNERABILITY_ALERTS)
						)
				)
		).singleElement().asString().endsWith("in widget: " + ALL);
	}

	/** The listing of the repositories says that it is private. */
	@Test
	void aPrivateRepositoryWithoutAnEntryMayLoseTheScanningToo()
			throws Exception {
		SERVER.visibility = "private";
		SERVER.configuration(
				"base",
				"enforced",
				Map.of(SCANNING, "not_set", PUSH, "not_set")
		);

		assertThat(
				organizationDiffs(
						organization(Map.of("base", undeclared())),
						Desired.repository("other")
				)
		).singleElement()
				.asString()
				.endsWith("in widget: advancedSecurity, " + ALL);
	}

	@Test
	void whatTheRepositoryDeclaresOffIsNoNews() throws Exception {
		assertThat(
				organizationDiffs(
						organization(Map.of("off", off())),
						silent().withVulnerabilityAlerts(false)
								.withAutomatedSecurityFixes(false)
								.withCodeScanningDefaultSetup(false)
								.withSecretScanning(false)
								.withSecretScanningPushProtection(false)
				)
		).singleElement().asString().endsWith("in widget: " + REST);
	}

	@Test
	void aConfigurationOfGitHubsSaysWhatItSwitchesOffToo() throws Exception {
		SERVER.configuration("GitHub recommended", "enforced", Map.of());
		SERVER.configurations.getFirst().put("target_type", "global");
		var organization = organization(Map.of())
				.withGithubCodeSecurityConfigurations(
						Map.of(
								"GitHub recommended",
								new Drifty.GitHubCodeSecurityConfiguration(
										null,
										List.of("widget")
								)
						)
				);

		assertThat(organizationDiffs(organization, silent())).singleElement()
				.asString()
				.endsWith("goes off where it is on, in widget: " + ALL);
	}

	@Test
	void whatAChangedConfigurationSwitchesOffIsSaid() throws Exception {
		SERVER.configuration("base", "enforced", Map.of(SCANNING, "enabled"));
		SERVER.attach(1);
		var organization = organization(Map.of("base", off()));

		assertThat(repository(check(false, organization, silent())).diffs())
				.singleElement()
				.asString()
				.startsWith("secret_scanning.enabled: on");

		assertThat(check(true, organization, silent()).hasDrift()).isFalse();
		assertThat(SERVER.repository).containsEntry(SCANNING, false);
		assertSettled(organization, silent());
	}

	@Test
	void withoutAConfigurationTheDefaultsHold() throws Exception {
		SERVER.repository.replaceAll((_, _) -> false);
		var organization = organization(
				Map.of("off", off().withRepositories(List.of()))
		);

		assertThat(
				repository(check(false, organization, silent())).diffs()
		).containsExactly(
				"secret_scanning.enabled: want=true got=false",
				"secret_scanning_push_protection.enabled: want=true got=false"
		);

		check(true, organization, silent());
		assertThat(SERVER.repository).containsEntry(SCANNING, true)
				.containsEntry(PUSH, true);
	}

	/** Such a configuration leaves the switch to the repository. */
	@Test
	void theDefaultsHoldForWhatAConfigurationDoesNotSet() throws Exception {
		SERVER.repository.replaceAll((_, _) -> false);
		var organization = organization(
				Map.of(
						"base",
						off().withAdvancedSecurity(
								Drifty.AdvancedSecuritySetting.ENABLED
						)
								.withSecretScanning(SecuritySetting.NOT_SET)
								.withSecretScanningPushProtection(
										SecuritySetting.NOT_SET
								)
				)
		);

		check(true, organization, silent());

		assertThat(SERVER.repository).containsEntry(SCANNING, true)
				.containsEntry(PUSH, true);
	}

	/** Neither a new configuration nor one that is there. */
	@ParameterizedTest
	@EnumSource(SecurityEnforcement.class)
	void aConfigurationSilentAboutTheScanningSwitchesNothingOff(
			SecurityEnforcement enforcement
	) throws Exception {
		var organization = organization(
				Map.of(
						"base",
						undeclared().withEnforcement(enforcement)
								.withAdvancedSecurity(
										Drifty.AdvancedSecuritySetting.ENABLED
								)
				)
		);

		assertThat(organizationDiffs(organization, silent())).singleElement()
				.asString()
				.doesNotContain("secretScanning,", "PushProtection");
		check(true, organization, silent());

		assertThat(SERVER.configurations.getFirst().path(SCANNING).asText())
				.isEqualTo("not_set");
		assertThat(SERVER.configurations.getFirst().path(PUSH).asText())
				.isEqualTo("not_set");
		assertThat(SERVER.attached).isEqualTo(1);
		assertThat(SERVER.repository).containsEntry(SCANNING, true)
				.containsEntry(PUSH, true);
		assertSettled(organization, silent());
	}

	@ParameterizedTest
	@ValueSource(strings = { "enabled", "disabled", "not_set" })
	void anExistingConfigurationKeepsWhatTheConfigDoesNotSay(String value)
			throws Exception {
		SERVER.configuration(
				"base",
				"enforced",
				Map.of(
						"advanced_security",
						"enabled",
						SCANNING,
						value,
						PUSH,
						value
				)
		);
		SERVER.attach(1);
		var base = undeclared()
				.withAdvancedSecurity(Drifty.AdvancedSecuritySetting.ENABLED);
		var organization = organization(Map.of("base", base));
		assertSettled(organization, silent());

		check(
				true,
				organization(Map.of("base", base.withDescription("new"))),
				silent()
		);

		assertThat(SERVER.configurations.getFirst().path("description"))
				.hasToString("\"new\"");
		assertThat(SERVER.configurations.getFirst().path(SCANNING).asText())
				.isEqualTo(value);
		assertThat(SERVER.configurations.getFirst().path(PUSH).asText())
				.isEqualTo(value);
	}

	/** The state GitHub gives one it creates without Advanced Security. */
	@Test
	void aConfigurationThatIsOffThroughoutStaysCleanAndCanBeChanged()
			throws Exception {
		SERVER.configuration("base", "enforced", Map.of());
		SERVER.attach(1);
		var organization = organization(Map.of("base", undeclared()));
		assertSettled(organization, silent());

		var changed = organization(
				Map.of("base", undeclared().withDescription("new"))
		);
		assertThat(check(true, changed, silent()).hasDrift()).isFalse();
		assertSettled(changed, silent());
	}

	private static final String BOTH_OFF = "secretScanning = \"disabled\" and secretScanningPushProtection = \"disabled\"";

	/** Without Advanced Security it takes the scanning as "disabled" only. */
	@ParameterizedTest
	@CsvSource(
		{ "DISABLED, , ", "DISABLED, NOT_SET, NOT_SET", "DISABLED, DISABLED, ",
				"CODE_SECURITY, , " }
	)
	void aConfigurationGitHubRefusesIsNotCreated(
			Drifty.AdvancedSecuritySetting advancedSecurity,
			SecuritySetting scanning,
			SecuritySetting push
	) throws Exception {
		var base = undeclared().withAdvancedSecurity(advancedSecurity)
				.withSecretScanning(scanning)
				.withSecretScanningPushProtection(push);

		assertNothingIsWritten(
				organization(Map.of("base", base)),
				"base: not created",
				scanning == SecuritySetting.DISABLED
						? "Declare secretScanningPushProtection = \"disabled\","
						: BOTH_OFF
		);

		for (var advised : List.of(
				base.withSecretScanning(SecuritySetting.DISABLED)
						.withSecretScanningPushProtection(
								SecuritySetting.DISABLED
						),
				undeclared().withAdvancedSecurity(
						Drifty.AdvancedSecuritySetting.ENABLED
				)
		)) {
			SERVER.reset();
			var organization = organization(Map.of("base", advised));
			assertThat(check(true, organization, silent()).hasDrift())
					.isFalse();
			assertThat(SERVER.attached).isEqualTo(1);
			assertSettled(organization, silent());
		}
	}

	@ParameterizedTest
	@CsvSource(
		{ "public, DISABLED, enabled", "public, DISABLED, not_set",
				"private, DISABLED, enabled",
				"private, CODE_SECURITY, enabled" }
	)
	void aConfigurationGitHubRefusesIsNotChanged(
			String visibility,
			Drifty.AdvancedSecuritySetting advancedSecurity,
			String scanning
	) throws Exception {
		SERVER.visibility = visibility;
		SERVER.configuration(
				"base",
				"enforced",
				Map.of(
						"advanced_security",
						"enabled",
						SCANNING,
						scanning,
						PUSH,
						scanning
				)
		);
		SERVER.attach(1);
		var base = undeclared().withAdvancedSecurity(advancedSecurity);

		assertNothingIsWritten(
				organization(Map.of("base", base)),
				"base: not changed",
				BOTH_OFF
		);

		var advised = organization(
				Map.of(
						"base",
						base.withSecretScanning(SecuritySetting.DISABLED)
								.withSecretScanningPushProtection(
										SecuritySetting.DISABLED
								)
				)
		);
		assertThat(check(true, advised, silent()).hasDrift()).isFalse();
		assertThat(SERVER.writes)
				.containsExactly("PATCH " + Server.CONFIGURATIONS + "/1");
		assertSettled(advised, silent());
	}

	/** Neither to the one that is refused, nor is it said to leave its own. */
	@Test
	void nothingIsAttachedToAConfigurationGitHubRefuses() throws Exception {
		SERVER.configuration("old", "enforced", Map.of(SCANNING, "enabled"));
		SERVER.configurations.getFirst().put("advanced_security", "enabled");
		SERVER.configuration(
				"there",
				"enforced",
				Map.of("advanced_security", "enabled")
		);
		SERVER.attach(1);
		var old = undeclared().withRepositories(List.of())
				.withAdvancedSecurity(Drifty.AdvancedSecuritySetting.ENABLED);

		for (String name : List.of("new", "there")) {
			var refused = undeclared()
					.withSecretScanning(SecuritySetting.NOT_SET);
			var organization = organization(Map.of("old", old, name, refused));

			var checked = check(false, organization, silent());
			var fixed = check(true, organization, silent());

			assertThat(checked.orgs().getFirst().fixPreview()).isEmpty();
			assertThat(checked.orgs().getFirst().diffs()).contains(
					"org_code_security_configurations.old.repositories.widget: extra (should not exist)"
			).noneMatch(it -> it.contains("goes off"));
			assertThat(repository(checked).status())
					.isEqualTo(CheckResult.Status.OK);
			assertThat(fixed.fixFailures()).anySatisfy(
					it -> assertThat(it).contains(
							"old.repositories.widget",
							"was not attached to " + name
					)
			);
			if ("there".equals(name)) {
				assertThat(fixed.fixFailures()).anyMatch(
						it -> it.contains("since its settings were refused")
				);
			}
			assertThat(SERVER.writes).isEmpty();
		}
	}

	private static void assertNothingIsWritten(
			Drifty.Organization organization,
			String line,
			String advice
	) throws Exception {
		var checked = check(false, organization, silent());
		var fixed = check(true, organization, silent());
		var again = check(true, organization, silent());

		String said = checked.orgs().getFirst().diffs().getFirst();
		assertThat(said).startsWith("org_code_security_configurations." + line)
				.contains(advice, "advancedSecurity = \"enabled\"");
		assertThat(checked.orgs().getFirst().fixPreview()).isEmpty();
		assertThat(repository(checked).status())
				.isEqualTo(CheckResult.Status.OK);
		var report = fixed.orgs().getFirst().fixReports().getFirst();
		assertThat(said).endsWith(report.reason());
		assertThat(fixed.fixFailures()).isEmpty();
		assertThat(fixed.hasDrift()).isTrue();
		assertThat(again).isEqualTo(fixed);
		assertThat(SERVER.writes).isEmpty();
	}

	/**
	 * That it goes off is said, and --fix does not try to undo it. drifty
	 * creates no such configuration.
	 */
	@Test
	void aPrivateRepositoryLosesTheScanningWithAdvancedSecurity()
			throws Exception {
		SERVER.visibility = "private";
		SERVER.configuration(
				"base",
				"enforced",
				Map.of(SCANNING, "not_set", PUSH, "not_set")
		);
		var organization = organization(Map.of("base", undeclared()));
		var desired = silent().withVisibility(Drifty.Visibility.PRIVATE);

		assertThat(organizationDiffs(organization, desired)).singleElement()
				.asString()
				.endsWith("in widget: advancedSecurity, " + ALL);

		var fixed = check(true, organization, desired);

		assertThat(fixed.fixFailures()).isEmpty();
		assertThat(SERVER.writes).noneMatch(it -> it.contains("widget"));
		assertThat(SERVER.repository).containsEntry(SCANNING, false);
		assertSettled(organization, desired);
	}

	/** Code Security alone holds no secret scanning. */
	@Test
	void aPrivateRepositoryLosesTheScanningWithCodeSecurityAloneToo()
			throws Exception {
		SERVER.visibility = "private";
		SERVER.configuration(
				"base",
				"enforced",
				Map.of(
						"advanced_security",
						"code_security",
						SCANNING,
						"not_set",
						PUSH,
						"not_set"
				)
		);
		var organization = organization(
				Map.of(
						"base",
						undeclared().withAdvancedSecurity(
								Drifty.AdvancedSecuritySetting.CODE_SECURITY
						)
				)
		);
		var desired = silent().withVisibility(Drifty.Visibility.PRIVATE);

		assertThat(organizationDiffs(organization, desired)).singleElement()
				.asString()
				.endsWith("in widget: " + ALL);

		var fixed = check(true, organization, desired);

		assertThat(fixed.fixFailures()).isEmpty();
		assertThat(SERVER.writes).noneMatch(it -> it.contains("widget"));
		assertSettled(organization, desired);
	}

	/** GitHub has no push protection without the scanning. */
	@Test
	void pushProtectionGoesWithTheScanning() throws Exception {
		SERVER.configuration(
				"base",
				"enforced",
				Map.of("advanced_security", "enabled", PUSH, "not_set")
		);
		var organization = organization(
				Map.of(
						"base",
						off().withAdvancedSecurity(
								Drifty.AdvancedSecuritySetting.ENABLED
						)
								.withSecretScanningPushProtection(
										SecuritySetting.NOT_SET
								)
				)
		);

		assertThat(check(true, organization, silent()).hasDrift()).isFalse();
		assertSettled(organization, silent());
	}

	@Test
	void theDefaultsHoldWhereAttachingFails() throws Exception {
		SERVER.repository.replaceAll((_, _) -> false);
		SERVER.refusingAttachments = true;

		check(true, organization(Map.of("off", off())), silent());

		assertThat(SERVER.repository).containsEntry(SCANNING, true)
				.containsEntry(PUSH, true);
	}

	/** --fix does not attach anything then, and nobody knows what holds. */
	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	void nobodyJudgesAScanningWhoseConfigurationCannotBeRead(boolean on)
			throws Exception {
		SERVER.configuration("off", "enforced", Map.of());
		SERVER.repository.replaceAll((_, _) -> on);
		SERVER.unreadable = true;

		for (var organization : List.of(
				organization(Map.of("off", off())),
				organization(Map.of("off", undeclared())),
				organization(Map.of()).withGithubCodeSecurityConfigurations(
						Map.of(
								"off",
								new Drifty.GitHubCodeSecurityConfiguration(
										null,
										List.of("Widget")
								)
						)
				)
		)) {
			var checked = check(false, organization, silent());
			var fixed = check(true, organization, silent());

			assertThat(checked.orgErrorCount()).isEqualTo(1);
			assertThat(repository(checked).diffs()).containsExactly(
					"secret_scanning.enabled: want=true unavailable: the code security configuration \"off\" could not be read, and it may decide about this",
					"secret_scanning_push_protection.enabled: want=true unavailable: the code security configuration \"off\" could not be read, and it may decide about this"
			);
			assertThat(repository(fixed).fixReports()).hasSize(2)
					.allSatisfy(
							it -> assertThat(it.message())
									.contains("UNAVAILABLE")
					);
			assertThat(SERVER.writes).isEmpty();
		}
	}

	/** Both agree then, whatever GitHub has. */
	@Test
	void aScanningTheConfigWantsOnIsComparedWithoutTheConfigurations()
			throws Exception {
		SERVER.unreadable = true;
		var organization = organization(
				Map.of(
						"on",
						off().withSecretScanning(SecuritySetting.ENABLED)
								.withSecretScanningPushProtection(
										SecuritySetting.ENABLED
								)
				)
		);

		assertThat(repository(check(false, organization, silent())).status())
				.isEqualTo(CheckResult.Status.OK);
	}

	/** Then only GitHub's refusal tells of one. */
	@Test
	void anUnmanagedConfigurationMakesTheSwitchUnavailable() throws Exception {
		SERVER.configuration("off", "enforced", Map.of());
		SERVER.attach(1);
		var organization = Desired.organization()
				.withManaged(
						new Drifty.OrgManaged(
								Drifty.ManageMode.ONLY,
								List.of(Drifty.OrgGroupName.ORG_SETTINGS)
						)
				);

		var fixed = repository(check(true, organization, silent()));

		assertThat(fixed.fixReports().getFirst().message())
				.contains("UNAVAILABLE", "enforced security configuration");
	}

	// ─── A repository that declares something else

	/** Attaching it would switch off what the config wants on. */
	@ParameterizedTest
	@EnumSource(SecurityEnforcement.class)
	void aDeclaredSwitchIsNotSwitchedOffByAnAttachment(
			SecurityEnforcement enforcement
	) throws Exception {
		var organization = organization(
				Map.of("off", off().withEnforcement(enforcement))
		);
		var desired = silent().withSecretScanning(true);

		check(true, organization, desired);
		SERVER.writes.clear();
		var checked = check(false, organization, desired);
		var fixed = check(true, organization, desired);

		assertThat(checked.orgs().getFirst().diffs()).singleElement()
				.asString()
				.contains(
						"off.repositories.widget",
						"\"off\"",
						"secretScanning = true"
				);
		assertThat(fixed.fixFailures()).singleElement()
				.asString()
				.contains("off.repositories.widget");
		assertThat(repository(fixed).status()).isEqualTo(CheckResult.Status.OK);
		assertThat(SERVER.writes).isEmpty();
		assertThat(SERVER.attached).isNull();
		assertThat(SERVER.repository).containsEntry(SCANNING, true);
	}

	/** Its entry leaves out the visibility, whose default is public. */
	@Test
	void aSwitchOfARepositoryThatTurnsOutPrivateIsNotSwitchedOffEither()
			throws Exception {
		SERVER.visibility = "private";
		SERVER.configuration(
				"base",
				"enforced",
				Map.of(SCANNING, "not_set", PUSH, "not_set")
		);
		var organization = organization(Map.of("base", undeclared()));
		var desired = silent().withSecretScanning(true);

		var checked = check(false, organization, desired);
		var fixed = check(true, organization, desired);

		assertThat(checked.orgs().getFirst().diffs()).anySatisfy(
				it -> assertThat(it).contains(
						"base.repositories.widget",
						"secretScanning = true"
				)
		);
		assertThat(repository(checked).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(repository(fixed).status()).isEqualTo(CheckResult.Status.OK);
		assertThat(SERVER.attached).isNull();
		assertThat(SERVER.repository).containsEntry(SCANNING, true);
		assertThat(
				organizationDiffs(
						organization,
						silent().withAdvancedSecurity(true)
				)
		).singleElement().asString().contains("advancedSecurity = true");

		SERVER.unreadable = true;
		assertThat(repository(check(false, organization, desired)).status())
				.isEqualTo(CheckResult.Status.OK);
	}

	@ParameterizedTest
	@CsvSource(
		{ "enforced, true", "enforced, false", "unenforced, true",
				"unenforced, false" }
	)
	void whatContradictsTheAttachedConfigurationIsReported(
			String enforcement,
			boolean on
	) throws Exception {
		SERVER.configuration(
				"base",
				enforcement,
				on ? Map.of() : Map.of(SCANNING, "enabled")
		);
		SERVER.attach(1);
		var wanted = off()
				.withSecretScanning(
						on ? SecuritySetting.DISABLED : SecuritySetting.ENABLED
				)
				.withAdvancedSecurity(Drifty.AdvancedSecuritySetting.DISABLED)
				.withEnforcement(
						enforcement.equals("enforced")
								? SecurityEnforcement.ENFORCED
								: SecurityEnforcement.UNENFORCED
				);
		var organization = organization(Map.of("base", wanted));
		var desired = silent().withSecretScanning(on);

		var checked = repository(check(false, organization, desired));
		var fixed = repository(check(true, organization, desired));

		assertThat(checked.diffs()).singleElement()
				.asString()
				.startsWith("secret_scanning.enabled: want=" + on)
				.contains("the code security configuration \"base\"");
		assertThat(fixed.fixReports()).singleElement()
				.asString()
				.contains("the code security configuration \"base\"");
		assertThat(SERVER.writes).isEmpty();
	}

	/** It then leaves a configuration the config does not put it in. */
	@Test
	void aSwitchIsWrittenWhereTheConfigurationIsNeitherEnforcedNorDeclared()
			throws Exception {
		SERVER.configuration("base", "unenforced", Map.of());
		SERVER.attach(1);
		var organization = organization(
				Map.of(
						"base",
						off().withEnforcement(SecurityEnforcement.UNENFORCED)
								.withRepositories(List.of())
				)
		);
		var desired = silent().withSecretScanning(true);

		check(true, organization, desired);

		assertThat(SERVER.repository).containsEntry(SCANNING, true);
		assertSettled(organization, desired);
	}

	/** Nothing is written to that switch, so the configuration stays. */
	@Test
	void aSwitchGitHubRefusesToShowDoesNotEndTheAttachment() throws Exception {
		SERVER.configuration("base", "unenforced", Map.of());
		SERVER.attach(1);
		SERVER.hidden = "/repos/acme/widget/private-vulnerability-reporting";
		var organization = organization(
				Map.of(
						"base",
						off().withEnforcement(SecurityEnforcement.UNENFORCED)
								.withRepositories(List.of())
				)
		);
		var desired = silent().withPrivateVulnerabilityReporting(true)
				.withManaged(
						managed(
								Drifty.GroupName.SECRET_SCANNING,
								Drifty.GroupName.PRIVATE_VULNERABILITY_REPORTING
						)
				);

		var fixed = repository(check(true, organization, desired));

		assertThat(fixed.fixReports()).singleElement()
				.extracting(CheckResult.FixReport::message)
				.asString()
				.contains(
						"private_vulnerability_reporting.enabled: UNAVAILABLE",
						"Not for this token"
				);
		assertThat(SERVER.writes).noneMatch(it -> it.contains("/repos/"));
	}

	@Test
	void theOldDefaultWrittenDownIsADeclaration() throws Exception {
		SERVER.configuration("off", "enforced", Map.of());
		SERVER.attach(1);
		var organization = organization(Map.of("off", off()));

		var result = check(
				false,
				organization,
				silent().withSecretScanningPushProtection(true)
		);

		assertThat(repository(result).diffs()).singleElement()
				.asString()
				.startsWith(
						"secret_scanning_push_protection.enabled: want=true"
				);
	}

	/** GitHub may still be applying what --fix has just attached. */
	@Test
	void aDeclaredSwitchTheConfigurationHasTooIsNotWrittenBesideIt()
			throws Exception {
		SERVER.repository.replaceAll((_, _) -> false);
		SERVER.slow = true;
		var organization = organization(
				Map.of(
						"on",
						off().withAdvancedSecurity(
								Drifty.AdvancedSecuritySetting.ENABLED
						)
								.withSecretScanning(SecuritySetting.ENABLED)
								.withSecretScanningPushProtection(
										SecuritySetting.ENABLED
								)
				)
		);

		check(true, organization, silent().withSecretScanning(true));

		assertThat(SERVER.writes).noneMatch(it -> it.contains("widget"));
	}

	/** A configuration never hides that a protection is missing. */
	@Test
	void aSwitchTheConfigurationHasOnIsStillReportedWhereItIsOff()
			throws Exception {
		SERVER.configuration("on", "enforced", Map.of(SCANNING, "enabled"));
		SERVER.attach(1);
		SERVER.repository.put(SCANNING, false);
		var organization = organization(
				Map.of("on", off().withSecretScanning(SecuritySetting.ENABLED))
		);

		assertThat(repository(check(false, organization, silent())).diffs())
				.containsExactly(
						"secret_scanning.enabled: want=true got=false"
				);
	}

	/** Not only the two switches that have a default. */
	@Test
	void theOtherSwitchesAreReportedToo() throws Exception {
		SERVER.repository.put(VALIDITY, true);
		var organization = organization(Map.of("off", off()));
		var desired = silent().withSecretScanningValidityChecks(true)
				.withManaged(
						managed(
								Drifty.GroupName.SECRET_SCANNING_VALIDITY_CHECKS
						)
				);

		var result = check(true, organization, desired);

		assertThat(result.orgs().getFirst().fixReports()).last()
				.asString()
				.contains("secretScanningValidityChecks = true");
		assertThat(SERVER.repository).containsEntry(VALIDITY, true);
	}

	// ─── From one configuration to another

	/** Fault E. */
	@ParameterizedTest
	@ValueSource(strings = { "a-new", "z-new" })
	void aMovedRepositoryHasLeftItsOldConfiguration(String name)
			throws Exception {
		SERVER.configuration("old", "enforced", Map.of());
		SERVER.attach(1);
		var configurations = new TreeMap<String, Drifty.CodeSecurityConfiguration>();
		configurations.put("old", off().withRepositories(List.of()));
		configurations.put(name, off());
		var organization = organization(configurations);

		var fixed = check(true, organization, silent());

		assertThat(fixed.hasDrift()).isFalse();
		assertThat(fixed.fixFailures()).isEmpty();
		assertThat(SERVER.attached).isEqualTo(2);
		assertSettled(organization, silent());
	}

	@Test
	void aRepositoryThatCouldNotBeMovedIsStillReported() throws Exception {
		SERVER.configuration("old", "enforced", Map.of());
		SERVER.configuration("new", "enforced", Map.of());
		SERVER.attach(1);
		SERVER.refusingAttachments = true;

		var fixed = check(
				true,
				organization(
						Map.of(
								"old",
								off().withRepositories(List.of()),
								"new",
								off()
						)
				),
				silent()
		);

		assertThat(fixed.fixFailures()).hasSize(2)
				.anySatisfy(
						it -> assertThat(it).contains(
								"old.repositories.widget",
								"was not attached to new"
						)
				);
	}

	// ─── GitHub's own and exports

	@Test
	void aConfigurationOfGitHubsCountsToo() throws Exception {
		SERVER.configuration("GitHub recommended", "enforced", Map.of());
		SERVER.configurations.getFirst().put("target_type", "global");
		SERVER.attach(1);
		var organization = organization(Map.of())
				.withGithubCodeSecurityConfigurations(
						Map.of(
								"GitHub recommended",
								new Drifty.GitHubCodeSecurityConfiguration(
										null,
										List.of("widget")
								)
						)
				);

		assertThat(check(true, organization, silent()).hasDrift()).isFalse();
		assertThat(SERVER.writes).isEmpty();
	}

	@Test
	void anExportLeavesTheSwitchesToTheConfiguration(@TempDir Path dir)
			throws Exception {
		SERVER.configuration("off", "enforced", Map.of());
		SERVER.attach(1);

		String exported = export(dir);

		assertThat(exported).doesNotContain("secretScanning = false")
				.contains("Settings equal to the organization's");
		assertThat(exported.replaceAll("\\s+//\\s+", " "))
				.contains("secretScanning, secretScanningPushProtection");
		assertExportIsClean(dir);
	}

	/** Such as for want of a license. */
	@Test
	void anExportWritesWhatDiffersFromTheConfiguration(@TempDir Path dir)
			throws Exception {
		SERVER.configuration("on", "enforced", Map.of(SCANNING, "enabled"));
		SERVER.configurations.getFirst().put("advanced_security", "enabled");
		SERVER.attach(1);
		SERVER.repository.put(SCANNING, false);

		assertThat(export(dir)).contains("secretScanning = false");
		assertExportIsClean(dir);
	}

	/** Such as while GitHub is still applying the configuration. */
	@Test
	void anExportWritesWhatIsOnAgainstTheConfiguration(@TempDir Path dir)
			throws Exception {
		SERVER.configuration("off", "enforced", Map.of());
		SERVER.attach(1);
		SERVER.repository.replaceAll((_, _) -> true);

		assertThat(export(dir)).contains(
				"secretScanning = true",
				"secretScanningPushProtection = true"
		);
		assertExportIsClean(dir);
	}

	/** On is the default there, so it needs no line. */
	@Test
	void anExportLeavesOutWhatIsOnWhereTheConfigurationDoesNotSay(
			@TempDir Path dir
	) throws Exception {
		SERVER.configuration(
				"base",
				"enforced",
				Map.of(SCANNING, "not_set", PUSH, "not_set")
		);
		SERVER.attach(1);

		assertThat(export(dir)).doesNotContain("secretScanning = true");
		assertExportIsClean(dir);
	}

	/** The file has no configuration to leave them to. */
	@Test
	void anExportWritesTheSwitchesBesideAConfigurationItLeavesOut(
			@TempDir Path dir
	) throws Exception {
		SERVER.configuration("odd", "enforced", Map.of(VALIDITY, "enabled"));
		SERVER.attach(1);

		assertThat(export(dir)).contains("secretScanning = false");
	}

	/** The states GitHub accepts. */
	@ParameterizedTest
	@CsvSource(
		{ "disabled, disabled, disabled", "enabled, disabled, disabled",
				"enabled, not_set, not_set", "enabled, enabled, not_set",
				"enabled, enabled, enabled" }
	)
	void anExportedConfigurationCanBeCreatedAnew(
			String advancedSecurity,
			String scanning,
			String push,
			@TempDir Path dir
	) throws Exception {
		SERVER.configuration(
				"base",
				"enforced",
				Map.of(
						"advanced_security",
						advancedSecurity,
						SCANNING,
						scanning,
						PUSH,
						push
				)
		);
		SERVER.attach(1);
		export(dir);
		assertExportIsClean(dir);
		var before = SERVER.configurations.getFirst().deepCopy();

		SERVER.reset();
		var exported = PklConfigLoader.load(dir.resolve("export.pkl"))
				.organizations()
				.get("acme")
				.withManaged(organization(Map.of()).managed);
		assertThat(check(true, exported, silent()).hasDrift()).isFalse();

		for (String it : List.of("advanced_security", SCANNING, PUSH)) {
			assertThat(SERVER.configurations.getFirst().path(it))
					.isEqualTo(before.path(it));
		}
	}

	// ─── Helpers

	private static void assertSettled(
			Drifty.Organization organization,
			Drifty.Repository repository
	) throws Exception {
		SERVER.writes.clear();
		assertThat(check(false, organization, repository).hasDrift()).isFalse();
		assertThat(check(true, organization, repository).hasDrift()).isFalse();
		assertThat(SERVER.writes).isEmpty();
	}

	private static void assertExportIsClean(Path dir) throws Exception {
		var exported = PklConfigLoader.load(dir.resolve("export.pkl"))
				.organizations()
				.get("acme");
		var result = check(
				false,
				exported.withManaged(organization(Map.of()).managed),
				exported.repositories.getFirst().withManaged(silent().managed)
		);
		assertThat(result.hasDrift()).isFalse();
	}

	private static String export(Path dir) throws Exception {
		Path out = dir.resolve("export.pkl");
		ExportRunner.run(
				client(),
				List.of("acme"),
				out,
				Path.of("config/drifty.pkl").toAbsolutePath().toString()
		);
		return Files.readString(out);
	}

	/** Everything off, attached to the widget. */
	private static Drifty.CodeSecurityConfiguration off() {
		return Desired.codeSecurityConfiguration()
				.withSecretScanning(SecuritySetting.DISABLED)
				.withSecretScanningPushProtection(SecuritySetting.DISABLED)
				.withRepositories(List.of("widget"));
	}

	private static Drifty.CodeSecurityConfiguration undeclared() {
		return Desired.codeSecurityConfiguration()
				.withRepositories(List.of("widget"));
	}

	private static Drifty.Repository silent() {
		return Desired.repository("widget")
				.withManaged(
						managed(
								Drifty.GroupName.SECRET_SCANNING,
								Drifty.GroupName.SECRET_SCANNING_PUSH_PROTECTION
						)
				);
	}

	private static Drifty.Managed managed(Drifty.GroupName... groups) {
		return new Drifty.Managed(Drifty.ManageMode.ONLY, List.of(groups));
	}

	private static Drifty.Organization organization(
			Map<String, Drifty.CodeSecurityConfiguration> configurations
	) {
		return Desired.organization()
				.withCodeSecurityConfigurations(configurations)
				.withManaged(
						new Drifty.OrgManaged(
								Drifty.ManageMode.ONLY,
								List.of(
										Drifty.OrgGroupName.ORG_CODE_SECURITY_CONFIGURATIONS
								)
						)
				);
	}

	private static CheckResult.Entry repository(CheckResult result) {
		assertThat(result.repos()).hasSize(1);
		assertThat(result.repos().getFirst().error()).isNull();
		return result.repos().getFirst();
	}

	private static GitHubClient client() {
		return new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token"
		);
	}

	private static CheckResult check(
			boolean fix,
			Drifty.Organization organization,
			Drifty.Repository repository
	) throws Exception {
		var client = client();
		return GitHubCheck.check(
				new DriftyConfig(
						Map.of(
								"acme",
								organization
										.withRepositories(List.of(repository))
						),
						Map.of()
				),
				client,
				new OrganizationChecker(
						client,
						fix,
						Map.of(),
						new DriftyState()
				),
				new RepositoryChecker(client, fix)
		);
	}

	/**
	 * As GitHub answered on 2026-12-26: a switch an enforced configuration sets
	 * is refused with a 422, push protection without scanning is accepted and
	 * stays off, a change against an unenforced configuration ends the
	 * attachment. A configuration without Advanced Security is refused unless
	 * the scanning and its push protection are "disabled" (2026-12-27). That a
	 * private repository has no scanning without Advanced Security, or with
	 * Code Security alone, is assumed.
	 */
	private static final class Server
			implements ResponseDefinitionTransformerV2 {

		private static final ObjectMapper MAPPER = new ObjectMapper();
		private static final String CONFIGURATIONS = "/orgs/acme/code-security/configurations";

		private final List<ObjectNode> configurations = new ArrayList<>();
		private final Map<String, Boolean> repository = new TreeMap<>();
		private final List<String> writes = new ArrayList<>();
		/** The id of the configuration. */
		private Integer attached;
		private boolean refusingAttachments;
		private boolean unreadable;
		/** Whether an attachment is accepted and not applied yet. */
		private boolean slow;
		private String visibility;
		/** A path GitHub does not show the token. */
		private String hidden;

		private void reset() {
			hidden = null;
			configurations.clear();
			writes.clear();
			repository.clear();
			repository.put(SCANNING, true);
			repository.put(PUSH, true);
			repository.put(VALIDITY, false);
			attached = null;
			refusingAttachments = false;
			unreadable = false;
			slow = false;
			visibility = "public";
		}

		private void configuration(
				String name,
				String enforcement,
				Map<String, String> settings
		) {
			var body = MAPPER.createObjectNode()
					.put("name", name)
					.put("enforcement", enforcement);
			settings.forEach(body::put);
			create(body);
		}

		private ObjectNode create(ObjectNode body) {
			var created = MAPPER.createObjectNode();
			for (String setting : List.of(
					"advanced_security",
					"dependency_graph_autosubmit_action",
					"dependabot_alerts",
					"dependabot_security_updates",
					"dependabot_delegated_alert_dismissal",
					"code_scanning_default_setup",
					"code_scanning_delegated_alert_dismissal",
					SCANNING,
					PUSH,
					"secret_scanning_delegated_bypass",
					VALIDITY,
					"secret_scanning_non_provider_patterns",
					"secret_scanning_generic_secrets",
					"secret_scanning_generic_secrets_push_protection",
					"secret_scanning_delegated_alert_dismissal",
					"private_vulnerability_reporting"
			)) {
				created.put(setting, "disabled");
			}
			created.put("dependency_graph", "enabled")
					.put("description", "")
					.put("id", configurations.size() + 1)
					.put("target_type", "organization");
			created.setAll(body);
			configurations.add(created);
			return created;
		}

		private void attach(int id) {
			attached = id;
			if (slow) {
				return;
			}
			var configuration = configurations.get(id - 1);
			repository.replaceAll(
					(name, on) -> switch (configuration.path(name).asText()) {
					case "enabled" -> true;
					case "disabled" -> false;
					default -> on;
					}
			);
			if (withoutAdvancedSecurity()) {
				repository.replaceAll((_, _) -> false);
			}
			if (!repository.get(SCANNING)) {
				repository.put(PUSH, false);
			}
		}

		private boolean withoutAdvancedSecurity() {
			return attached != null && !visibility.equals("public")
					&& List.of("disabled", "code_security")
							.contains(
									configurations.get(attached - 1)
											.path("advanced_security")
											.asText()
							);
		}

		@Override
		public synchronized ResponseDefinition transform(ServeEvent event) {
			var request = event.getRequest();
			String path = request.getUrl().replaceFirst("\\?.*", "");
			String method = request.getMethod().getName();
			if (!method.equals("GET")) {
				writes.add(method + " " + path);
			}
			if (path.equals("/orgs/acme/repos") || path.equals("/user/repos")) {
				return answer(
						200,
						"""
								[{"id": 1, "name": "widget", "archived": false, "visibility": "%s"}]
								"""
								.formatted(visibility)
				);
			}
			if (path.equals("/repos/acme/widget")) {
				return method.equals("PATCH")
						? patch(json(request.getBodyAsString()))
						: answer(200, repository().toString());
			}
			if (path.startsWith(CONFIGURATIONS)
					&& (path.equals(CONFIGURATIONS) && method.equals("POST")
							|| method.equals("PATCH"))
					&& lacksAdvancedSecurity(json(request.getBodyAsString()))) {
				return answer(
						422,
						"{\"message\": \"Invalid configuration: GitHub advanced security must be enabled when any GHAS feature is set to enabled\"}"
				);
			}
			if (path.equals(CONFIGURATIONS) && unreadable) {
				return answer(200, "[{\"id\": \"?\", \"name\": []}]");
			}
			if (path.equals(CONFIGURATIONS)) {
				return method.equals("POST") ? answer(
						201,
						create((ObjectNode) json(request.getBodyAsString()))
								.toString()
				) : answer(200, configurations.toString());
			}
			if (path.equals(CONFIGURATIONS + "/defaults")) {
				return answer(200, "[]");
			}
			if (path.equals(hidden)) {
				return answer(403, "{\"message\": \"Not for this token\"}");
			}
			if (!path.startsWith(CONFIGURATIONS)) {
				return answer(404, "{\"message\": \"Not Found\"}");
			}
			String[] parts = path.substring(CONFIGURATIONS.length() + 1)
					.split("/");
			int id = Integer.parseInt(parts[0]);
			if (method.equals("PATCH")) {
				configurations.get(id - 1)
						.setAll((ObjectNode) json(request.getBodyAsString()));
				if (attached != null && attached == id) {
					attach(id);
				}
				return answer(200, configurations.get(id - 1).toString());
			}
			if (parts[1].equals("attach")) {
				if (refusingAttachments) {
					return answer(422, "{\"message\": \"No\"}");
				}
				attach(id);
				return answer(202, "{}");
			}
			return answer(
					200,
					attached != null && attached == id
							? """
									[{"status": "%s", "repository": {"id": 1, "name": "widget"}}]
									"""
									.formatted(
											enforced() ? "enforced" : "attached"
									)
							: "[]"
			);
		}

		private static boolean lacksAdvancedSecurity(JsonNode body) {
			return List.of(
					"disabled",
					"code_security"
			).contains(body.path("advanced_security").asText()) && body
					.properties()
					.stream()
					.filter(it -> it.getKey().startsWith(SCANNING))
					.anyMatch(
							it -> List.of(SCANNING, PUSH).contains(it.getKey())
									? !it.getValue().asText().equals("disabled")
									: it.getValue().asText().equals("enabled")
					);
		}

		private boolean enforced() {
			return attached != null && configurations.get(attached - 1)
					.path("enforcement")
					.asText()
					.equals("enforced");
		}

		private ResponseDefinition patch(JsonNode body) {
			for (var change : body.path("security_and_analysis").properties()) {
				String name = change.getKey();
				boolean on = change.getValue()
						.path("status")
						.asText()
						.equals("enabled");
				if (name.equals(PUSH) && on && !repository.get(SCANNING)) {
					continue;
				}
				if (on && withoutAdvancedSecurity()) {
					return answer(
							422,
							"{\"message\": \"Secret scanning is not available for this repository.\"}"
					);
				}
				String configured = attached == null ? "not_set"
						: configurations.get(attached - 1).path(name).asText();
				boolean differs = !configured.equals("not_set")
						&& !configured.equals(on ? "enabled" : "disabled");
				if (differs && enforced()) {
					return answer(422, """
							{"message": "An enforced security configuration \
							prevented modifying secret scanning enablement. \
							Contact your organization owner for details."}
							""");
				}
				repository.put(name, on);
				if (differs) {
					attached = null;
				}
			}
			return answer(200, repository().toString());
		}

		private ObjectNode repository() {
			var node = (ObjectNode) json(PatchResponse.REPOSITORY);
			node.put("name", "widget")
					.put("visibility", visibility)
					.put("private", !visibility.equals("public"));
			node.putObject("owner")
					.put("login", "acme")
					.put("type", "Organization");
			var security = node.putObject("security_and_analysis");
			repository.forEach(
					(name, on) -> security.putObject(name)
							.put("status", on ? "enabled" : "disabled")
			);
			return node;
		}

		private static JsonNode json(String text) {
			try {
				return MAPPER.readTree(text);
			} catch (JsonProcessingException e) {
				throw new IllegalStateException(e);
			}
		}

		private static ResponseDefinition answer(int code, String body) {
			return ResponseDefinitionBuilder.responseDefinition()
					.withStatus(code)
					.withHeader("Content-Type", "application/json")
					.withBody(body)
					.build();
		}

		@Override
		public boolean applyGlobally() {
			return false;
		}

		@Override
		public String getName() {
			return "security-configurations";
		}

	}

}
