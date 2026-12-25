package io.github.arlol.githubcheck.drift;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.actual.ActualSecret;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

@ExtendWith(LoopbackWireMock.class)
class EnvironmentSecretsDriftGroupTest {

	private static ActualSecret secret(String name, String updatedAt) {
		return new ActualSecret(name, updatedAt);
	}

	private static List<DriftItem> items(EnvironmentSecretsDriftGroup group) {
		return group.detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();
	}

	@Test
	void detectsExtraSecret_whenNoDesiredSecrets() {
		var desired = Desired.repository("repo")
				.withEnvironments(Map.of("production", Desired.environment()));
		var group = new EnvironmentSecretsDriftGroup(
				desired.environments,
				Map.of(
						"production",
						List.of(secret("EXTRA_SECRET", "2024-01-01T00:00:00Z"))
				),
				new SecretValues(Map.of(), Set.of()),
				new DriftyState(),
				null,
				new RepoRef("owner", "repo")
		);

		var items = items(group);

		assertThat(items).hasSize(1);
		assertThat(items.getFirst()).isInstanceOf(DriftItem.SectionExtra.class);
		assertThat(items.getFirst().path()).isEqualTo(
				"environment_secrets.production.secrets.EXTRA_SECRET"
		);
	}

	@Test
	void extraSecretDriftyPushedIsDeletedAndForgotten(WireMockRuntimeInfo wm) {
		var url = "/repos/owner/repo/environments/production/secrets/OLD";
		stubFor(
				delete(urlEqualTo(url)).willReturn(aResponse().withStatus(204))
		);
		var state = new DriftyState();
		state.recordEnvironmentSecret(
				new RepoRef("owner", "repo"),
				"production",
				"OLD",
				"t1",
				state.hash("v")
		);
		var desired = Desired.repository("repo")
				.withEnvironments(Map.of("production", Desired.environment()));
		var group = new EnvironmentSecretsDriftGroup(
				desired.environments,
				Map.of("production", List.of(secret("OLD", "t1"))),
				new SecretValues(Map.of(), Set.of()),
				state,
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				new RepoRef("owner", "repo")
		);

		assertThat(group.detect().getFirst().fix().execute().unfixedItems())
				.isEmpty();

		verify(deleteRequestedFor(urlEqualTo(url)));
		assertThat(
				state.environmentSecretRecord(
						new RepoRef("owner", "repo"),
						"production",
						"OLD"
				)
		).isNull();
	}

	@Test
	void detectsMissingBaseline_whenSecretExistsWithoutRecordedBaseline() {
		var desired = Desired.repository("repo")
				.withEnvironments(
						Map.of(
								"production",
								Desired.environment()
										.withSecrets(List.of("DB_PASS"))
						)
				);
		var group = new EnvironmentSecretsDriftGroup(
				desired.environments,
				Map.of(
						"production",
						List.of(secret("DB_PASS", "2024-01-01T00:00:00Z"))
				),
				new SecretValues(Map.of(), Set.of()),
				new DriftyState(),
				null,
				new RepoRef("owner", "repo")
		);

		var items = items(group);

		assertThat(items).hasSize(1);
		assertThat(items.getFirst())
				.isInstanceOf(DriftItem.SecretMissingBaseline.class);
		assertThat(items.getFirst().message()).isEqualTo(
				"environment_secrets.production.secrets.DB_PASS: exists but has no "
						+ "recorded baseline (--fix pushes the configured value)"
		);
	}

	@Test
	void detectsMissingSecret() {
		var desired = Desired.repository("repo")
				.withEnvironments(
						Map.of(
								"production",
								Desired.environment()
										.withSecrets(List.of("DB_PASS"))
						)
				);
		var group = new EnvironmentSecretsDriftGroup(
				desired.environments,
				Map.of("production", List.of()),
				new SecretValues(Map.of(), Set.of()),
				new DriftyState(),
				null,
				new RepoRef("owner", "repo")
		);

		var items = items(group);

		assertThat(items).hasSize(1);
		assertThat(items.getFirst())
				.isInstanceOf(DriftItem.SectionMissing.class);
		assertThat(items.getFirst().message()).isEqualTo(
				"environment_secrets.production.secrets.DB_PASS: missing"
		);
	}

