package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.http.RequestMethod;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.SettingsServer;

class OrgOidcCustomPropertiesTest {

	private static final String PATH = "/actions/oidc/customization/properties/repo";
	private static final String GROUP = "org_oidc_custom_properties";

	private static final SettingsServer GITHUB = new SettingsServer();

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(GITHUB))
			.build();

	@BeforeEach
	void setUp() {
		GITHUB.reset();
		GITHUB.serve(PATH, """
				[{"custom_property_name": "tier",
				  "inclusion_source": "organization"},
				 {"custom_property_name": "unit",
				  "inclusion_source": "enterprise"}]
				""", 201, (value, body) -> {
			ArrayNode properties = value.deepCopy();
			properties.addObject()
					.setAll(
							((ObjectNode) body.deepCopy())
									.put("inclusion_source", "organization")
					);
			return properties;
		});
		wm.stubFor(any(anyUrl()).willReturn(ok()));
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme"))
						.willReturn(okJson("{\"login\": \"acme\"}"))
		);
	}

	@Test
	void undeclaredSendsNothing() {
		assertThat(run(true, null).status()).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
	}

	/** The order says nothing, and what the enterprise includes is there. */
	@Test
	void whatIsThereIsNoDrift() {
		assertThat(run(false, List.of("tier")).diffs()).isEmpty();
		assertThat(run(false, List.of("unit", "tier")).diffs()).isEmpty();
		assertThat(GITHUB.requests())
				.containsExactly("GET " + PATH, "GET " + PATH);
	}

	@Test
	void aFixAddsEachMissingOne() {
		var wanted = List.of("tier", "region", "cost_center");
		assertThat(run(false, wanted).diffs()).containsExactly(
				GROUP + ".region: missing",
				GROUP + ".cost_center: missing"
		);

		assertThat(run(true, wanted).fixReports()).hasSize(2)
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.writes()).containsExactly(
				"POST " + PATH + " {\"custom_property_name\":\"region\"}",
				"POST " + PATH + " {\"custom_property_name\":\"cost_center\"}"
		);
		assertThat(run(false, wanted).diffs()).isEmpty();
	}

	/** A login that asks for it would fail. */
	@Test
	void anExtraOneIsReportedAndNeverRemoved() {
		CheckResult.Entry entry = run(false, List.of());

		assertThat(entry.diffs())
				.containsExactly(GROUP + ".tier: extra (should not exist)");
		assertThat(entry.fixPreview()).isEmpty();
		assertThat(messages(run(true, List.of()))).singleElement()
				.asString()
				.contains("LEFT ALONE (drifty does not take a property out");
		assertThat(GITHUB.writes()).isEmpty();
	}

	/** One without a definition, say. */
	@Test
	void aRefusedOneDoesNotStopTheOther() {
		GITHUB.refuse(
				body -> body.path("custom_property_name")
						.asText()
						.equals("nope")
		);

		assertThat(messages(run(true, List.of("tier", "nope", "region"))))
				.hasSize(2)
				.anyMatch(m -> m.equals(GROUP + ".region: FIXED"))
				.anyMatch(m -> m.startsWith(GROUP + ".nope: FAILED (HTTP 422"));
	}

	@Test
	void aRefusedReadIsReportedOnTheSettingAlone() {
		GITHUB.fail(PATH, 403, "{\"message\": \"Not for you\"}");

		assertThat(run(false, List.of("tier")).diffs()).containsExactly(
				GROUP + ": want=[tier] unavailable: HTTP 403 GET " + PATH
						+ " on acme: Not for you"
		);
		assertThat(messages(run(true, List.of("tier")))).hasSize(1);
		assertThat(GITHUB.writes()).isEmpty();
	}

	@Test
	void aNewPropertyIsDefinedBeforeItGoesIntoTheToken() {
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme/properties/schema"))
						.willReturn(okJson("[]"))
		);

		run(
				true,
				Desired.organization()
						.withCustomProperties(
								Map.of(
										"region",
										Desired.customProperty(
												Drifty.CustomPropertyValueType.STRING
										)
								)
						)
						.withOidcCustomProperties(List.of("tier", "region")),
				Drifty.OrgGroupName.ORG_CUSTOM_PROPERTIES,
				Drifty.OrgGroupName.ORG_OIDC_CUSTOM_PROPERTIES
		);

		assertThat(
				wm.getAllServeEvents()
						.stream()
						.map(ServeEvent::getRequest)
						.filter(r -> !RequestMethod.GET.equals(r.getMethod()))
						.map(r -> r.getMethod() + " " + r.getUrl())
						.toList()
						.reversed()
		).containsExactly(
				"PUT /orgs/acme/properties/schema/region",
				"POST /orgs/acme" + PATH
		);
	}

	private static CheckResult.Entry run(
			boolean fix,
			@Nullable List<String> properties
	) {
		return run(
				fix,
				Desired.organization().withOidcCustomProperties(properties),
				Drifty.OrgGroupName.ORG_OIDC_CUSTOM_PROPERTIES
		);
	}

	private static CheckResult.Entry run(
			boolean fix,
			Drifty.Organization desired,
			Drifty.OrgGroupName... groups
	) {
		CheckResult.Entry entry = new OrganizationChecker(
				new GitHubClient(
						wm.getRuntimeInfo().getHttpBaseUrl(),
						"test-token"
				),
				fix,
				Map.of(),
				new DriftyState()
		).check(
				"acme",
				desired.withManaged(
						new Drifty.OrgManaged(
								Drifty.ManageMode.ONLY,
								List.of(groups)
						)
				),
				List.of()
		);
		assertThat(entry.error()).isNull();
		return entry;
	}

	private static List<String> messages(CheckResult.Entry entry) {
		return entry.fixReports()
				.stream()
				.map(CheckResult.FixReport::message)
				.toList();
	}

}
