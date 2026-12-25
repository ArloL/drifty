package io.github.arlol.githubcheck.state;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import io.github.arlol.githubcheck.client.RepoRef;

class DriftyStateTest {

	@Test
	void hash_isStableForSameValue() {
		var state = new DriftyState();
		assertThat(state.hash("value")).isEqualTo(state.hash("value"));
	}

	@Test
	void hash_differsForDistinctValues() {
		var state = new DriftyState();
		assertThat(state.hash("one")).isNotEqualTo(state.hash("two"));
	}

	@Test
	void actionSecretRecord_isNull_whenNothingRecorded() {
		assertThat(
				new DriftyState().actionSecretRecord(
						new RepoRef("owner", "repo"),
						"NAME"
				)
		).isNull();
	}

	@Test
	void recordActionSecret_isReadBack() {
		var state = new DriftyState();
		state.recordActionSecret(
				new RepoRef("owner", "repo"),
				"NAME",
				"2024-01-01T00:00:00Z",
				"abc"
		);

		var record = state
				.actionSecretRecord(new RepoRef("owner", "repo"), "NAME");
		assertThat(record).isNotNull();
		assertThat(record.updatedAt()).isEqualTo("2024-01-01T00:00:00Z");
		assertThat(record.valueHash()).isEqualTo("abc");
	}

	@Test
	void recordEnvironmentSecret_isReadBack() {
		var state = new DriftyState();
		state.recordEnvironmentSecret(
				new RepoRef("owner", "repo"),
				"production",
				"NAME",
				"2024-01-01T00:00:00Z",
				"def"
		);

		var record = state.environmentSecretRecord(
				new RepoRef("owner", "repo"),
				"production",
				"NAME"
		);
		assertThat(record).isNotNull();
		assertThat(record.updatedAt()).isEqualTo("2024-01-01T00:00:00Z");
		assertThat(record.valueHash()).isEqualTo("def");
	}

	@Test
	void isEmpty_isTrue_whenOnlyTheSaltWasGenerated() {
		var state = new DriftyState();
		state.hash("value");

		assertThat(state.isEmpty()).isTrue();
	}

	@Test
	void isEmpty_isFalse_afterRecordingAnActionSecret() {
		var state = new DriftyState();
		state.recordActionSecret(
				new RepoRef("owner", "repo"),
				"NAME",
				"2024-01-01T00:00:00Z",
				"abc"
		);

		assertThat(state.isEmpty()).isFalse();
	}

	@Test
	void isEmpty_isFalse_afterRecordingAnEnvironmentSecret() {
		var state = new DriftyState();
		state.recordEnvironmentSecret(
				new RepoRef("owner", "repo"),
				"production",
				"NAME",
				"2024-01-01T00:00:00Z",
				"def"
		);

		assertThat(state.isEmpty()).isFalse();
	}

	@Test
	void isEmpty_isFalse_afterRecordingAWebhookSecret() {
		var repo = new DriftyState();
		repo.recordWebhookSecret(new RepoRef("owner", "repo"), "ci", "t", "h");
		assertThat(repo.isEmpty()).isFalse();
		assertThat(
				repo.webhookSecretRecord(new RepoRef("owner", "repo"), "ci")
						.valueHash()
		).isEqualTo("h");
		assertThat(repo.actionSecretRecord(new RepoRef("owner", "repo"), "ci"))
				.isNull();

		var org = new DriftyState();
		org.recordOrgWebhookSecret("my-org", "audit", "t", "h");
		assertThat(org.isEmpty()).isFalse();
		assertThat(org.orgWebhookSecretRecord("my-org", "audit").valueHash())
				.isEqualTo("h");
		assertThat(
				org.webhookSecretRecord(new RepoRef("owner", "my-org"), "audit")
		).isNull();
	}

	@Test
	void orgAndRepoSecretsAreRecordedSeparately() {
		var state = new DriftyState();
		state.recordActionSecret(
				new RepoRef("owner", "drifty"),
				"PAT",
				"t1",
				"h1"
		);
		state.recordOrgActionSecret("my-org", "PAT", "t2", "h2");

		assertThat(
				state.actionSecretRecord(new RepoRef("owner", "drifty"), "PAT")
						.valueHash()
		).isEqualTo("h1");
		assertThat(state.orgActionSecretRecord("my-org", "PAT").valueHash())
				.isEqualTo("h2");
		assertThat(state.isEmpty()).isFalse();
	}

	@Test
	void environmentSecretRecord_isNull_forUnknownEnvironment() {
		var state = new DriftyState();
		state.recordEnvironmentSecret(
				new RepoRef("owner", "repo"),
				"production",
				"NAME",
				"2024-01-01T00:00:00Z",
				"def"
		);
		assertThat(
				state.environmentSecretRecord(
						new RepoRef("owner", "repo"),
						"staging",
						"NAME"
				)
		).isNull();
	}

}
