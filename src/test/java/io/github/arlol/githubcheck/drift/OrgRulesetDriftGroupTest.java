package io.github.arlol.githubcheck.drift;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.actual.ActualRuleset;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.Rule;
import io.github.arlol.githubcheck.client.RulesetDetailsResponse;
import io.github.arlol.githubcheck.client.RulesetEnforcement;
import io.github.arlol.githubcheck.client.RulesetTarget;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

/**
 * The rules are {@link RulesetComparison}'s and covered by
 * {@link RulesetDriftGroupTest}; this checks what only an organization ruleset
 * has: the endpoints and the repository conditions.
 */
@ExtendWith(LoopbackWireMock.class)
class OrgRulesetDriftGroupTest {

	private GitHubClient client;

	@BeforeEach
	void setUp(WireMockRuntimeInfo wm) {
		client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
	}

	private static ActualRuleset actual(
			String name,
			RulesetDetailsResponse.Conditions.RepositoryName repositoryName,
			RulesetDetailsResponse.Conditions.RepositoryProperty repositoryProperty,
			List<Rule> rules
	) {
		return ActualTypes.ruleset(
				new RulesetDetailsResponse(
						1L,
						name,
						RulesetTarget.BRANCH,
						RulesetEnforcement.ACTIVE,
						null,
						null,
						null,
						null,
						null,
						null,
						List.of(),
						new RulesetDetailsResponse.Conditions(
								new RulesetDetailsResponse.Conditions.RefName(
										List.of(),
										List.of()
								),
								repositoryName,
								null,
								repositoryProperty
						),
						rules
				)
		);
	}

	private OrgRulesetDriftGroup group(
			Map<String, Drifty.OrgRuleset> desired,
			List<ActualRuleset> actual
	) {
		return new OrgRulesetDriftGroup(desired, actual, client, "my-org");
	}

	@Test
	void noDrift_whenRulesAndConditionsMatch() {
		var wanted = Desired.orgRuleset()
				.withNoForcePushes(true)
				.withRepositoryNameInclude(List.of("~ALL"))
				.withRepositoryPropertyInclude(
						List.of(
								Desired.propertyCondition(
										"team",
										List.of("core")
								)
						)
				);
		var got = actual(
				"main",
				new RulesetDetailsResponse.Conditions.RepositoryName(
						List.of("~ALL"),
						List.of(),
						false
				),
				new RulesetDetailsResponse.Conditions.RepositoryProperty(
						List.of(
								new RulesetDetailsResponse.Conditions.RepositoryProperty.PropertyCondition(
										"team",
										List.of("core"),
										"custom"
								)
						),
						List.of()
				),
				List.of(new Rule.NonFastForward())
		);

		var group = group(Map.of("main", wanted), List.of(got));

		assertThat(group.detect()).isEmpty();
		assertThat(group.name()).isEqualTo(Drifty.OrgGroupName.ORG_RULESETS);
	}

	@Test
	void repositoryConditionsAndRulesAreCompared() {
		var wanted = Desired.orgRuleset()
				.withNoForcePushes(true)
				.withRepositoryNameInclude(List.of("~ALL"))
				.withRepositoryNameExclude(List.of("sandbox"))
				.withRepositoryNameProtected(true)
				.withRepositoryPropertyExclude(
						List.of(
								Desired.propertyCondition(
										"tier",
										List.of("gold")
								)
						)
				);
		var got = actual("main", null, null, List.of());

		var items = group(Map.of("main", wanted), List.of(got)).detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();

		assertThat(items).extracting(DriftItem::path)
				.containsExactlyInAnyOrder(
						"org_rulesets.main.no_force_pushes",
						"org_rulesets.main.repository_name.include",
						"org_rulesets.main.repository_name.exclude",
						"org_rulesets.main.repository_name.protected",
						"org_rulesets.main.repository_property.exclude"
				);
	}

