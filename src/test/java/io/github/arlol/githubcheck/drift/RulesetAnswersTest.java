package io.github.arlol.githubcheck.drift;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.CheckResult;
import io.github.arlol.githubcheck.PklConfigLoader;
import io.github.arlol.githubcheck.actual.ActualRuleset;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.RulesetDetailsResponse;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

/**
 * What {@code --fix} says about a ruleset, by what GitHub answered to the very
 * same ruleset on 2026-12-28, with other names and ids and without the dates
 * and links. All but the {@link #DROPPED} fields were in line on the next
 * check, so a failure of another one is a false alarm: GitHub sorts, adds
 * defaults and answers no id for administrators and deploy keys.
 */
@ExtendWith(LoopbackWireMock.class)
class RulesetAnswersTest {

	private static final Path FILES = Path
			.of("src/test/resources/ruleset-answers");

	private static final ObjectMapper MAPPER = new ObjectMapper()
			.setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
			.configure(
					DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
					false
			);

	/** The line that fails, and what it says GitHub kept. */
	private static final Map<String, Map.Entry<String, String>> DROPPED = Map
			.of(
					"created organization pr-team",
					Map.entry(
							"org_rulesets.pr-team",
							"pr-team.pull_request.dismissal_restriction.enabled: want=true got=false, "
									+ "pr-team.pull_request.dismissal_restriction.allowed_actors missing: [Team:4]"
					),
					"updated organization update",
					Map.entry(
							"org_rulesets.update.update_allows_fetch_and_merge",
							"update.update_allows_fetch_and_merge: want=true got=false"
					),
					"updated repository update",
					Map.entry(
							"rulesets.update.update_allows_fetch_and_merge",
							"update.update_allows_fetch_and_merge: want=true got=false"
					)
			);

	private GitHubClient client;

	@BeforeEach
	void setUp(WireMockRuntimeInfo wm) {
		client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
	}

	/** @param before the answer to the ruleset an update replaces, or null */
	@ParameterizedTest(name = "{0}")
	@MethodSource
	void onlyWhatGitHubDroppedFails(
			String name,
			Drifty.Ruleset wanted,
			JsonNode before,
			JsonNode answer
	) throws Exception {
		stubFor(
				(before == null ? post(anyUrl()) : put(anyUrl())).willReturn(
						aResponse().withStatus(before == null ? 201 : 200)
								.withBody(answer.toString())
				)
		);
		DriftGroup<?> group = group(wanted, before, answer);
		var drifts = Map.of(group, group.detect());

		var outcome = DriftFixer.applyFixes(drifts);

		verify(1, anyRequestedFor(anyUrl()));
		var dropped = DROPPED.get(name);
		var failed = dropped == null ? List.<CheckResult.FixReport>of()
				: List.of(
						new CheckResult.FixReport(
								dropped.getKey(),
								CheckResult.Outcome.FAILED,
								"GitHub accepted the change but did not apply it: "
										+ dropped.getValue()
						)
				);
		assertThat(DriftFixer.fixReports(outcome))
				.filteredOn(
						report -> report.outcome() != CheckResult.Outcome.FIXED
				)
				.isEqualTo(failed);
		assertThat(outcome.fixed()).as("the other lines")
				.hasSize(
						drifts.get(group)
								.stream()
								.mapToInt(fix -> fix.items().size())
								.sum() - failed.size()
				);
	}

	private DriftGroup<?> group(
			Drifty.Ruleset wanted,
			JsonNode before,
			JsonNode answer
	) throws Exception {
		String name = answer.path("name").asText();
		List<ActualRuleset> actual = before == null ? List.of()
				: List.of(
						ActualTypes.ruleset(
								MAPPER.treeToValue(
										before,
										RulesetDetailsResponse.class
								),
								Map.of(11L, "api", 12L, "web")
						)
				);
		return wanted instanceof Drifty.OrgRuleset ruleset
				? new OrgRulesetDriftGroup(
						Map.of(name, ruleset),
						actual,
						Map.of("api", 11L, "web", 12L, "docs", 13L),
						client,
						"my-org"
				)
				: new RulesetDriftGroup(
						Map.of(name, wanted),
						actual,
						client,
						new RepoRef("my-org", "api")
				);
	}

	static Stream<Arguments> onlyWhatGitHubDroppedFails() throws Exception {
		var config = PklConfigLoader.load(FILES.resolve("config.pkl"));
		JsonNode answers = MAPPER
				.readTree(FILES.resolve("answers.json").toFile());
		var cases = new ArrayList<Arguments>();
		for (String run : List.of("created", "updated")) {
			var organization = config.organizations().get(run);
			Map.of(
					"organization",
					organization.rulesets,
					"repository",
					organization.repositories.getFirst().rulesets
			).forEach((scope, rulesets) -> {
				JsonNode answered = answers.path(run).path(scope);
				assertThat(rulesets).as(run + " " + scope)
						.hasSize(answered.size());
				rulesets.forEach(
						(name, wanted) -> cases.add(
								Arguments.of(
										run + " " + scope + " " + name,
										wanted,
										"created".equals(run) ? null
												: answers.path("created")
														.path(scope)
														.get(name),
										answered.get(name)
								)
						)
				);
			});
		}
		assertThat(cases).extracting(it -> it.get()[0])
				.containsAll(DROPPED.keySet());
		return cases.stream();
	}

}
