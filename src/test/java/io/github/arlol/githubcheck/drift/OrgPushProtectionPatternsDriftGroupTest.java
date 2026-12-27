package io.github.arlol.githubcheck.drift;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.CheckResult;
import io.github.arlol.githubcheck.actual.ActualPushProtectionPatterns;
import io.github.arlol.githubcheck.actual.ActualPushProtectionPatterns.Pattern;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

@ExtendWith(LoopbackWireMock.class)
class OrgPushProtectionPatternsDriftGroupTest {

	private static final String URL = "/orgs/my-org/secret-scanning/pattern-configurations";
	private static final String GROUP = "org_push_protection_patterns.";

	private GitHubClient client;

	@BeforeEach
	void setUp(WireMockRuntimeInfo wm) {
		client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
	}

	/** A is blocked, B not, C is up to GitHub; of its own only cp_1 counts. */
	private static ActualPushProtectionPatterns patterns(
			@Nullable String version
	) {
		return new ActualPushProtectionPatterns(
				version,
				List.of(
						provider("A", "enabled"),
						provider("B", "disabled"),
						provider("C", "not-set")
				),
				List.of(
						new Pattern("cp_1", "one", "v1", "not-set", "enabled"),
						new Pattern("cp_2", "two", null, "not-set", "not-set")
				),
				null
		);
	}

	private static Pattern provider(String type, String setting) {
		return new Pattern(
				type,
				type.toLowerCase(java.util.Locale.ROOT) + "_slug",
				null,
				"enabled",
				setting
		);
	}

	private OrgPushProtectionPatternsDriftGroup group(
			Map<String, Drifty.PushProtectionSetting> provider,
			Map<String, Drifty.CustomPatternPushProtectionSetting> custom,
			ActualPushProtectionPatterns actual
	) {
		return new OrgPushProtectionPatternsDriftGroup(
				new Drifty.PushProtectionPatterns(provider, custom),
				actual,
				client,
				"my-org"
		);
	}

	private static List<String> messages(DriftGroup<?> group) {
		return group.detect()
				.stream()
				.flatMap(fix -> fix.items().stream())
				.map(DriftItem::message)
				.toList();
	}

	private static List<FixResult.Unfixed> applyAll(DriftGroup<?> group) {
		return DriftFixer.applyFixes(Map.of(group, group.detect())).unfixed();
	}

	private static void stubAnswerAfterwards(String a, String b, String c) {
		stubFor(
				patch(urlPathEqualTo(URL)).willReturn(
						okJson("{\"pattern_config_version\": \"2\"}")
				)
		);
		stubFor(
				get(urlPathEqualTo(URL)).willReturn(
						okJson(
								"""
										{"pattern_config_version": "2",
										 "provider_pattern_overrides": [
										   {"token_type": "A", "setting": "%s"},
										   {"token_type": "B", "setting": "%s"},
										   {"token_type": "C", "setting": "%s"}],
										 "custom_pattern_overrides": [
										   {"token_type": "cp_1", "custom_pattern_version": "v1",
										    "setting": "enabled"},
										   {"token_type": "cp_2", "setting": "not-set"}]}
										"""
										.formatted(a, b, c)
						)
				)
		);
	}

	@Test
	void onlyDeclaredKindsAreCompared() {
		assertThat(messages(group(Map.of(), Map.of(), patterns("1"))))
				.isEmpty();
		assertThat(
				messages(
						group(
								Map.of(
										"A",
										Drifty.PushProtectionSetting.ENABLED,
										"C",
										Drifty.PushProtectionSetting.ENABLED
								),
								Map.of(
										"cp_1",
										Drifty.CustomPatternPushProtectionSetting.DISABLED
								),
								patterns("1")
						)
				)
		).containsExactlyInAnyOrder(
				GROUP + "provider.C: want=enabled got=not-set",
				GROUP + "custom.cp_1: want=disabled got=enabled"
		);
	}

	@Test
	void aFixCarriesTheVersionAndWhatTheOrganizationHasDecided() {
		stubAnswerAfterwards("enabled", "disabled", "enabled");

		assertThat(
				applyAll(
						group(
								Map.of(
										"C",
										Drifty.PushProtectionSetting.ENABLED
								),
								Map.of(),
								patterns("1")
						)
				)
		).isEmpty();
		verify(
				patchRequestedFor(urlPathEqualTo(URL))
						.withRequestBody(equalToJson("""
								{"pattern_config_version": "1",
								 "provider_pattern_settings": [
								   {"token_type": "A",
								    "push_protection_setting": "enabled"},
								   {"token_type": "B",
								    "push_protection_setting": "disabled"},
								   {"token_type": "C",
								    "push_protection_setting": "enabled"}],
								 "custom_pattern_settings": [
								   {"token_type": "cp_1",
								    "custom_pattern_version": "v1",
								    "push_protection_setting": "enabled"}]}
								"""))
		);
	}