	@Test
	void missingRuleset_isPostedWithTheRepositoryConditions() {
		stubFor(
				post(urlEqualTo("/orgs/my-org/rulesets")).willReturn(
						aResponse().withStatus(201)
								.withBody(
										"{\"id\": 1, \"name\": \"main\", \"rules\": []}"
								)
				)
		);
		var wanted = Desired.orgRuleset()
				.withIncludePatterns(List.of("~DEFAULT_BRANCH"))
				.withRepositoryNameInclude(List.of("~ALL"))
				.withRepositoryNameProtected(true)
				.withRepositoryPropertyInclude(
						List.of(
								Desired.propertyCondition(
										"team",
										List.of("core")
								)
						)
				);

		var fixes = group(Map.of("main", wanted), List.of()).detect();

		assertThat(fixes.getFirst().fix().execute().unfixedItems()).isEmpty();
		verify(
				postRequestedFor(urlEqualTo("/orgs/my-org/rulesets"))
						.withRequestBody(
								equalToJson(
										"""
																								{
																								  "name": "main",
																								  "target": "branch",
																								  "enforcement": "active",
												"bypass_actors": [],
																								  "conditions": {
																								    "ref_name": {"include": ["~DEFAULT_BRANCH"], "exclude": []},
																								    "repository_name": {"include": ["~ALL"], "exclude": [], "protected": true},
																								    "repository_property": {
																								      "include": [{"name": "team", "property_values": ["core"], "source": "custom"}],
																								      "exclude": []
																								    }
																								  },
																								  "rules": []
																								}
																								"""
								)
						)
		);
	}

	@Test
	void driftedRuleset_isPutWithoutAPropertyConditionWhenNoneIsNamed() {
		stubFor(
				put(urlEqualTo("/orgs/my-org/rulesets/1")).willReturn(
						aResponse().withStatus(200)
								.withBody(
										"{\"id\": 1, \"name\": \"main\", \"rules\": []}"
								)
				)
		);
		var wanted = Desired.orgRuleset().withDeletion(true);
		var got = actual("main", null, null, List.of());

		var fixes = group(Map.of("main", wanted), List.of(got)).detect();

		assertThat(fixes.getFirst().fix().execute().unfixedItems()).isEmpty();
		verify(
				putRequestedFor(urlEqualTo("/orgs/my-org/rulesets/1"))
						.withRequestBody(
								equalToJson(
										"""
																		{
																		  "name": "main",
																		  "target": "branch",
																		  "enforcement": "active",
												"bypass_actors": [],
																		  "conditions": {
																		    "ref_name": {"include": [], "exclude": []},
																		    "repository_name": {"include": [], "exclude": []}
																		  },
																		  "rules": [{"type": "deletion"}]
																		}
																		"""
								)
						)
		);
	}

	@Test
	void aRulesetWithAnUnknownRuleIsReportedAndNeverWritten() {
		var got = actual(
				"main",
				null,
				null,
				List.of(new Rule.Unknown("secret_scanning"))
		);

		// The conditions are this group's own comparison, so they have to be
		// held back with the rest.
		var wanted = Desired.orgRuleset()
				.withDeletion(true)
				.withRepositoryNameInclude(List.of("~ALL"));
		assertThat(group(Map.of("main", wanted), List.of(got)).detect())
				.singleElement()
				.satisfies(fix -> {
					assertThat(fix.actionable()).isFalse();
					assertThat(fix.fix().execute().unfixedItems())
							.extracting(u -> u.item().message())
							.contains(
									"org_rulesets.main.rules extra: [secret_scanning]"
							)
							.hasSize(3);
				});
		verify(0, putRequestedFor(anyUrl()));
	}

	@Test
	void aWithheldBypassListIsReportedAsUnreadable() {
		var withheld = ActualTypes.ruleset(
				new RulesetDetailsResponse(
						1L,
						"main",
						RulesetTarget.BRANCH,
						RulesetEnforcement.ACTIVE,
						null,
						null,
						null,
						null,
						null,
						null,
						null,
						null,
						List.of()
				)
		);

		assertThat(
				group(Map.of("main", Desired.orgRuleset()), List.of(withheld))
						.detect()
		).singleElement().satisfies(fix -> {
			assertThat(fix.actionable()).isFalse();
			assertThat(fix.items()).singleElement()
					.isInstanceOf(DriftItem.Unavailable.class)
					.extracting(DriftItem::path)
					.isEqualTo("org_rulesets.main.bypass_actors");
		});
	}

	@Test
	void extraRuleset_isDeleted() {
		stubFor(
				delete(urlEqualTo("/orgs/my-org/rulesets/1"))
						.willReturn(aResponse().withStatus(204))
		);

		var fixes = group(
				Map.of(),
				List.of(actual("stray", null, null, List.of()))
		).detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.singleElement()
				.isInstanceOf(DriftItem.SectionExtra.class);
		assertThat(fixes.getFirst().fix().execute().unfixedItems()).isEmpty();
		verify(deleteRequestedFor(urlEqualTo("/orgs/my-org/rulesets/1")));
	}

