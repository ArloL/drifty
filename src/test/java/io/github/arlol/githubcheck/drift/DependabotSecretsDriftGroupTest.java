package io.github.arlol.githubcheck.drift;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.status;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlMatching;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.actual.ActualSecret;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.SecretStore;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

/**
 * What Dependabot secrets do differently from Actions secrets — their endpoint,
 * public key, value key and state section — and that a fix leaves nothing for
 * the next check. The comparison both share is
 * {@code ActionSecretsDriftGroupTest}'s.
 */
@ExtendWith(LoopbackWireMock.class)
class DependabotSecretsDriftGroupTest {

	private static final String SECRETS = "/repos/owner/repo/dependabot/secrets";

	/** 32 zero bytes base64-encoded — a valid-length curve25519 public key. */
	private static final String TEST_PUBLIC_KEY = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=";

	/** What GitHub reports for NPM_TOKEN once drifty has pushed it. */
	private static final String PUSHED_AT = "2024-06-01T00:00:00Z";

	private final DriftyState state = new DriftyState();
	private GitHubClient client;

	@BeforeEach
	void setUp(WireMockRuntimeInfo wm) {
		client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
	}

	private StoredSecretsDriftGroup group(
			List<String> desired,
			List<ActualSecret> actual,
			Map<String, String> secretValues
	) {
		return new StoredSecretsDriftGroup(
				SecretStore.DEPENDABOT,
				desired,
				actual,
				new SecretValues(secretValues, Set.of()),
				state,
				client,
				new RepoRef("owner", "repo")
		);
	}

	private static List<String> messages(StoredSecretsDriftGroup group) {
		return group.detect()
				.stream()
				.flatMap(fix -> fix.items().stream())
				.map(DriftItem::message)
				.toList();
	}

	private static List<String> unfixed(StoredSecretsDriftGroup group) {
		return group.detect()
				.stream()
				.flatMap(fix -> fix.fix().execute().unfixedItems().stream())
				.map(FixResult.Unfixed::reason)
				.toList();
	}

	@Test
	void missingSecretIsPushedAndTheNextCheckIsClean() {
		assertAFixConverges(
				List.of(),
				"value",
				"dependabot_secrets.NPM_TOKEN: missing"
		);
	}

	@Test
	void secretWithoutABaselineIsPushedAndTheNextCheckIsClean() {
		assertAFixConverges(
				List.of(new ActualSecret("NPM_TOKEN", "t0")),
				"value",
				"dependabot_secrets.NPM_TOKEN: exists but has no recorded baseline (--fix pushes the configured value)"
		);
	}

	@Test
	void secretChangedOnGitHubIsPushedAndTheNextCheckIsClean() {
		state.recordSecret(
				SecretStore.DEPENDABOT,
				new RepoRef("owner", "repo"),
				"NPM_TOKEN",
				"t0",
				state.hash("value")
		);
		assertAFixConverges(
				List.of(new ActualSecret("NPM_TOKEN", "t1")),
				"value",
				"dependabot_secrets.NPM_TOKEN: changed outside drifty (recorded t0, now t1)"
		);
	}

	@Test
	void rotatedValueIsPushedAndTheNextCheckIsClean() {
		state.recordSecret(
				SecretStore.DEPENDABOT,
				new RepoRef("owner", "repo"),
				"NPM_TOKEN",
				"t0",
				state.hash("old")
		);
		assertAFixConverges(
				List.of(new ActualSecret("NPM_TOKEN", "t0")),
				"new",
				"dependabot_secrets.NPM_TOKEN: config value changed since last push"
		);
	}

