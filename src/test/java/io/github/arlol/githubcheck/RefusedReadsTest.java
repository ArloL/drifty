package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.github.tomakehurst.wiremock.verification.LoggedRequest;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.GraphQlStub;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

/** GitHub shows the repository, and nothing that has to be declared. */
class RefusedReadsTest {

	private static final String WIDGET = "/repos/acme/widget";
	private static final String REASON = "Not for this token";

	@RegisterExtension
	static final LoopbackWireMock GITHUB = new LoopbackWireMock();

	/** The cases declare every setting that is read only when declared. */
	@ParameterizedTest
	@MethodSource(
		"io.github.arlol.githubcheck.OptInReadsTest#oneDeclaredFieldIsEnoughToCompareIt"
	)
	void aRefusedReadStaysOnItsSetting(
			String drift,
			String repository,
			UnaryOperator<Drifty.Repository> declare
	) throws Exception {
		stub(repository, 403, "{\"message\": \"" + REASON + "\"}");
		var group = OptInReadsTest.group(drift);

		RefusedRead.staysOnItsSetting(
				GITHUB,
				group,
				declare.apply(
						Desired.repository("widget")
								.withVisibility(
										repository.equals(OptInReadsTest.PUBLIC)
												? Drifty.Visibility.PUBLIC
												: Drifty.Visibility.PRIVATE
								)
				),
				path(drift, group),
				REASON
		);

		assertThat(writes()).containsExactly("PATCH " + WIDGET);
	}

	/** Nobody has refused anything then, and the next run may get an answer. */
	@ParameterizedTest
	@ValueSource(ints = { 500, 503 })
	void anotherFailureEndsTheRepositorysCheck(int status) throws Exception {
		stub(OptInReadsTest.PUBLIC, status, "{\"message\": \"Oops\"}");
		var client = new GitHubClient(GITHUB.baseUrl(), "test-token");

		var entry = new RepositoryChecker(client, true).check(
				"acme",
				client.listOrgRepos("acme").orElseThrow(),
				List.of(
						Desired.repository("widget")
								.withDescription("other drift")
								.withImmutableReleases(true)
								.withManaged(
										new Drifty.Managed(
												Drifty.ManageMode.ONLY,
												List.of(
														Drifty.GroupName.IMMUTABLE_RELEASES,
														Drifty.GroupName.REPO_SETTINGS
												)
										)
								)
				)
		).getFirst();

		assertThat(entry.error()).contains("HTTP " + status, "Oops");
		assertThat(writes()).isEmpty();
	}

	/** Of what is keyed by name, the group alone is known. */
	private static String path(String drift, Drifty.GroupName group) {
		String path = drift.substring(0, drift.indexOf(": "))
				.replace(" extra", "");
		return switch (group) {
		case ACTIONS_POLICIES, AUTOLINKS, LABELS, DEPLOY_KEYS,
				CODESPACES_SECRETS, AGENTS_SECRETS, AGENTS_VARIABLES ->
			group.toString();
		case PULL_REQUEST_LIMIT -> path.replace(".octocat", "");
		default -> path;
		};
	}

	private static void stub(String repository, int status, String refusal) {
		var refused = aResponse().withStatus(status).withBody(refusal);
		GITHUB.stubFor(any(anyUrl()).willReturn(ok()));
		GITHUB.stubFor(
				get(urlPathEqualTo("/orgs/acme/repos")).willReturn(
						okJson(
								"""
										[{"name": "widget", "archived": false, "visibility": "public"}]
										"""
						)
				)
		);
		GITHUB.stubFor(
				get(urlPathMatching(WIDGET + "/.*")).willReturn(refused)
		);
		GITHUB.stubFor(
				get(urlPathMatching("/orgs/acme/teams/.*")).willReturn(refused)
		);
		GITHUB.stubFor(
				get(urlPathEqualTo(WIDGET + "/teams")).willReturn(okJson("[]"))
		);
		GITHUB.stubFor(
				get(urlPathEqualTo(WIDGET)).willReturn(
						okJson(
								repository.replaceFirst(
										"\\{",
										"{\"owner\": {\"login\": \"acme\", \"type\": \"Organization\"},"
								)
						)
				)
		);
		GITHUB.stubFor(
				GraphQlStub.answering(
						GraphQlStub
								.sections(
										null,
										null,
										"""
												{"permission": "READ", "node": {"login": "alice"},
												 "permissionSources": [{"permission": "READ", "roleName": "read",
												   "source": {"__typename": "Repository"}}]}
												""",
										true
								)
								.replaceFirst(
										"\\{\"data\": ",
										"{\"errors\": [" + String.join(
												", ",
												Stream.of("va", "ic", "sp")
														.map(
																RefusedReadsTest::forbidden
														)
														.toList()
										) + "], \"data\": "
								)
								.replaceAll(
										"\"(va|ic|sp)\": \\{[^}]*}",
										"\"$1\": null"
								)
				)
		);
	}

	private static String forbidden(String alias) {
		return """
				{"type": "FORBIDDEN", "message": "%s", "path": ["%s", "id"]}"""
				.formatted(REASON, alias);
	}

	/** Without the GraphQL queries, which are POSTs too. */
	private static List<String> writes() {
		return GITHUB.getAllServeEvents()
				.stream()
				.map(event -> event.getRequest())
				.filter(it -> !"GET".equals(it.getMethod().getName()))
				.filter(RefusedReadsTest::isWrite)
				.map(it -> it.getMethod() + " " + it.getUrl())
				.toList();
	}

	private static boolean isWrite(LoggedRequest request) {
		return !"/graphql".equals(request.getUrl())
				|| request.getBodyAsString().contains("mutation");
	}

}