	/**
	 * A repository-target ruleset selects repositories, not refs: the body
	 * carries the repository name condition and no ref-name one, and one GitHub
	 * answers without a ref-name condition compares clean.
	 */
	@Test
	void repositoryTargetRuleset_isSentWithoutARefNameCondition() {
		stubFor(
				post(urlEqualTo("/orgs/my-org/rulesets")).willReturn(
						aResponse().withStatus(201)
								.withHeader("Content-Type", "application/json")
								.withBody(
										"""
												{"id": 3, "name": "settings", "target": "repository", "rules": []}
												"""
								)
				)
		);
		var wanted = Desired.orgRuleset()
				.withTarget(Drifty.RulesetTarget.REPOSITORY)
				.withRepositoryNameInclude(List.of("~ALL"));
		var got = ActualTypes.ruleset(
				new RulesetDetailsResponse(
						3L,
						"settings",
						RulesetTarget.REPOSITORY,
						RulesetEnforcement.ACTIVE,
						null,
						null,
						null,
						null,
						null,
						null,
						List.of(),
						new RulesetDetailsResponse.Conditions(
								null,
								new RulesetDetailsResponse.Conditions.RepositoryName(
										List.of("~ALL"),
										List.of(),
										false
								),
								null,
								null
						),
						List.of()
				)
		);

		assertThat(group(Map.of("settings", wanted), List.of(got)).detect())
				.isEmpty();

		var result = group(Map.of("settings", wanted), List.of()).detect()
				.getFirst()
				.fix()
				.execute();

		assertThat(result.unfixedItems()).isEmpty();
		verify(
				postRequestedFor(
						urlEqualTo("/orgs/my-org/rulesets")
				).withRequestBody(
						equalToJson(
								"""
																						{
																							"name": "settings",
																							"target": "repository",
																							"enforcement": "active",
										"bypass_actors": [],
																							"conditions": {
																								"repository_name": {"include": ["~ALL"], "exclude": []}
																							},
																							"rules": []
																						}
																						""",
								true,
								false
						)
				)
		);
	}

	@Test
	void anExtraRulesetStaysWhenACreateFailed() {
		stubFor(post(anyUrl()).willReturn(aResponse().withStatus(422)));
		stubFor(delete(anyUrl()).willReturn(aResponse().withStatus(204)));
		var group = group(
				Map.of("new", Desired.orgRuleset()),
				List.of(actual("old", null, null, List.of()))
		);

		var outcome = DriftFixer.applyFixes(Map.of(group, group.detect()));

		assertThat(outcome.fixed()).isEmpty();
		assertThat(outcome.unfixed()).hasSize(2);
		verify(0, deleteRequestedFor(anyUrl()));
	}

	@Test
	void aRulesetInAnotherCaseIsRenamed() {
		stubFor(
				put(anyUrl()).willReturn(
						aResponse().withStatus(200)
								.withBody(
										"{\"id\": 1, \"name\": \"main\", \"rules\": []}"
								)
				)
		);
		var group = group(
				Map.of("main", Desired.orgRuleset()),
				List.of(actual("Main", null, null, List.of()))
		);

		var outcome = DriftFixer.applyFixes(Map.of(group, group.detect()));

		assertThat(outcome.unfixed()).isEmpty();
		assertThat(outcome.fixed()).extracting(DriftItem::path)
				.containsExactly("org_rulesets.main.name");
		verify(putRequestedFor(urlEqualTo("/orgs/my-org/rulesets/1")));
	}

	/** No classic protection can move here, so only a failed write holds. */
	@Test
	void anExtraRulesetGoesWhateverIsOnlyReported() {
		stubFor(delete(anyUrl()).willReturn(aResponse().withStatus(204)));
		var group = group(
				Map.of("main", Desired.orgRuleset()),
				List.of(
						actual(
								"main",
								null,
								null,
								List.of(new Rule.Unknown("secret_scanning"))
						),
						actual("old", null, null, List.of())
				)
		);

		var outcome = DriftFixer.applyFixes(Map.of(group, group.detect()));

		assertThat(outcome.unfixed()).isNotEmpty();
		assertThat(outcome.fixed()).extracting(DriftItem::path)
				.containsExactly("org_rulesets.old");
	}

}
