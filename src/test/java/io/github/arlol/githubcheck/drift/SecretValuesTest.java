package io.github.arlol.githubcheck.drift;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.SecretStore;

class SecretValuesTest {

	@Test
	void theFullKeyWinsOverTheShortOne() {
		var repo = new RepoRef("acme", "repo");
		var values = new SecretValues(
				Map.of(
						"repo-X",
						"short",
						"@acme/repo/X",
						"full",
						"dependabot/repo-X",
						"short",
						"dependabot/@acme/repo/X",
						"full"
				),
				Set.of()
		);

		assertThat(values.actionKey(repo, "X")).isEqualTo("@acme/repo/X");
		assertThat(values.storeKey(SecretStore.DEPENDABOT, repo, "X"))
				.isEqualTo("dependabot/@acme/repo/X");
		assertThat(values.environmentKey(repo, "prod", "X"))
				.isEqualTo("repo-prod-X");
		assertThat(values.webhookKey(repo, "X")).isEqualTo("repo-webhook-X");
	}

	/** Both have the short key {@code repo-webhook-X}. */
	@Test
	void theFullKeyTellsAWebhookFromAnEnvironmentCalledWebhook() {
		var repo = new RepoRef("acme", "repo");
		var values = new SecretValues(Map.of(), Set.of("repo"));

		assertThat(values.webhookKey(repo, "X"))
				.isEqualTo("webhook/@acme/repo/X");
		assertThat(values.environmentKey(repo, "webhook", "X"))
				.isEqualTo("@acme/repo/webhook-X");
	}

	/** A name is any text, a login has neither a slash nor an {@code @}. */
	@Test
	void noTwoRegistriesShareAKey() {
		var keys = new ArrayList<String>();
		for (String org : List.of("acme", "acme-east", "org-acme")) {
			for (String name : List.of(
					"npm",
					"east-npm",
					"east/npm",
					"/npm",
					"",
					"acme/npm",
					"@acme/npm"
			)) {
				keys.add(SecretValues.registryKey(org, name));
			}
		}

		assertThat(keys).doesNotHaveDuplicates();
	}

	/** Both have the short key {@code foo-bar-X}. */
	@Test
	void theFullKeyTellsARepositoryFromAnotherOnesEnvironment() {
		var values = new SecretValues(Map.of(), Set.of("foo", "foo-bar"));

		assertThat(
				values.environmentKey(new RepoRef("acme", "foo"), "bar", "X")
		).isEqualTo("@acme/foo/bar-X");
		assertThat(values.actionKey(new RepoRef("acme", "foo-bar"), "X"))
				.isEqualTo("@acme/foo-bar/X");
	}

}
