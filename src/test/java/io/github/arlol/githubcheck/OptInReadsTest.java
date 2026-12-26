package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;

@ExtendWith(LoopbackWireMock.class)
class OptInReadsTest {

	/** A field missing from {@code declaredBy} would never be compared. */
	@ParameterizedTest
	@MethodSource
	void oneDeclaredFieldIsEnoughToCompareIt(
			String drift,
			UnaryOperator<Drifty.Repository> declare,
			WireMockRuntimeInfo wm
	) throws Exception {
		stubFor(any(anyUrl()).willReturn(ok()));
		stubFor(get(urlPathEqualTo("/orgs/acme/repos")).willReturn(okJson("""
				[{"name": "widget", "archived": false, "visibility": "public"}]
				""")));
		stubFor(
				get(urlPathEqualTo("/repos/acme/widget"))
						.willReturn(okJson(PatchResponse.REPOSITORY))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/acme/widget/copilot/code-review/settings"
						)
				).willReturn(
						okJson(
								"""
										{"review_effort": {"configured": null},
										 "available_review_efforts": ["lite"],
										 "severity_filter": "no_filter",
										 "custom_instructions_enabled": true,
										 "mcp_enabled": true, "cross_repo_context_enabled": true}
										"""
						)
				)
		);
		stubFor(
				get(urlPathEqualTo("/repos/acme/widget/code-quality/setup"))
						.willReturn(okJson("""
								{"state": "configured",
								 "runner_type": "standard",
								 "runner_label": null,
								 "ai_findings_option": "disabled"}
								"""))
		);
		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		var managed = new Drifty.Managed(
				Drifty.ManageMode.ONLY,
				List.of(
						Drifty.GroupName.COPILOT_CODE_REVIEW,
						Drifty.GroupName.CODE_QUALITY
				)
		);

		var entry = new RepositoryChecker(client, false)
				.check(
						"acme",
						client.listOrgRepos("acme").orElseThrow(),
						List.of(
								declare.apply(Desired.repository("widget"))
										.withManaged(managed)
						)
				)
				.getFirst();

		assertThat(entry.error()).isNull();
		assertThat(entry.diffs()).containsExactly(drift);
	}

	static Stream<Arguments> oneDeclaredFieldIsEnoughToCompareIt() {
		return Stream.of(
				review(
						"review_effort: want=lite got=inherit",
						c -> c.withReviewEffort("lite")
				),
				review(
						"severity_filter: want=low got=no_filter",
						c -> c.withSeverityFilter(
								Drifty.CopilotReviewSeverityFilter.LOW
						)
				),
				review(
						"custom_instructions: want=false got=true",
						c -> c.withCustomInstructions(false)
				),
				review("mcp: want=false got=true", c -> c.withMcp(false)),
				review(
						"public_repository_search: want=false got=true",
						c -> c.withPublicRepositorySearch(false)
				),
				quality(
						"enabled: want=false got=true",
						c -> c.withEnabled(false)
				),
				quality(
						"runner_type: want=labeled got=standard",
						c -> c.withRunnerType(
								Drifty.RepositoryCodeScanningRunnerType.LABELED
						)
				),
				quality(
						"runner_label: want=quality got=null",
						c -> c.withRunnerLabel("quality")
				),
				quality(
						"ai_findings: want=on_push got=disabled",
						c -> c.withAiFindings(
								Drifty.CodeQualityAiFindings.ON_PUSH
						)
				)
		);
	}

	private static Arguments review(
			String drift,
			UnaryOperator<Drifty.CopilotCodeReview> declare
	) {
		UnaryOperator<Drifty.Repository> repository = r -> r
				.withCopilotCodeReview(declare.apply(r.copilotCodeReview));
		return Arguments.of("copilot_code_review." + drift, repository);
	}

	private static Arguments quality(
			String drift,
			UnaryOperator<Drifty.CodeQuality> declare
	) {
		UnaryOperator<Drifty.Repository> repository = r -> r
				.withCodeQuality(declare.apply(r.codeQuality));
		return Arguments.of("code_quality." + drift, repository);
	}

}