	@Test
	void detectsExtraSecret() {
		var desired = Desired.repository("repo")
				.withEnvironments(
						Map.of(
								"production",
								Desired.environment()
										.withSecrets(List.of("DB_PASS"))
						)
				);
		var group = new EnvironmentSecretsDriftGroup(
				desired.environments,
				Map.of(
						"production",
						List.of(
								secret("DB_PASS", "2024-01-01T00:00:00Z"),
								secret("STALE_KEY", "2024-01-01T00:00:00Z")
						)
				),
				new SecretValues(Map.of(), Set.of()),
				new DriftyState(),
				null,
				new RepoRef("owner", "repo")
		);

		var items = items(group);

		assertThat(items).hasSize(2);
		assertThat(items).anyMatch(
				i -> i instanceof DriftItem.SecretMissingBaseline && i.path()
						.equals(
								"environment_secrets.production.secrets.DB_PASS"
						)
		);
		assertThat(items).anyMatch(
				i -> i instanceof DriftItem.SectionExtra && i.path()
						.equals(
								"environment_secrets.production.secrets.STALE_KEY"
						)
		);
	}

	@Test
	void detectsPerItem_acrossMultipleEnvironments() {
		var desired = Desired.repository("repo")
				.withEnvironments(
						Map.of(
								"staging",
								Desired.environment()
										.withSecrets(List.of("STAGING_KEY")),
								"production",
								Desired.environment()
										.withSecrets(List.of("PROD_KEY"))
						)
				);
		var group = new EnvironmentSecretsDriftGroup(
				desired.environments,
				Map.of("staging", List.of(), "production", List.of()),
				new SecretValues(Map.of(), Set.of()),
				new DriftyState(),
				null,
				new RepoRef("owner", "repo")
		);

		var items = items(group);

		assertThat(items).hasSize(2);
		assertThat(items).anyMatch(
				i -> i instanceof DriftItem.SectionMissing && i.path()
						.equals(
								"environment_secrets.staging.secrets.STAGING_KEY"
						)
		);
		assertThat(items).anyMatch(
				i -> i instanceof DriftItem.SectionMissing && i.path()
						.equals(
								"environment_secrets.production.secrets.PROD_KEY"
						)
		);
	}

	@Test
	void noDrift_whenRecordedTimestampMatches() {
		var desired = Desired.repository("repo")
				.withEnvironments(
						Map.of(
								"production",
								Desired.environment()
										.withSecrets(List.of("DB_PASS"))
						)
				);
		var state = new DriftyState();
		state.recordEnvironmentSecret(
				new RepoRef("owner", "repo"),
				"production",
				"DB_PASS",
				"2024-01-01T00:00:00Z",
				state.hash("value")
		);
		var group = new EnvironmentSecretsDriftGroup(
				desired.environments,
				Map.of(
						"production",
						List.of(secret("DB_PASS", "2024-01-01T00:00:00Z"))
				),
				new SecretValues(Map.of(), Set.of()),
				state,
				null,
				new RepoRef("owner", "repo")
		);

		assertThat(group.detect()).isEmpty();
	}

