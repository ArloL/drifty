package io.github.arlol.githubcheck.drift;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.CheckResult;
import io.github.arlol.githubcheck.actual.ActualCustomProperty;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

@ExtendWith(LoopbackWireMock.class)
class OrgCustomPropertiesDriftGroupTest {

	private GitHubClient client;

	@BeforeEach
	void setUp(WireMockRuntimeInfo wm) {
		client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
	}

	private OrgCustomPropertiesDriftGroup group(
			Map<String, Drifty.CustomProperty> desired,
			List<ActualCustomProperty> actual
	) {
		return new OrgCustomPropertiesDriftGroup(
				desired,
				actual,
				client,
				"my-org"
		);
	}

	private static ActualCustomProperty stringProperty(String name) {
		return new ActualCustomProperty(
				name,
				"string",
				false,
				null,
				List.of(),
				"",
				List.of(),
				"org_actors",
				null,
				null
		);
	}

	@Test
	void noDrift_whenDefinitionMatches() {
		var group = group(
				Map.of(
						"tier",
						Desired.customProperty(
								Drifty.CustomPropertyValueType.STRING
						)
				),
				List.of(stringProperty("tier"))
		);

		assertThat(group.detect()).flatExtracting(DriftFix::items).isEmpty();
		assertThat(group.name())
				.isEqualTo(Drifty.OrgGroupName.ORG_CUSTOM_PROPERTIES);
	}

	@Test
	void regex_isComparedBothWays() {
		var withRegex = Desired
				.customProperty(Drifty.CustomPropertyValueType.STRING)
				.withRegex("^v[0-9]+$");
		var github = stringProperty("tier");
		var githubWithRegex = new ActualCustomProperty(
				"tier",
				"string",
				false,
				null,
				List.of(),
				"",
				List.of(),
				"org_actors",
				"^v[0-9]+$",
				null
		);

		assertThat(group(Map.of("tier", withRegex), List.of(github)).detect())
				.flatExtracting(DriftFix::items)
				.extracting(DriftItem::path)
				.containsExactly("org_custom_properties.tier.regex");
		assertThat(
				group(
						Map.of(
								"tier",
								Desired.customProperty(
										Drifty.CustomPropertyValueType.STRING
								)
						),
						List.of(githubWithRegex)
				).detect()
		).flatExtracting(DriftFix::items)
				.extracting(DriftItem::path)
				.containsExactly("org_custom_properties.tier.regex");
		assertThat(
				group(Map.of("tier", withRegex), List.of(githubWithRegex))
						.detect()
		).flatExtracting(DriftFix::items).isEmpty();
	}

	@Test
	void everyFieldIsCompared_andMultiSelectDefaultsAgainstTheList() {
		var wanted = Desired
				.customProperty(Drifty.CustomPropertyValueType.MULTI_SELECT)
				.withRequired(true)
				.withDefaultValues(List.of("a"))
				.withDescription("tags")
				.withAllowedValues(List.of("a", "b"))
				.withValuesEditableBy(
						Drifty.CustomPropertyEditableBy.ORG_AND_REPO_ACTORS
				);

		var items = group(
				Map.of("tags", wanted),
				List.of(stringProperty("tags"))
		).detect().stream().flatMap(f -> f.items().stream()).toList();

		assertThat(items).extracting(DriftItem::path)
				.containsExactlyInAnyOrder(
						"org_custom_properties.tags.value_type",
						"org_custom_properties.tags.required",
						"org_custom_properties.tags.default_value",
						"org_custom_properties.tags.description",
						"org_custom_properties.tags.allowed_values",
						"org_custom_properties.tags.values_editable_by"
				);
	}

	@Test
	void missingDefinition_isPutWithAllowedValuesOnlyForSelectTypes() {
		stubFor(
				put(urlPathEqualTo("/orgs/my-org/properties/schema/tier"))
						.willReturn(aResponse().withStatus(200).withBody("{}"))
		);
		stubFor(
				put(urlPathEqualTo("/orgs/my-org/properties/schema/note"))
						.willReturn(aResponse().withStatus(200).withBody("{}"))
		);
		var group = group(
				Map.of(
						"tier",
						Desired.customProperty(
								Drifty.CustomPropertyValueType.SINGLE_SELECT
						)
								.withDefaultValue("gold")
								.withAllowedValues(List.of("gold", "silver")),
						"note",
						Desired.customProperty(
								Drifty.CustomPropertyValueType.STRING
						).withRegex("^[A-Z]")
				),
				List.of()
		);

		var fixes = group.detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.allMatch(item -> item instanceof DriftItem.SectionMissing);
		for (var fix : fixes) {
			assertThat(fix.fix().execute().unfixedItems()).isEmpty();
		}
		verify(
				putRequestedFor(
						urlPathEqualTo("/orgs/my-org/properties/schema/tier")
				).withRequestBody(equalToJson("""
						{"value_type": "single_select", "required": false,
						 "default_value": "gold", "description": null,
						 "allowed_values": ["gold", "silver"],
						 "values_editable_by": "org_actors", "regex": null}
						"""))
		);
		verify(
				putRequestedFor(
						urlPathEqualTo("/orgs/my-org/properties/schema/note")
				).withRequestBody(equalToJson("""
						{"value_type": "string", "required": false,
						 "default_value": null, "description": null,
						 "values_editable_by": "org_actors", "regex": "^[A-Z]"}
						"""))
		);
	}

