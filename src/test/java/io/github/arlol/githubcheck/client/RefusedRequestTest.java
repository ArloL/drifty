package io.github.arlol.githubcheck.client;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

/** What a request GitHub refuses says: GitHub's reason, and no secret. */
class RefusedRequestTest {

	private static final String REASON = "Resource protected by organization SAML enforcement";

	@RegisterExtension
	static final WireMockExtension wm = new LoopbackWireMock();

	private static GitHubClient client() {
		return new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token"
		);
	}

	private record Request(
			String name,
			Consumer<GitHubClient> send
	) {

		@Override
		public String toString() {
			return name;
		}

	}

	static Stream<Request> requests() {
		RepoRef ref = new RepoRef("acme", "widget");
		Map<String, Consumer<GitHubClient>> requests = Map.ofEntries(
				Map.entry(
						"GET immutable releases",
						c -> c.getImmutableReleases("acme", "widget")
				),
				Map.entry("GET branches", c -> c.getBranches("acme", "widget")),
				Map.entry(
						"GET environment public key",
						c -> c.getEnvironmentSecretPublicKey(
								"acme",
								"widget",
								"prod"
						)
				),
				Map.entry(
						"PUT environment secret",
						c -> c.createOrUpdateEnvironmentSecret(
								"acme",
								"widget",
								"prod",
								"NPM",
								new SecretRequest("sealed", "1")
						)
				),
				Map.entry(
						"GET workflow permissions",
						c -> c.getWorkflowPermissions("acme", "widget")
				),
				Map.entry("GET pages", c -> c.getPages("acme", "widget")),
				Map.entry(
						"PUT vulnerability alerts",
						c -> c.enableVulnerabilityAlerts("acme", "widget")
				),
				Map.entry(
						"DELETE vulnerability alerts",
						c -> c.disableVulnerabilityAlerts("acme", "widget")
				),
				Map.entry(
						"GET security fixes",
						c -> c.getAutomatedSecurityFixes("acme", "widget")
				),
				Map.entry(
						"DELETE security fixes",
						c -> c.disableAutomatedSecurityFixes("acme", "widget")
				),
				Map.entry(
						"PUT immutable releases",
						c -> c.enableImmutableReleases("acme", "widget")
				),
				Map.entry(
						"DELETE immutable releases",
						c -> c.disableImmutableReleases("acme", "widget")
				),
				Map.entry(
						"GET private reporting",
						c -> c.getPrivateVulnerabilityReporting(
								"acme",
								"widget"
						)
				),
				Map.entry(
						"PUT private reporting",
						c -> c.enablePrivateVulnerabilityReporting(
								"acme",
								"widget"
						)
				),
				Map.entry(
						"DELETE private reporting",
						c -> c.disablePrivateVulnerabilityReporting(
								"acme",
								"widget"
						)
				),
				Map.entry(
						"GET code scanning",
						c -> c.getCodeScanningDefaultSetup("acme", "widget")
				),
				Map.entry(
						"GET pull request limit",
						c -> c.getPullRequestCreationCap(ref)
				),
				Map.entry(
						"GET Agents variables",
						c -> c.getAgentsVariables(ref)
				)
		);
		return requests.entrySet()
				.stream()
				.map(e -> new Request(e.getKey(), e.getValue()))
				.sorted((a, b) -> a.name().compareTo(b.name()));
	}

	@ParameterizedTest
	@MethodSource("requests")
	void aRefusalCarriesGitHubsReasonAndNoGuess(Request request) {
		wm.stubFor(
				any(anyUrl()).willReturn(
						aResponse().withStatus(403)
								.withBody("{\"message\": \"" + REASON + "\"}")
				)
		);
		GitHubClient client = client();

		assertThatThrownBy(() -> request.send().accept(client))
				.isInstanceOf(GitHubApiException.class)
				.hasMessageContaining("HTTP 403")
				.hasMessageContaining(REASON)
				.hasMessageNotContaining("token may");
	}

	/** Without the feature GitHub answers 404 and says so in its own words. */
	@Test
	void a404OnPushProtectionPatternsCarriesGitHubsReason() {
		wm.stubFor(
				any(anyUrl()).willReturn(
						aResponse().withStatus(404)
								.withBody("{\"message\": \"" + REASON + "\"}")
				)
		);
		GitHubClient client = client();

		assertThatThrownBy(() -> client.getPatternConfigurations("acme"))
				.hasMessageContaining(REASON);
	}

	/** Unlike every other secret, a webhook's goes out as it is. */
	@Test
	void aWebhooksSecretIsNotRepeatedWhereGitHubEchoesTheRequest() {
		wm.stubFor(
				any(anyUrl()).willReturn(
						aResponse().withStatus(422)
								.withBody(
										"{\"message\": \"Validation Failed\", \"config\": {\"secret\": \"s3\\\"cret\"}}"
								)
				)
		);
		GitHubClient client = client();
		var hook = new WebhookRequest(
				"web",
				new WebhookRequest.Config(
						"https://example.com",
						"json",
						"s3\"cret",
						"0"
				),
				List.of("push"),
				true
		);

		for (ThrowingCallable write : List.<ThrowingCallable>of(
				() -> client.createOrgWebhook("acme", hook),
				() -> client.updateRepoWebhook("acme", "widget", 7, hook)
		)) {
			assertThatThrownBy(write).hasMessageContaining("Validation Failed")
					.hasMessageNotContaining("s3");
		}
	}

}