	@Test
	void detectsSecretChanged_whenTimestampMismatch() {
		var desired = Desired.repository("repo")
				.withEnvironments(
						Map.of(
								"production",
								Desired.environment()
										.withSecrets(List.of("DB_PASS"))
						)
				);
		var state = new DriftyState();
		state.recordEnvironmentSecret(
				new RepoRef("owner", "repo"),
				"production",
				"DB_PASS",
				"2024-01-01T00:00:00Z",
				state.hash("value")
		);
		var group = new EnvironmentSecretsDriftGroup(
				desired.environments,
				Map.of(
						"production",
						List.of(secret("DB_PASS", "2024-06-01T00:00:00Z"))
				),
				new SecretValues(Map.of(), Set.of()),
				state,
				null,
				new RepoRef("owner", "repo")
		);

		var items = items(group);

		assertThat(items).hasSize(1);
		assertThat(items.getFirst())
				.isInstanceOf(DriftItem.SecretChanged.class);
	}

	@Test
	void detectsSecretValueChanged_whenConfigValueChanged() {
		var desired = Desired.repository("repo")
				.withEnvironments(
						Map.of(
								"production",
								Desired.environment()
										.withSecrets(List.of("DB_PASS"))
						)
				);
		var state = new DriftyState();
		state.recordEnvironmentSecret(
				new RepoRef("owner", "repo"),
				"production",
				"DB_PASS",
				"2024-01-01T00:00:00Z",
				state.hash("old-value")
		);
		var group = new EnvironmentSecretsDriftGroup(
				desired.environments,
				Map.of(
						"production",
						List.of(secret("DB_PASS", "2024-01-01T00:00:00Z"))
				),
				new SecretValues(
						Map.of("repo-production-DB_PASS", "new-value"),
						Set.of()
				),
				state,
				null,
				new RepoRef("owner", "repo")
		);

		var items = items(group);

		assertThat(items).hasSize(1);
		assertThat(items.getFirst())
				.isInstanceOf(DriftItem.SecretValueChanged.class);
		assertThat(items.getFirst().message()).isEqualTo(
				"environment_secrets.production.secrets.DB_PASS: "
						+ "config value changed since last push"
		);
	}

	/** See {@code ActionSecretsDriftGroupTest}. */
	@Test
	void aRespelledSecretIsNeverDeleted() {
		var state = new DriftyState();
		var repo = new RepoRef("owner", "repo");
		for (String name : List.of("PAT", "OLD")) {
			state.recordEnvironmentSecret(
					repo,
					"Production",
					name,
					"t1",
					state.hash("v")
			);
		}
		var group = new EnvironmentSecretsDriftGroup(
				Map.of(
						"Production",
						Desired.environment().withSecrets(List.of("pat"))
				),
				Map.of(
						"production",
						List.of(secret("PAT", "t1"), secret("OLD", "t1"))
				),
				new SecretValues(Map.of(), Set.of()),
				state,
				null,
				repo
		);

		String prefix = "environment_secrets.Production.secrets.";
		assertThat(items(group))
				.containsExactly(new DriftItem.SectionExtra(prefix + "OLD"));
	}

	/** See {@code ActionSecretsDriftGroupTest}. */
	@Test
	void anExtraSecretIsDeletedWhateverTheCaseOfItsRecord(
			WireMockRuntimeInfo wm
	) {
		String url = "/repos/owner/repo/environments/production/secrets/NPM_TOKEN";
		stubFor(
				delete(urlEqualTo(url)).willReturn(aResponse().withStatus(204))
		);
		var state = new DriftyState();
		var repo = new RepoRef("owner", "repo");
		state.recordEnvironmentSecret(
				repo,
				"Production",
				"npm_token",
				"t1",
				"hash"
		);
		var group = new EnvironmentSecretsDriftGroup(
				Map.of("production", Desired.environment()),
				Map.of("production", List.of(secret("NPM_TOKEN", "t1"))),
				new SecretValues(Map.of(), Set.of()),
				state,
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				repo
		);

		assertThat(group.detect().getFirst().fix().execute().unfixedItems())
				.isEmpty();

		verify(deleteRequestedFor(urlEqualTo(url)));
		assertThat(
				state.environmentSecretRecord(repo, "Production", "npm_token")
		).isNull();
	}

}