	@Test
	void extraDefinition_isReportedAndNeverDeleted() {
		var fixes = group(Map.of(), List.of(stringProperty("stray"))).detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.singleElement()
				.isInstanceOf(DriftItem.SectionExtra.class);
		assertThat(fixes.getFirst().fix().execute().unfixedItems())
				.singleElement()
				.extracting(FixResult.Unfixed::reason)
				.asString()
				.contains("does not delete custom properties");
	}

	private static ActualCustomProperty explicitProperty() {
		var base = stringProperty("tier");
		return new ActualCustomProperty(
				base.name(),
				base.valueType(),
				true,
				"gold",
				base.defaultValues(),
				base.description(),
				base.allowedValues(),
				base.valuesEditableBy(),
				base.regex(),
				true
		);
	}

	@Test
	void requireExplicitValuesIsComparedOnlyWhereDeclared() {
		var wanted = Desired
				.customProperty(Drifty.CustomPropertyValueType.STRING)
				.withRequired(true)
				.withDefaultValue("gold");

		assertThat(
				group(Map.of("tier", wanted), List.of(explicitProperty()))
						.detect()
		).flatExtracting(DriftFix::items).isEmpty();
		assertThat(
				group(
						Map.of("tier", wanted.withRequireExplicitValues(false)),
						List.of(explicitProperty())
				).detect()
		).flatExtracting(DriftFix::items)
				.extracting(DriftItem::path)
				.containsExactly(
						"org_custom_properties.tier.require_explicit_values"
				);
	}

	/** Left out, the PUT switches it off. */
	@Test
	void aFixSendsRequireExplicitValuesAsDeclaredOrAsGitHubHasIt() {
		stubFor(
				put(urlPathEqualTo("/orgs/my-org/properties/schema/tier"))
						.willReturn(aResponse().withStatus(200).withBody("{}"))
		);
		var wanted = Desired
				.customProperty(Drifty.CustomPropertyValueType.STRING)
				.withRequired(true)
				.withDefaultValue("gold")
				.withDescription("new");

		for (var declared : List
				.of(wanted, wanted.withRequireExplicitValues(false))) {
			group(Map.of("tier", declared), List.of(explicitProperty()))
					.detect()
					.getFirst()
					.fix()
					.execute();
		}

		for (boolean sent : List.of(true, false)) {
			verify(
					putRequestedFor(
							urlPathEqualTo(
									"/orgs/my-org/properties/schema/tier"
							)
					).withRequestBody(equalToJson("""
							{"value_type": "string", "required": true,
							 "default_value": "gold", "description": "new",
							 "values_editable_by": "org_actors", "regex": null,
							 "require_explicit_values": %s}
							""".formatted(sent)))
			);
		}
	}

	/** GitHub refuses the pair with a 422 that does not say what to do. */
	@Test
	void anOptionalPropertyNeedsExplicitValuesDeclaredOff() {
		stubFor(
				put(urlPathEqualTo("/orgs/my-org/properties/schema/tier"))
						.willReturn(aResponse().withStatus(200).withBody("{}"))
		);
		var optional = Desired
				.customProperty(Drifty.CustomPropertyValueType.STRING)
				.withDefaultValue("gold");
		String reason = "GitHub has it on, and takes that only on a required property: declare requireExplicitValues = false";

		var fix = group(Map.of("tier", optional), List.of(explicitProperty()))
				.detect()
				.getFirst();

		assertThat(fix.actionable()).isFalse();
		assertThat(fix.items()).extracting(DriftItem::message)
				.containsExactly(
						"org_custom_properties.tier.required: want=false got=true",
						"org_custom_properties.tier.require_explicit_values: "
								+ reason
				);
		assertThat(fix.fix().execute().unfixedItems()).hasSize(2)
				.allSatisfy(unfixed -> {
					assertThat(unfixed.reason()).isEqualTo(reason);
					assertThat(unfixed.outcome())
							.isEqualTo(CheckResult.Outcome.FAILED);
				});
		verify(0, anyRequestedFor(anyUrl()));

		var declared = group(
				Map.of("tier", optional.withRequireExplicitValues(false)),
				List.of(explicitProperty())
		).detect().getFirst();

		assertThat(declared.fix().execute().unfixedItems()).isEmpty();
		verify(
				putRequestedFor(
						urlPathEqualTo("/orgs/my-org/properties/schema/tier")
				).withRequestBody(equalToJson("""
						{"value_type": "string", "required": false,
						 "default_value": "gold", "description": null,
						 "values_editable_by": "org_actors", "regex": null,
						 "require_explicit_values": false}
						"""))
		);
	}

}