	@Test
	void theFirstChangeOfAllHasNoVersion() {
		stubAnswerAfterwards("not-set", "disabled", "not-set");

		assertThat(
				applyAll(
						group(
								Map.of(
										"A",
										Drifty.PushProtectionSetting.NOT_SET
								),
								Map.of(),
								patterns(null)
						)
				)
		).isEmpty();
		verify(
				patchRequestedFor(urlPathEqualTo(URL))
						.withRequestBody(equalToJson("""
								{"provider_pattern_settings": [
								   {"token_type": "A",
								    "push_protection_setting": "not-set"},
								   {"token_type": "B",
								    "push_protection_setting": "disabled"}],
								 "custom_pattern_settings": [
								   {"token_type": "cp_1",
								    "custom_pattern_version": "v1",
								    "push_protection_setting": "enabled"}]}
								"""))
		);
	}

	@Test
	void somebodyElsesChangeIsReportedAndNotOverwritten() {
		stubFor(
				patch(urlPathEqualTo(URL)).willReturn(
						aResponse().withStatus(409)
								.withBody("{\"message\": \"Conflict\"}")
				)
		);

		var unfixed = applyAll(
				group(
						Map.of(
								"A",
								Drifty.PushProtectionSetting.DISABLED,
								"C",
								Drifty.PushProtectionSetting.ENABLED
						),
						Map.of(),
						patterns("1")
				)
		);

		assertThat(unfixed).hasSize(2)
				.allSatisfy(
						it -> assertThat(it.reason())
								.contains("nothing was written", "run drifty")
				);
		verify(1, patchRequestedFor(urlPathEqualTo(URL)));
		verify(0, getRequestedFor(urlPathEqualTo(URL)));
	}

	/** Declared or not: B is in line with the config until the write. */
	@Test
	void aKindTheChangeTakesAlongFailsTheFix() {
		stubAnswerAfterwards("enabled", "not-set", "enabled");

		assertThat(
				applyAll(
						group(
								Map.of(
										"B",
										Drifty.PushProtectionSetting.DISABLED,
										"C",
										Drifty.PushProtectionSetting.ENABLED
								),
								Map.of(),
								patterns("1")
						)
				)
		).singleElement().satisfies(it -> {
			assertThat(it.item().path()).isEqualTo(GROUP + "provider.C");
			assertThat(it.reason())
					.contains("provider.B from disabled to not-set");
		});
	}

	@Test
	void aChangeGitHubIgnoresFailsTheFix() {
		stubAnswerAfterwards("enabled", "disabled", "not-set");

		assertThat(
				applyAll(
						group(
								Map.of(
										"C",
										Drifty.PushProtectionSetting.ENABLED
								),
								Map.of(),
								patterns("1")
						)
				)
		).singleElement()
				.satisfies(
						it -> assertThat(it.reason())
								.contains("still reports not-set")
				);
	}

	@Test
	void anUnknownKindIsReportedAndTheOthersAreWritten() {
		stubAnswerAfterwards("enabled", "disabled", "enabled");
		var group = group(
				Map.of(
						"C",
						Drifty.PushProtectionSetting.ENABLED,
						"a_slug",
						Drifty.PushProtectionSetting.ENABLED
				),
				Map.of(
						"cp_9",
						Drifty.CustomPatternPushProtectionSetting.ENABLED
				),
				patterns("1")
		);

		assertThat(messages(group)).contains(
				GROUP + "provider.a_slug: GitHub lists no such pattern; declare it as \"A\"",
				GROUP + "custom.cp_9: GitHub lists no such pattern"
		);
		assertThat(applyAll(group))
				.allMatch(it -> it.outcome() == CheckResult.Outcome.FAILED)
				.extracting(it -> it.item().path())
				.containsExactlyInAnyOrder(
						GROUP + "provider.a_slug",
						GROUP + "custom.cp_9"
				);
		verify(1, patchRequestedFor(urlPathEqualTo(URL)));
	}

	@Test
	void aCustomPatternWithoutAVersionIsOnlyReported() {
		var group = group(
				Map.of(),
				Map.of(
						"cp_2",
						Drifty.CustomPatternPushProtectionSetting.ENABLED
				),
				patterns("1")
		);

		assertThat(messages(group)).containsExactly(
				GROUP + "custom.cp_2: want=enabled got=not-set"
		);
		assertThat(applyAll(group)).singleElement().satisfies(it -> {
			assertThat(it.isLeftAlone()).isTrue();
			assertThat(it.reason()).contains("may not be published");
		});
		verify(0, patchRequestedFor(urlPathEqualTo(URL)));
	}

	@Test
	void withoutThePlanWhatIsDeclaredIsUnavailable() {
		var group = group(
				Map.of("A", Drifty.PushProtectionSetting.DISABLED),
				Map.of(),
				ActualPushProtectionPatterns.unavailable("no plan")
		);

		assertThat(messages(group)).containsExactly(
				GROUP + "provider.A: want=disabled unavailable: no plan"
		);
		assertThat(group.detect()).noneMatch(DriftFix::actionable);
	}

}
