package io.github.arlol.githubcheck.drift;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.status;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.actual.ActualSecret;
import io.github.arlol.githubcheck.actual.ActualWebhook;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.SecretStore;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

/**
 * {@code acme/.github} and {@code umbrella/.github} in one config: neither the
 * value nor the state record of one may reach the other.
 */
@ExtendWith(LoopbackWireMock.class)
class SameNameInTwoAccountsTest {

	/** 32 zero bytes base64-encoded — a valid-length curve25519 public key. */
	private static final String TEST_PUBLIC_KEY = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=";

	private static final String HOOK_URL = "https://example.com/hook";
	private static final RepoRef ACME = new RepoRef("acme", ".github");
	private static final RepoRef UMBRELLA = new RepoRef("umbrella", ".github");

	/** When GitHub says each account's secret was last written. */
	private static final String ACME_PUSHED_AT = "2024-01-01T00:00:00Z";
	private static final String UMBRELLA_PUSHED_AT = "2024-02-02T00:00:00Z";

	enum Kind {

		ACTION(".github-X", "@%s/.github/X"),
		DEPENDABOT("dependabot/.github-X", "dependabot/@%s/.github/X"),
		CODESPACES("codespaces/.github-X", "codespaces/@%s/.github/X"),
		AGENTS("agents/.github-X", "agents/@%s/.github/X"),
		ENVIRONMENT(".github-prod-X", "@%s/.github/prod-X"),
		WEBHOOK(".github-webhook-X", "webhook/@%s/.github/X");

		final String shortKey;
		private final String fullKey;

		Kind(String shortKey, String fullKey) {
			this.shortKey = shortKey;
			this.fullKey = fullKey;
		}

		String fullKey(RepoRef repo) {
			return fullKey.formatted(repo.owner());
		}

	}

	private final DriftyState state = new DriftyState();
	private final Map<String, String> values = new LinkedHashMap<>();
	private GitHubClient client;

	@BeforeEach
	void setUp(WireMockRuntimeInfo wm) {
		client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		stubFor(any(anyUrl()).willReturn(status(204)));
		stub(ACME, ACME_PUSHED_AT);
		stub(UMBRELLA, UMBRELLA_PUSHED_AT);
	}

	private static void stub(RepoRef repo, String pushedAt) {
		String path = "/repos/" + repo + "/.*";
		stubFor(
				post(urlPathMatching(path + "hooks"))
						.willReturn(status(201).withBody("""
								{"id": 7, "name": "web", "active": true,
								 "events": ["push"],
								 "config": {"url": "%s", "content_type": "form",
								            "insecure_ssl": "0",
								            "secret": "********"},
								 "updated_at": "%s"}
								""".formatted(HOOK_URL, pushedAt)))
		);
		stubFor(get(urlPathMatching(path + "secrets/X")).willReturn(okJson("""
				{"name": "X", "created_at": "%s", "updated_at": "%s"}
				""".formatted(pushedAt, pushedAt))));
		stubFor(
				get(urlPathMatching(path + "secrets/public-key"))
						.willReturn(okJson("""
								{"key_id": "1", "key": "%s"}
								""".formatted(TEST_PUBLIC_KEY)))
		);
	}

	/** One value never says which of the two repositories it is for. */
	@ParameterizedTest
	@EnumSource
	void theShortKeyIsPushedToNeither(Kind kind) {
		values.put(kind.shortKey, "secret");

		assertThat(fix(kind, ACME, true, null))
				.containsExactly(noValue(kind.fullKey(ACME)));
		assertThat(fix(kind, UMBRELLA, true, null))
				.containsExactly(noValue(kind.fullKey(UMBRELLA)));
	}

	@ParameterizedTest
	@EnumSource
	void aPushToOneIsNoChangeInTheOther(Kind kind) {
		values.put(kind.shortKey, "ignored");
		values.put(kind.fullKey(ACME), "acme's");
		values.put(kind.fullKey(UMBRELLA), "umbrella's");

		assertThat(fix(kind, ACME, true, null)).isEmpty();
		assertThat(fix(kind, UMBRELLA, true, null)).isEmpty();

		assertThat(drift(kind, ACME, ACME_PUSHED_AT)).isEmpty();
		assertThat(drift(kind, UMBRELLA, UMBRELLA_PUSHED_AT)).isEmpty();
	}

	/**
	 * Someone else wrote umbrella's secret in the second drifty pushed acme's.
	 * An extra webhook is deleted whatever the state says, so it is not here.
	 */
	@ParameterizedTest
	@EnumSource(mode = EnumSource.Mode.EXCLUDE, names = "WEBHOOK")
	void aPushToOneDoesNotPermitADeletionInTheOther(Kind kind) {
		values.put(kind.shortKey, "secret");
		values.put(kind.fullKey(ACME), "secret");
		fix(kind, ACME, true, null);

		assertThat(fix(kind, UMBRELLA, false, ACME_PUSHED_AT)).containsExactly(
				"drifty does not delete secrets it did not create"
		);
	}

	private static String noValue(String key) {
		return "no value for " + key + " in DRIFTY_GITHUB_SECRETS";
	}

	private List<String> drift(Kind kind, RepoRef repo, String updatedAt) {
		return group(kind, repo, true, updatedAt).detect()
				.stream()
				.flatMap(fix -> fix.items().stream())
				.map(DriftItem::message)
				.toList();
	}

	/** Runs every fix and returns why some did nothing. */
	private List<String> fix(
			Kind kind,
			RepoRef repo,
			boolean declared,
			String updatedAt
	) {
		return group(kind, repo, declared, updatedAt).detect()
				.stream()
				.flatMap(fix -> fix.fix().execute().unfixedItems().stream())
				.map(FixResult.Unfixed::reason)
				.toList();
	}

	/** The group for a secret X, on GitHub since {@code updatedAt} if set. */
	private DriftGroup<?> group(
			Kind kind,
			RepoRef repo,
			boolean declared,
			String updatedAt
	) {
		var secretValues = new SecretValues(values, Set.of(".github"));
		List<String> desired = declared ? List.of("X") : List.of();
		List<ActualSecret> actual = updatedAt == null ? List.of()
				: List.of(new ActualSecret("X", updatedAt));
		return switch (kind) {
		case ACTION -> new ActionSecretsDriftGroup(
				desired,
				actual,
				secretValues,
				state,
				client,
				repo
		);
		case DEPENDABOT -> new StoredSecretsDriftGroup(
				SecretStore.DEPENDABOT,
				desired,
				actual,
				secretValues,
				state,
				client,
				repo
		);
		case CODESPACES -> new StoredSecretsDriftGroup(
				SecretStore.CODESPACES,
				desired,
				actual,
				secretValues,
				state,
				client,
				repo
		);
		case AGENTS -> new StoredSecretsDriftGroup(
				SecretStore.AGENTS,
				desired,
				actual,
				secretValues,
				state,
				client,
				repo
		);
		case ENVIRONMENT -> new EnvironmentSecretsDriftGroup(
				Map.of("prod", Desired.environment().withSecrets(desired)),
				Map.of("prod", actual),
				secretValues,
				state,
				client,
				repo
		);
		case WEBHOOK -> new WebhooksDriftGroup(
				Map.of("X", Desired.webhook(HOOK_URL).withSecret(true)),
				updatedAt == null ? List.of()
						: List.of(
								new ActualWebhook(
										7,
										HOOK_URL,
										"form",
										false,
										true,
										Set.of("push"),
										true,
										updatedAt
								)
						),
				secretValues,
				state,
				client,
				repo
		);
		};
	}

}
