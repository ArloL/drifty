package io.github.arlol.githubcheck.drift;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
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

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.CheckResult;
import io.github.arlol.githubcheck.actual.ActualRuleset;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.Rule;
import io.github.arlol.githubcheck.client.RulesetDetailsResponse;
import io.github.arlol.githubcheck.client.RulesetEnforcement;
import io.github.arlol.githubcheck.client.RulesetTarget;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;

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

	private static final RulesetDetailsResponse.Conditions.RepositoryName EVERY_REPOSITORY = names(
			List.of("~ALL"),
			List.of(),
			false
	);

	private static RulesetDetailsResponse.Conditions.RepositoryName names(
			List<String> include,
			List<String> exclude,
			boolean isProtected
	) {
		return new RulesetDetailsResponse.Conditions.RepositoryName(
				include,
				exclude,
				isProtected
		);
	}

	private static RulesetDetailsResponse.Conditions.RepositoryId ids(
			Long... ids
	) {
		return new RulesetDetailsResponse.Conditions.RepositoryId(List.of(ids));
	}

	private static ActualRuleset actual(
			String name,
			RulesetDetailsResponse.Conditions.RepositoryName repositoryName,
			RulesetDetailsResponse.Conditions.RepositoryId repositoryId,
			RulesetDetailsResponse.Conditions.RepositoryProperty repositoryProperty,
			List<Rule> rules
	) {
		return actual(
				name,
				repositoryName,
				repositoryId,
				repositoryProperty,
				rules,
				Map.of(11L, "api", 12L, "web")
		);
	}

	private static ActualRuleset actual(
			String name,
			RulesetDetailsResponse.Conditions.RepositoryName repositoryName,
			RulesetDetailsResponse.Conditions.RepositoryId repositoryId,
			RulesetDetailsResponse.Conditions.RepositoryProperty repositoryProperty,
			List<Rule> rules,
			Map<Long, String> repositoryNames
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
								repositoryId,
								repositoryProperty
						),
						rules
				),
				repositoryNames
		);
	}

	/** One that covers every repository. */
	private static ActualRuleset actual(String name, List<Rule> rules) {
		return actual(name, EVERY_REPOSITORY, null, null, rules);
	}

	private static Drifty.OrgRuleset selected(String... repositories) {
		return Desired.orgRuleset()
				.withRepositoryNameInclude(List.of())
				.withRepositories(List.of(repositories));
	}

	private OrgRulesetDriftGroup group(
			Map<String, Drifty.OrgRuleset> desired,
			List<ActualRuleset> actual
	) {
		return group(
				desired,
				actual,
				Map.of("api", 11L, "web", 12L, "docs", 13L)
		);
	}

	private OrgRulesetDriftGroup group(
			Map<String, Drifty.OrgRuleset> desired,
			List<ActualRuleset> actual,
			Map<String, Long> repositoryIds
	) {
		return new OrgRulesetDriftGroup(
				desired,
				actual,
				repositoryIds,
				client,
				"my-org"
		);
	}

	private static Drifty.OrgRuleset byTeam() {
		return Desired.orgRuleset()
				.withRepositoryNameInclude(List.of())
				.withRepositoryPropertyInclude(
						List.of(
								Desired.propertyCondition(
										"team",
										List.of("core")
								)
						)
				);
	}

	private static RulesetDetailsResponse.Conditions.RepositoryProperty team() {
		return new RulesetDetailsResponse.Conditions.RepositoryProperty(
				List.of(
						new RulesetDetailsResponse.Conditions.RepositoryProperty.PropertyCondition(
								"team",
								List.of("core"),
								"custom"
						)
				),
				List.of()
		);
	}

	@Test
	void noDrift_whenRulesAndConditionsMatch() {
		var rules = List.<Rule>of(new Rule.NonFastForward());
		var desired = Map.of(
				"all",
				Desired.orgRuleset().withNoForcePushes(true),
				"team",
				byTeam().withNoForcePushes(true)
		);

		var group = group(
				desired,
				List.of(
						actual("all", rules),
						actual("team", null, null, team(), rules)
				)
		);

		assertThat(group.detect()).isEmpty();
		assertThat(group.name()).isEqualTo(Drifty.OrgGroupName.ORG_RULESETS);
	}

	/** What drifty used to send; GitHub may then cover no repository. */
	@Test
	void anEmptyNameConditionBesideTheDeclaredKindIsDrift() {
		var got = actual(
				"main",
				names(List.of(), List.of(), false),
				null,
				team(),
				List.of()
		);

		assertThat(group(Map.of("main", byTeam()), List.of(got)).detect())
				.flatExtracting(DriftFix::items)
				.extracting(DriftItem::message)
				.containsExactly(
						"org_rulesets.main.repository_name: extra (should not exist): an empty list"
				);
		assertThat(group(Map.of(), List.of(got)).detect()).singleElement()
				.extracting(DriftFix::actionable)
				.isEqualTo(false);
	}

	@Test
	void repositoryConditionsAndRulesAreCompared() {
		var wanted = Desired.orgRuleset()
				.withNoForcePushes(true)
				.withRepositoryNameInclude(List.of("~ALL"))
				.withRepositoryNameExclude(List.of("sandbox"))
				.withRepositoryNameProtected(true);
		var got = actual(
				"main",
				names(List.of("web"), List.of(), false),
				null,
				team(),
				List.of()
		);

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
						"org_rulesets.main.repository_property.include"
				);
	}

	@Test
	void missingRuleset_isPostedWithTheRepositoryConditions() {
		stubFor(
				post(urlEqualTo("/orgs/my-org/rulesets")).willReturn(
						PatchResponse.applying("{\"id\": 1}").withStatus(201)
				)
		);
		var wanted = Desired.orgRuleset()
				.withIncludePatterns(List.of("~DEFAULT_BRANCH"))
				.withRepositoryNameInclude(List.of("~ALL"))
				.withRepositoryNameProtected(true);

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
																								    "repository_name": {"include": ["~ALL"], "exclude": [], "protected": true}
																								  },
																								  "rules": []
																								}
																								"""
								)
						)
		);
	}

	/** GitHub takes a name, an id or a property condition, never two. */
	@Test
	void aRulesetByPropertyIsSentWithoutANameCondition() {
		stubFor(
				put(anyUrl()).willReturn(PatchResponse.applying("{\"id\": 1}"))
		);

		var fixes = group(
				Map.of("main", byTeam()),
				List.of(actual("main", List.of()))
		).detect();

		assertThat(fixes.getFirst().fix().execute().unfixedItems()).isEmpty();
		verify(
				putRequestedFor(urlEqualTo("/orgs/my-org/rulesets/1"))
						.withRequestBody(
								matchingJsonPath(
										"$.conditions",
										equalToJson(
												"""
														{"ref_name": {"include": [], "exclude": []},
														 "repository_property": {
														   "include": [{"name": "team", "property_values": ["core"], "source": "custom"}],
														   "exclude": []}}
														"""
										)
								)
						)
		);
	}

	@Test
	void driftedRuleset_isPutWithoutAPropertyConditionWhenNoneIsNamed() {
		stubFor(
				put(urlEqualTo("/orgs/my-org/rulesets/1"))
						.willReturn(PatchResponse.applying("{\"id\": 1}"))
		);
		var wanted = Desired.orgRuleset().withDeletion(true);
		var got = actual("main", List.of());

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
																		    "repository_name": {"include": ["~ALL"], "exclude": []}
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
		var got = actual("main", List.of(new Rule.Unknown("secret_scanning")));

		// The conditions are this group's own comparison, so they have to be
		// held back with the rest.
		var wanted = Desired.orgRuleset()
				.withDeletion(true)
				.withRepositoryNameInclude(List.of("web"));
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
						new RulesetDetailsResponse.Conditions(
								null,
								EVERY_REPOSITORY,
								null,
								null
						),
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

		var fixes = group(Map.of(), List.of(actual("stray", List.of())))
				.detect();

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
						PatchResponse.applying("{\"id\": 3}").withStatus(201)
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
				List.of(actual("old", List.of()))
		);

		var outcome = DriftFixer.applyFixes(Map.of(group, group.detect()));

		assertThat(outcome.fixed()).isEmpty();
		assertThat(outcome.unfixed()).hasSize(2);
		verify(0, deleteRequestedFor(anyUrl()));
	}

	@Test
	void aRulesetInAnotherCaseIsRenamed() {
		stubFor(
				put(anyUrl()).willReturn(PatchResponse.applying("{\"id\": 1}"))
		);
		var group = group(
				Map.of("main", Desired.orgRuleset()),
				List.of(actual("Main", List.of()))
		);

		var outcome = DriftFixer.applyFixes(Map.of(group, group.detect()));

		assertThat(outcome.unfixed()).isEmpty();
		assertThat(outcome.fixed()).extracting(DriftItem::path)
				.containsExactly("org_rulesets.main.name");
		verify(putRequestedFor(urlEqualTo("/orgs/my-org/rulesets/1")));
	}

	/** The extra one may be all that protects what the declared one should. */
	@Test
	void anExtraRulesetStaysWhileADeclaredOneCannotBeWritten() {
		stubFor(delete(anyUrl()).willReturn(aResponse().withStatus(204)));
		var old = actual(
				"old",
				null,
				ids(12L),
				null,
				List.of(new Rule.NonFastForward())
		);

		for (var main : List.of(
				actual("main", null, ids(11L, 99L), null, List.of()),
				actual(
						"main",
						null,
						ids(11L),
						null,
						List.of(new Rule.Unknown("secret_scanning"))
				)
		)) {
			var group = group(
					Map.of(
							"main",
							selected("api", "web").withNoForcePushes(true)
					),
					List.of(main, old)
			);
			var drifts = Map.of(group, group.detect());

			assertThat(DriftFixer.fixPreview(drifts)).isEmpty();
			var outcome = DriftFixer.applyFixes(drifts);

			assertThat(outcome.fixed()).isEmpty();
			assertThat(outcome.unfixed()).extracting(u -> u.item().path())
					.contains("org_rulesets.old");
		}
		verify(0, anyRequestedFor(anyUrl()));
	}

	/**
	 * What is wrong with another extra one says nothing about a declared one.
	 */
	@Test
	void anExtraRulesetGoesBesideOneThatIsOnlyReported() {
		stubFor(delete(anyUrl()).willReturn(aResponse().withStatus(204)));
		var group = group(
				Map.of(),
				List.of(
						actual("hidden", null, ids(99L), null, List.of()),
						actual("old", List.of())
				)
		);

		var outcome = DriftFixer.applyFixes(Map.of(group, group.detect()));

		assertThat(outcome.fixed()).extracting(DriftItem::path)
				.containsExactly("org_rulesets.old");
	}

	@Test
	void selectedRepositoriesAreSentByIdAndNothingElseNamesRepositories() {
		stubFor(
				post(anyUrl()).willReturn(
						PatchResponse.applying("{\"id\": 1}").withStatus(201)
				)
		);

		var fixes = group(Map.of("main", selected("Web", "api")), List.of())
				.detect();

		assertThat(fixes.getFirst().fix().execute().unfixedItems()).isEmpty();
		verify(
				postRequestedFor(
						urlEqualTo("/orgs/my-org/rulesets")
				).withRequestBody(
						matchingJsonPath("$.conditions", equalToJson("""
								{"ref_name": {"include": [], "exclude": []},
								 "repository_id": {"repository_ids": [12, 11]}}
								"""))
				)
		);
	}

	/** GitHub finds a repository in any case, so the case is not compared. */
	@Test
	void selectedRepositoriesAreComparedByName() {
		var got = actual("main", null, ids(11L, 12L), null, List.of());

		assertThat(
				group(Map.of("main", selected("Web", "api")), List.of(got))
						.detect()
		).isEmpty();
		assertThat(
				group(Map.of("main", selected("api", "docs")), List.of(got))
						.detect()
		).flatExtracting(DriftFix::items)
				.extracting(DriftItem::message)
				.containsExactly(
						"org_rulesets.main.repositories missing: [docs], extra: [web]"
				);
		assertThat(
				group(Map.of("main", Desired.orgRuleset()), List.of(got))
						.detect()
		).flatExtracting(DriftFix::items)
				.extracting(DriftItem::message)
				.containsExactly(
						"org_rulesets.main.repositories extra: [api, web]",
						"org_rulesets.main.repository_name.include missing: [~ALL]"
				);
	}

	/** Sending the others would cover fewer than the config asks for. */
	@Test
	void aSelectedRepositoryGitHubDoesNotListFailsTheFix() {
		var wanted = selected("api", "gone");

		for (var actual : List.of(
				List.<ActualRuleset>of(),
				List.of(actual("main", null, ids(11L), null, List.of()))
		)) {
			assertThat(
					group(Map.of("main", wanted), actual).detect()
							.getFirst()
							.fix()
							.execute()
							.unfixedItems()
			).singleElement()
					.satisfies(
							u -> assertThat(u.reason())
									.isEqualTo("no repository gone in my-org")
					);
		}
		verify(0, anyRequestedFor(anyUrl()));
	}

	/** GitHub takes it, answers with it, and covers nothing (2026-12-28). */
	@Test
	void aRepositoryNameInAnotherCaseIsReportedAndNothingWritten() {
		String message = "org_rulesets.main.repository_name: case matters here, and in this one GitHub matches no repository: ";
		var old = actual("old", List.of());
		var included = Desired.orgRuleset()
				.withRepositoryNameInclude(List.of("Web", "docs", "D*"));
		var excluded = Desired.orgRuleset()
				.withRepositoryNameInclude(List.of("~ALL"))
				.withRepositoryNameExclude(List.of("API"));

		assertNothingWritten(
				group(Map.of("main", included), List.of(old)),
				"org_rulesets.main: missing",
				message + "D*, Web"
		);
		assertNothingWritten(
				group(
						Map.of("main", included),
						List.of(
								actual(
										"main",
										names(
												List.of("Web", "docs", "D*"),
												List.of(),
												false
										),
										null,
										null,
										List.of()
								),
								old
						)
				),
				message + "D*, Web"
		);
		assertNothingWritten(
				group(
						Map.of("main", excluded),
						List.of(actual("main", List.of()), old)
				),
				"org_rulesets.main.repository_name.exclude missing: [API]",
				message + "API"
		);
	}

	/** The undeclared {@code old} stays as well. */
	private static void assertNothingWritten(
			OrgRulesetDriftGroup group,
			String... messages
	) {
		var drifts = Map.of(group, group.detect());

		assertThat(drifts.get(group).getFirst().actionable()).isFalse();
		var outcome = DriftFixer.applyFixes(drifts);

		assertThat(outcome.fixed()).isEmpty();
		assertThat(outcome.unfixed())
				.allSatisfy(
						u -> assertThat(u.outcome())
								.isEqualTo(CheckResult.Outcome.FAILED)
				)
				.filteredOn(u -> !u.item().path().endsWith(".old"))
				.extracting(u -> u.item().message())
				.containsExactly(messages);
		assertThat(outcome.unfixed()).extracting(u -> u.item().path())
				.contains("org_rulesets.old");
		verify(0, anyRequestedFor(anyUrl()));
	}

	/** They may be for repositories still to come. */
	@Test
	void aNameOrPatternThatMatchesNoRepositoryIsWritten() {
		stubFor(
				post(anyUrl()).willReturn(
						PatchResponse.applying("{\"id\": 1}").withStatus(201)
				)
		);
		var wanted = Desired.orgRuleset()
				.withRepositoryNameInclude(List.of("a*", "Later", "New-*"))
				.withRepositoryNameExclude(List.of("Sandbox"));

		var fixes = group(Map.of("main", wanted), List.of()).detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.extracting(DriftItem::message)
				.containsExactly("org_rulesets.main: missing");
		assertThat(fixes.getFirst().fix().execute().unfixedItems()).isEmpty();
	}

	/** Somebody has to correct the config, whatever else keeps the update. */
	@Test
	void aRepositoryGitHubDoesNotListIsAFailureInARulesetDriftyOnlyReports() {
		var old = actual("old", null, ids(12L), null, List.of());

		for (var got : List.of(
				actual("main", null, ids(11L, 99L), null, List.of()),
				actual(
						"main",
						null,
						ids(11L),
						null,
						List.of(new Rule.Unknown("secret_scanning"))
				)
		)) {
			var group = group(
					Map.of("main", selected("api", "gone")),
					List.of(got, old)
			);
			var drifts = Map.of(group, group.detect());

			assertThat(DriftFixer.fixPreview(drifts)).isEmpty();
			var unfixed = DriftFixer.applyFixes(drifts).unfixed();
			assertThat(unfixed).extracting(FixResult.Unfixed::outcome)
					.containsOnly(CheckResult.Outcome.FAILED);
			assertThat(unfixed)
					.filteredOn(u -> !u.item().path().endsWith(".old"))
					.isNotEmpty()
					.extracting(FixResult.Unfixed::reason)
					.containsOnly("no repository gone in my-org");
		}
		verify(0, anyRequestedFor(anyUrl()));
	}

	/** Neither an update nor a deletion touches what drifty cannot name. */
	@Test
	void aSelectionDriftyCannotNameIsReportedAndNeverWritten() {
		var hidden = actual("main", null, ids(11L, 99L), null, List.of());
		var none = actual("main", null, null, null, List.of());

		for (var got : List.of(hidden, none)) {
			for (var desired : List.of(
					Map.of("main", selected("api")),
					Map.of("main", Desired.orgRuleset().withDeletion(true)),
					Map.<String, Drifty.OrgRuleset>of()
			)) {
				var group = group(desired, List.of(got));
				var drifts = group.detect();
				assertThat(drifts).singleElement()
						.extracting(DriftFix::actionable)
						.isEqualTo(false);
				var outcome = DriftFixer.applyFixes(Map.of(group, drifts));
				assertThat(outcome.fixed()).isEmpty();
				assertThat(outcome.unfixed()).isNotEmpty().allSatisfy(u -> {
					assertThat(u.reason()).contains(" on GitHub");
					assertThat(u.outcome())
							.isEqualTo(CheckResult.Outcome.LEFT_ALONE);
				});
			}
		}
		verify(0, anyRequestedFor(anyUrl()));
	}

	/**
	 * GitHub refuses an update with the id of a deleted repository
	 * (2026-12-28), and without it a hidden one would lose its protection.
	 */
	@Test
	void theCheckAndTheFixGiveTheSameReasonForAnIdWithoutAName() {
		String reason = "nothing of this ruleset is written, because it covers repositories that are deleted or not visible to drifty's token, by id [98, 99]: if one is deleted, take it out of the ruleset on GitHub, which does not show it: select the other repositories again and save; if it is hidden, first add it to this ruleset's `repositories` in the config, then give the token access; otherwise the next `--fix` takes it out";
		var group = group(
				Map.of("main", selected("api").withDeletion(true)),
				List.of(
						actual(
								"main",
								null,
								ids(99L, 11L, 98L),
								null,
								List.of()
						)
				)
		);
		var drifts = Map.of(group, group.detect());

		assertThat(drifts.get(group)).flatExtracting(DriftFix::items)
				.extracting(DriftItem::message)
				.containsExactly(
						"org_rulesets.main.deletion: want=true got=false",
						"org_rulesets.main.repository_condition: " + reason
				);
		assertThat(DriftFixer.fixPreview(drifts)).isEmpty();
		var outcome = DriftFixer.applyFixes(drifts);
		assertThat(outcome.fixed()).isEmpty();
		assertThat(outcome.unfixed()).hasSize(2).allSatisfy(u -> {
			assertThat(u.reason()).isEqualTo(reason);
			assertThat(u.outcome()).isEqualTo(CheckResult.Outcome.LEFT_ALONE);
		});
		verify(0, anyRequestedFor(anyUrl()));
	}

	/** Such a config has no {@code repositories} to add it to. */
	@Test
	void theAdviceForAHiddenRepositoryFitsAConfigThatPicksByNameOrProperty() {
		var got = actual("main", null, ids(11L, 99L), null, List.of());

		for (var wanted : List.of(Desired.orgRuleset(), byTeam())) {
			var group = group(Map.of("main", wanted), List.of(got));
			var outcome = DriftFixer.applyFixes(Map.of(group, group.detect()));

			assertThat(outcome.unfixed()).isNotEmpty()
					.allSatisfy(
							u -> assertThat(u.reason()).endsWith(
									"; if it is hidden, first make sure that this ruleset covers it in the config by name or property, then give the token access; otherwise the next `--fix` takes it out"
							)
					);
		}
		verify(0, anyRequestedFor(anyUrl()));
	}

	/** The order the reason advises never takes the repository out. */
	@Test
	void aHiddenRepositoryIsDeclaredFirstAndThenMadeVisible() {
		var desired = Map.of("main", selected("api", "hidden"));

		var before = group(
				desired,
				List.of(actual("main", null, ids(11L, 99L), null, List.of()))
		);
		var outcome = DriftFixer.applyFixes(Map.of(before, before.detect()));
		assertThat(outcome.fixed()).isEmpty();
		assertThat(outcome.unfixed()).isNotEmpty().allSatisfy(u -> {
			assertThat(u.reason()).isEqualTo("no repository hidden in my-org");
			assertThat(u.outcome()).isEqualTo(CheckResult.Outcome.FAILED);
		});

		var after = group(
				desired,
				List.of(
						actual(
								"main",
								null,
								ids(11L, 99L),
								null,
								List.of(),
								Map.of(11L, "api", 99L, "hidden")
						)
				),
				Map.of("api", 11L, "hidden", 99L)
		);
		assertThat(after.detect()).isEmpty();
		verify(0, anyRequestedFor(anyUrl()));
	}

	/** A kept one is no reason to keep the others. */
	@Test
	void anExtraRulesetNoConfigCouldRecreateStays() {
		stubFor(delete(anyUrl()).willReturn(aResponse().withStatus(204)));
		String help = "; delete it in its settings on GitHub";
		var unknownRule = List.<Rule>of(new Rule.Unknown("secret_scanning"));
		var reasons = Map.of(
				actual("rule", unknownRule),
				"no config could recreate it: drifty does not know its rule secret_scanning"
						+ help,
				bypassedBy(
						"actor",
						List.of(
								new RulesetDetailsResponse.BypassActor(
										7L,
										"EnterpriseTeam",
										RulesetDetailsResponse.BypassActor.BypassMode.ALWAYS
								)
						)
				),
				"no config could recreate it: drifty cannot declare its bypass actor EnterpriseTeam:7:always"
						+ help,
				bypassedBy("withheld", null),
				"drifty cannot tell whether a config could recreate it: GitHub withholds the bypass list from a token that cannot edit the ruleset; use a token that can, or delete it in its settings on GitHub",
				bypassedBy(
						"unnamed",
						List.of(
								new RulesetDetailsResponse.BypassActor(
										null,
										null,
										RulesetDetailsResponse.BypassActor.BypassMode.ALWAYS
								)
						)
				),
				"drifty cannot tell whether a config could recreate it: GitHub does not name an actor on its bypass list; remove that actor or delete the ruleset in its settings on GitHub",
				actual(
						"case",
						names(List.of("~ALL"), List.of("API", "Later"), false),
						null,
						null,
						List.of()
				),
				"no config could recreate it: it names repositories in another case than theirs, which matches nothing: API"
						+ help,
				actual("both", null, ids(99L), null, unknownRule),
				"drifty cannot tell whether a config could recreate it: it covers repositories that are deleted or not visible to drifty's token, by id [99]; delete it in its settings on GitHub only if nobody needs it"
		);

		reasons.forEach((extra, reason) -> {
			var alone = group(Map.of(), List.of(extra));
			assertThat(DriftFixer.fixPreview(Map.of(alone, alone.detect())))
					.isEmpty();

			var group = group(
					Map.of(),
					List.of(extra, actual("old", List.of()))
			);
			var outcome = DriftFixer.applyFixes(Map.of(group, group.detect()));

			assertThat(outcome.fixed()).extracting(DriftItem::path)
					.containsExactly("org_rulesets.old");
			assertThat(outcome.unfixed()).singleElement().satisfies(u -> {
				assertThat(u.item().message()).isEqualTo(
						"org_rulesets." + extra.name()
								+ ": extra (should not exist), left alone by --fix ("
								+ reason + ")"
				);
				assertThat(u.reason()).isEqualTo(reason);
				assertThat(u.outcome())
						.isEqualTo(CheckResult.Outcome.LEFT_ALONE);
			});
		});
		verify(6, deleteRequestedFor(anyUrl()));
	}

	@ParameterizedTest
	@CsvSource({ "5, RepositoryRole", "15368, Integration" })
	void anExtraRulesetWithAKnownBypassActorIsDeleted(long id, String type) {
		stubFor(delete(anyUrl()).willReturn(aResponse().withStatus(204)));
		var actor = new RulesetDetailsResponse.BypassActor(
				id,
				type,
				RulesetDetailsResponse.BypassActor.BypassMode.ALWAYS
		);
		var group = group(Map.of(), List.of(bypassedBy("old", List.of(actor))));
		var drifts = Map.of(group, group.detect());

		assertThat(DriftFixer.fixPreview(drifts))
				.containsExactly("org_rulesets");
		var outcome = DriftFixer.applyFixes(drifts);

		assertThat(outcome.unfixed()).isEmpty();
		assertThat(outcome.fixed()).extracting(DriftItem::message)
				.containsExactly("org_rulesets.old: extra (should not exist)");
		verify(deleteRequestedFor(urlEqualTo("/orgs/my-org/rulesets/2")));
	}

	private static ActualRuleset bypassedBy(
			String name,
			@Nullable List<RulesetDetailsResponse.BypassActor> actors
	) {
		return ActualTypes.ruleset(
				new RulesetDetailsResponse(
						2L,
						name,
						RulesetTarget.BRANCH,
						RulesetEnforcement.ACTIVE,
						null,
						null,
						null,
						null,
						null,
						null,
						actors,
						new RulesetDetailsResponse.Conditions(
								null,
								EVERY_REPOSITORY,
								null,
								null
						),
						List.of()
				)
		);
	}

	/** It could not be declared again, since an empty list says nothing. */
	@Test
	void anExtraRulesetWithAnEmptySelectionStays() {
		for (var got : List.of(
				actual("old", null, ids(), null, List.of()),
				actual(
						"old",
						null,
						null,
						new RulesetDetailsResponse.Conditions.RepositoryProperty(
								List.of(),
								List.of()
						),
						List.of()
				),
				actual(
						"old",
						names(List.of(), List.of(), false),
						null,
						null,
						List.of()
				)
		)) {
			assertThat(group(Map.of(), List.of(got)).detect()).singleElement()
					.extracting(DriftFix::actionable)
					.isEqualTo(false);
		}
	}

	@Test
	void anEmptyConditionOfAnotherKindIsDrift() {
		var noProperties = new RulesetDetailsResponse.Conditions.RepositoryProperty(
				List.of(),
				List.of()
		);
		var got = actual(
				"main",
				EVERY_REPOSITORY,
				ids(),
				noProperties,
				List.of()
		);

		assertThat(
				group(Map.of("main", Desired.orgRuleset()), List.of(got))
						.detect()
		).flatExtracting(DriftFix::items)
				.extracting(DriftItem::path)
				.containsExactly(
						"org_rulesets.main.repository_id",
						"org_rulesets.main.repository_property"
				);
	}

	/** A missing list is not an empty one. */
	@Test
	void aSelectionWithoutItsIdsIsNeverWritten() {
		var untold = new RulesetDetailsResponse.Conditions.RepositoryId(null);
		var got = actual("main", null, untold, null, List.of());

		for (var desired : List.of(
				Map.of("main", selected("api")),
				Map.<String, Drifty.OrgRuleset>of()
		)) {
			assertThat(group(desired, List.of(got)).detect()).singleElement()
					.extracting(DriftFix::actionable)
					.isEqualTo(false);
		}
	}

	@Test
	void aRepositoryNamedTwiceIsSentOnce() {
		stubFor(
				post(anyUrl()).willReturn(
						PatchResponse.applying("{\"id\": 1}").withStatus(201)
				)
		);

		group(Map.of("main", selected("api", "api")), List.of()).detect()
				.getFirst()
				.fix()
				.execute();

		verify(
				postRequestedFor(anyUrl()).withRequestBody(
						matchingJsonPath(
								"$.conditions.repository_id.repository_ids",
								equalToJson("[11]")
						)
				)
		);
	}

	@Test
	void repositoryConditionsMissingFromTheAnswerFailTheRuleset() {
		stubFor(
				post(urlEqualTo("/orgs/my-org/rulesets")).willReturn(
						okJson(
								"""
										{"id": 1, "name": "main", "target": "branch", "enforcement": "active",
										 "bypass_actors": [],
										 "conditions": {"ref_name": {"include": [], "exclude": []}},
										 "rules": []}
										"""
						).withStatus(201)
				)
		);
		var group = group(Map.of("main", byTeam()), List.of());

		var outcome = DriftFixer.applyFixes(Map.of(group, group.detect()));

		assertThat(outcome.fixed()).isEmpty();
		assertThat(outcome.unfixed()).singleElement().satisfies(u -> {
			assertThat(u.item().path()).isEqualTo("org_rulesets.main");
			assertThat(u.outcome()).isEqualTo(CheckResult.Outcome.FAILED);
			assertThat(u.reason())
					.startsWith("GitHub accepted the change but did not apply")
					.contains("main.repository_property.include");
		});
	}

	/** {@link RulesetDriftGroupTest} has the same for a repository. */
	@Test
	void aBypassListTheUpdateLeftOutDoesNotFailTheOtherFields() {
		stubFor(
				put(urlEqualTo("/orgs/my-org/rulesets/2")).willReturn(
						PatchResponse
								.applying("{\"id\": 2, \"bypass_actors\": []}")
				)
		);
		var enterpriseOwner = new RulesetDetailsResponse.BypassActor(
				null,
				"EnterpriseOwner",
				RulesetDetailsResponse.BypassActor.BypassMode.ALWAYS
		);
		var wanted = Desired.orgRuleset()
				.withDeletion(true)
				.withBypassActors(
						List.of(
								Desired.bypassActor(
										5L,
										Drifty.ActorType.TEAM,
										Drifty.BypassMode.ALWAYS
								)
						)
				);
		var group = group(
				Map.of("main", wanted),
				List.of(bypassedBy("main", List.of(enterpriseOwner)))
		);

		var outcome = DriftFixer.applyFixes(Map.of(group, group.detect()));

		assertThat(outcome.fixed()).extracting(DriftItem::path)
				.containsExactly("org_rulesets.main.deletion");
		assertThat(outcome.unfixed()).singleElement()
				.extracting(u -> u.item().path(), u -> u.outcome())
				.containsExactly(
						"org_rulesets.main.bypass_actors",
						CheckResult.Outcome.LEFT_ALONE
				);
	}

}