	/**
	 * Reads the listing back after the push, the way the next run does, rather
	 * than trusting what the fix recorded.
	 */
	private void assertAFixConverges(
			List<ActualSecret> before,
			String value,
			String drift
	) {
		stubFor(get(urlEqualTo(SECRETS + "/public-key")).willReturn(okJson("""
				{"key_id": "dependabot-key", "key": "%s"}
				""".formatted(TEST_PUBLIC_KEY))));
		stubFor(
				put(urlEqualTo(SECRETS + "/NPM_TOKEN")).willReturn(status(201))
		);
		String pushed = """
				{"name": "NPM_TOKEN", "created_at": "%s", "updated_at": "%s"}
				""".formatted(PUSHED_AT, PUSHED_AT);
		stubFor(
				get(urlEqualTo(SECRETS + "/NPM_TOKEN"))
						.willReturn(okJson(pushed))
		);
		stubFor(
				get(urlPathEqualTo(SECRETS))
						.willReturn(okJson("{\"secrets\": [" + pushed + "]}"))
		);
		var values = Map.of("dependabot/repo-NPM_TOKEN", value);
		var desired = List.of("NPM_TOKEN");
		var group = group(desired, before, values);

		assertThat(messages(group)).containsExactly(drift);
		assertThat(unfixed(group)).isEmpty();

		verify(
				1,
				putRequestedFor(urlEqualTo(SECRETS + "/NPM_TOKEN"))
						.withRequestBody(
								matchingJsonPath(
										"$[?(@.key_id == 'dependabot-key')]"
								)
						)
						.withRequestBody(matchingJsonPath("$.encrypted_value"))
		);
		verify(0, anyRequestedFor(urlMatching(".*/actions/.*")));
		var after = client
				.getSecrets(
						new RepoRef("owner", "repo"),
						SecretStore.DEPENDABOT
				)
				.stream()
				.map(
						secret -> new ActualSecret(
								secret.name(),
								secret.updatedAt()
						)
				)
				.toList();
		assertThat(messages(group(desired, after, values))).isEmpty();
	}

	@Test
	void extraSecretDriftyPushedIsDeletedAndForgotten() {
		stubFor(
				delete(urlEqualTo(SECRETS + "/OLD"))
						.willReturn(aResponse().withStatus(204))
		);
		state.recordSecret(
				SecretStore.DEPENDABOT,
				new RepoRef("owner", "repo"),
				"OLD",
				"t1",
				state.hash("v")
		);

		var group = group(
				List.of(),
				List.of(new ActualSecret("OLD", "t1")),
				Map.of()
		);

		assertThat(unfixed(group)).isEmpty();
		verify(deleteRequestedFor(urlEqualTo(SECRETS + "/OLD")));
		assertThat(
				state.secretRecord(
						SecretStore.DEPENDABOT,
						new RepoRef("owner", "repo"),
						"OLD"
				)
		).isNull();
	}

	/**
	 * An Actions secret of the same name that drifty did push says nothing
	 * about who made this one.
	 */
	@Test
	void extraSecretDriftyDidNotPushIsLeftAlone() {
		state.recordActionSecret(
				new RepoRef("owner", "repo"),
				"OLD",
				"t1",
				state.hash("v")
		);

		assertThat(
				unfixed(
						group(
								List.of(),
								List.of(new ActualSecret("OLD", "t1")),
								Map.of()
						)
				)
		).containsExactly("drifty does not delete secrets it did not create");
	}

	@Test
	void extraSecretChangedSinceDriftyPushedItIsLeftAlone() {
		state.recordSecret(
				SecretStore.DEPENDABOT,
				new RepoRef("owner", "repo"),
				"OLD",
				"t1",
				state.hash("v")
		);

		assertThat(
				unfixed(
						group(
								List.of(),
								List.of(new ActualSecret("OLD", "t2")),
								Map.of()
						)
				)
		).containsExactly(
				"drifty does not delete a secret changed since it pushed it"
		);
	}

	/** The Actions secret's value must not stand in for a missing one. */
	@Test
	void aValueUnderTheActionsKeyIsNotUsed() {
		assertThat(
				unfixed(
						group(
								List.of("NPM_TOKEN"),
								List.of(),
								Map.of(
										"repo-NPM_TOKEN",
										"actions",
										"repo-dependabot-NPM_TOKEN",
										"environment"
								)
						)
				)
		).containsExactly(
				"no value for dependabot/repo-NPM_TOKEN in DRIFTY_GITHUB_SECRETS"
		);
	}

}
