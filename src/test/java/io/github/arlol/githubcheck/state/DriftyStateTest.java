package io.github.arlol.githubcheck.state;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.SecretStore;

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
		state.recordOrgSecret(SecretStore.ACTIONS, "my-org", "PAT", "t2", "h2");

		assertThat(
				state.actionSecretRecord(new RepoRef("owner", "drifty"), "PAT")
						.valueHash()
		).isEqualTo("h1");
		assertThat(
				state.orgSecretRecord(SecretStore.ACTIONS, "my-org", "PAT")
						.valueHash()
		).isEqualTo("h2");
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

	/** The config may respell each of them, and GitHub respells the secret. */
	@Test
	void aRecordIsFoundReplacedAndForgottenInAnyCase() {
		var state = new DriftyState();
		var repo = new RepoRef("Acme", "Widget");
		var respelled = new RepoRef("acme", "widget");

		state.recordActionSecret(repo, "pat", "t1", "h1");
		state.recordActionSecret(respelled, "PAT", "t2", "h2");
		state.recordSecret(SecretStore.DEPENDABOT, repo, "pat", "t1", "h1");
		state.recordSecret(
				SecretStore.DEPENDABOT,
				respelled,
				"PAT",
				"t2",
				"h2"
		);
		state.recordEnvironmentSecret(repo, "Prod", "pat", "t1", "h1");
		state.recordEnvironmentSecret(respelled, "prod", "PAT", "t2", "h2");
		state.recordOrgSecret(SecretStore.ACTIONS, "Acme", "pat", "t1", "h1");
		state.recordOrgSecret(SecretStore.ACTIONS, "acme", "PAT", "t2", "h2");

		var last = new DriftyState.SecretRecord("t2", "h2");
		assertThat(state.actionSecretRecord(repo, "Pat")).isEqualTo(last);
		assertThat(state.secretRecord(SecretStore.DEPENDABOT, repo, "Pat"))
				.isEqualTo(last);
		assertThat(state.environmentSecretRecord(repo, "PROD", "Pat"))
				.isEqualTo(last);
		assertThat(state.orgSecretRecord(SecretStore.ACTIONS, "ACME", "Pat"))
				.isEqualTo(last);

		state.forgetActionSecret(repo, "Pat");
		state.forgetSecret(SecretStore.DEPENDABOT, repo, "Pat");
		state.forgetEnvironmentSecret(repo, "PROD", "Pat");
		state.forgetOrgSecret(SecretStore.ACTIONS, "ACME", "Pat");

		assertThat(state.isEmpty()).isTrue();
	}

	/** Left behind, it could pass for the last push. */
	@Test
	void aPushUnderAnotherSpellingDropsTheOldRecord() {
		var state = new DriftyState();
		var repo = new RepoRef("Acme", "Widget");
		var respelled = new RepoRef("acme", "widget");

		state.recordSecret(SecretStore.DEPENDABOT, repo, "pat", "t1", "h1");
		state.recordSecret(
				SecretStore.DEPENDABOT,
				respelled,
				"PAT",
				"t2",
				"h2"
		);
		state.recordEnvironmentSecret(repo, "Prod", "pat", "t1", "h1");
		state.recordEnvironmentSecret(respelled, "prod", "PAT", "t2", "h2");
		state.recordOrgSecret(SecretStore.ACTIONS, "Acme", "pat", "t1", "h1");
		state.recordOrgSecret(SecretStore.ACTIONS, "acme", "PAT", "t2", "h2");

		var old = state.repositories.get(repo.toString());
		assertThat(old.dependabotSecrets).isEmpty();
		assertThat(old.environmentSecrets.get("Prod")).isEmpty();
		assertThat(state.organizations.get("Acme").actionSecrets).isEmpty();
	}

	/** What a release that told spellings apart may have written. */
	@Test
	void theLaterPushCountsWhereAFileHasTwoSpellings() {
		var repo = new RepoRef("acme", "widget");
		var early = new DriftyState.SecretRecord("2026-01-01T00:00:00Z", "h1");
		var late = new DriftyState.SecretRecord("2026-02-01T00:00:00Z", "h2");
		for (boolean upperIsLate : List.of(true, false)) {
			var state = new DriftyState();
			var repoState = new DriftyState.RepoState();
			repoState.actionSecrets.put("PAT", upperIsLate ? late : early);
			repoState.actionSecrets.put("pat", upperIsLate ? early : late);
			state.repositories.put(repo.toString(), repoState);

			assertThat(state.actionSecretRecord(repo, "PAT")).isEqualTo(late);

			state.recordActionSecret(repo, "pat", "t3", "h3");
			assertThat(repoState.actionSecrets).containsOnlyKeys("pat");
		}
	}

	/** Its name is the config's own, so two may differ in case. */
	@Test
	void aWebhookIsFoundByItsExactNameInARepositoryInAnyCase() {
		var state = new DriftyState();
		state.recordWebhookSecret(new RepoRef("Acme", "Api"), "ci", "t1", "h");
		state.recordOrgWebhookSecret("Acme", "ci", "t1", "h");
		var repo = new RepoRef("acme", "api");

		assertThat(state.webhookSecretRecord(repo, "ci")).isNotNull();
		assertThat(state.webhookSecretRecord(repo, "CI")).isNull();
		assertThat(state.orgWebhookSecretRecord("acme", "ci")).isNotNull();
		assertThat(state.orgWebhookSecretRecord("acme", "CI")).isNull();
	}

}
