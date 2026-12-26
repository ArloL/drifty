package io.github.arlol.githubcheck;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.UnreadableAnswerException;
import io.github.arlol.githubcheck.pkl.Drifty;

class FetchFailuresTest {

	@Test
	void strictRethrows() {
		assertThatThrownBy(
				() -> FetchFailures.STRICT
						.read(Drifty.OrgGroupName.ORG_TEAMS, () -> {
							throw new GitHubApiException("HTTP 403 reading x");
						}, List.of())
		).isInstanceOf(GitHubApiException.class);
	}

	@Test
	void checkingRecordsOnlyAnAnswerDriftyCannotRead() {
		var failures = FetchFailures.checking();

		List<String> value = failures
				.read(Drifty.OrgGroupName.ORG_TEAMS, () -> {
					throw new UnreadableAnswerException("no list");
				}, List.of());

		assertThat(value).isEmpty();
		assertThat(failures.byGroup())
				.containsExactly(Map.entry("org_teams", "no list"));
		assertThatThrownBy(
				() -> failures.read(Drifty.OrgGroupName.ORG_TEAMS, () -> {
					throw new GitHubApiException("HTTP 401 reading x");
				}, List.of())
		).hasMessage("HTTP 401 reading x");
		assertThatThrownBy(
				() -> failures.read(Drifty.OrgGroupName.ORG_TEAMS, () -> {
					throw new IllegalStateException("a bug");
				}, List.of())
		).hasMessage("a bug");
	}

	@Test
	void bothReasonsOfAGroupAreNamed() {
		var failures = FetchFailures.checking();
		for (String reason : List.of("b", "a")) {
			failures.read(Drifty.OrgGroupName.ORG_TEAMS, () -> {
				throw new UnreadableAnswerException(reason);
			}, null);
		}

		assertThat(failures.byGroup())
				.containsExactly(Map.entry("org_teams", "a; b"));
	}

	@Test
	void collectingRecordsTheFailureAndFallsBack() {
		var failures = FetchFailures.collecting();

		List<String> value = failures
				.read(Drifty.OrgGroupName.ORG_TEAMS, () -> {
					throw new GitHubApiException(
							"HTTP 403 reading /orgs/acme/teams: {\"message\":\"Forbidden\"}"
					);
				}, List.of());

		assertThat(value).isEmpty();
		assertThat(failures.failures()).singleElement().satisfies(failure -> {
			assertThat(failure.group()).isEqualTo("org_teams");
			assertThat(failure.reason())
					.isEqualTo("HTTP 403 reading /orgs/acme/teams");
		});
	}

	@Test
	void aSuccessfulReadIsNotRecorded() {
		var failures = FetchFailures.collecting();

		assertThat(
				failures.read(
						Drifty.OrgGroupName.ORG_TEAMS,
						() -> List.of("platform"),
						List.of()
				)
		).containsExactly("platform");
		assertThat(failures.failures()).isEmpty();
	}

}
