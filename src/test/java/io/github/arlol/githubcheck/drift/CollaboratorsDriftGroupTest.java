package io.github.arlol.githubcheck.drift;

import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.CheckResult;
import io.github.arlol.githubcheck.actual.ActualCollaborators;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

@ExtendWith(LoopbackWireMock.class)
class CollaboratorsDriftGroupTest {

	private GitHubClient client;

	@BeforeEach
	void setUp(WireMockRuntimeInfo wm) {
		client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
	}

	private CollaboratorsDriftGroup group(
			Map<String, Drifty.CollaboratorPermission> users,
			Map<String, Drifty.CollaboratorPermission> teams,
			ActualCollaborators actual,
			boolean organizationOwned
	) {
		return new CollaboratorsDriftGroup(
				users,
				teams,
				Map.of(),
				Map.of(),
				actual,
				organizationOwned,
				client,
				new RepoRef("owner", "repo")
		);
	}

	@Test
	void noDrift_whenPermissionsMatch() {
		var group = group(
				Map.of("alice", Drifty.CollaboratorPermission.PUSH),
				Map.of("core", Drifty.CollaboratorPermission.MAINTAIN),
				new ActualCollaborators(
						Map.of("alice", "push"),
						Map.of("core", "maintain")
				),
				true
		);

		assertThat(group.detect()).isEmpty();
		assertThat(group.name()).isEqualTo(Drifty.GroupName.COLLABORATORS);
	}

	@Test
	void missingAndDriftedCollaborators_arePutWithThePermission() {
		stubFor(
				put(urlPathEqualTo("/repos/owner/repo/collaborators/alice"))
						.willReturn(aResponse().withStatus(204))
		);
		stubFor(
				put(urlPathEqualTo("/repos/owner/repo/collaborators/bob"))
						.willReturn(aResponse().withStatus(201))
		);
		var group = group(
				Map.of(
						"alice",
						Drifty.CollaboratorPermission.ADMIN,
						"bob",
						Drifty.CollaboratorPermission.PULL
				),
				Map.of(),
				new ActualCollaborators(Map.of("alice", "push"), Map.of()),
				false
		);

		var fixes = group.detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.extracting(DriftItem::path)
				.containsExactlyInAnyOrder(
						"collaborators.alice",
						"collaborators.bob"
				);
		for (var fix : fixes) {
			assertThat(fix.fix().execute().unfixedItems()).isEmpty();
		}
		verify(
				putRequestedFor(
						urlPathEqualTo("/repos/owner/repo/collaborators/alice")
				).withRequestBody(equalToJson("{\"permission\": \"admin\"}"))
		);
		verify(
				putRequestedFor(
						urlPathEqualTo("/repos/owner/repo/collaborators/bob")
				).withRequestBody(equalToJson("{\"permission\": \"pull\"}"))
		);
	}

	@Test
	void teamAccess_isWrittenThroughTheOrganizationEndpoint() {
		stubFor(
				put(urlPathEqualTo("/orgs/owner/teams/core/repos/owner/repo"))
						.willReturn(aResponse().withStatus(204))
		);
		var group = group(
				Map.of(),
				Map.of("core", Drifty.CollaboratorPermission.PUSH),
				new ActualCollaborators(Map.of(), Map.of()),
				true
		);

		var fixes = group.detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.singleElement()
				.extracting(DriftItem::path)
				.isEqualTo("collaborators.teams.core");
		assertThat(fixes.getFirst().fix().execute().unfixedItems()).isEmpty();
		verify(
				putRequestedFor(
						urlPathEqualTo(
								"/orgs/owner/teams/core/repos/owner/repo"
						)
				).withRequestBody(equalToJson("{\"permission\": \"push\"}"))
		);
	}

	@Test
	void teamAccessOnAPersonalRepository_isAConfigError() {
		var group = group(
				Map.of(),
				Map.of("core", Drifty.CollaboratorPermission.PUSH),
				new ActualCollaborators(Map.of(), Map.of()),
				false
		);

		var fixes = group.detect();

		assertThat(fixes.getFirst().fix().execute().unfixedItems())
				.singleElement()
				.satisfies(unfixed -> {
					assertThat(unfixed.reason()).contains("personal account");
					assertThat(unfixed.outcome())
							.isEqualTo(CheckResult.Outcome.FAILED);
				});
	}

	/**
	 * Issue #156: the owner of a personal repository is already its admin
	 * through the ownership, and {@code PUT .../collaborators/{owner}} answers
	 * 422, so naming them is a config error to report rather than a write to
	 * attempt. {@code ActualTypes} keeps the owner out of the listing, which is
	 * why the actual state here holds nobody.
	 */
	@Test
	void theOwnerNamedAsACollaborator_isAConfigError() {
		var group = group(
				Map.of("owner", Drifty.CollaboratorPermission.PUSH),
				Map.of(),
				new ActualCollaborators(Map.of(), Map.of()),
				false
		);

		var fixes = group.detect();

		assertThat(fixes).singleElement().satisfies(fix -> {
			assertThat(fix.actionable()).isFalse();
			assertThat(fix.fix().execute().unfixedItems()).singleElement()
					.extracting(FixResult.Unfixed::outcome)
					.isEqualTo(CheckResult.Outcome.FAILED);
		});
		assertThat(fixes.getFirst().fix().execute().unfixedItems())
				.singleElement()
				.extracting(FixResult.Unfixed::reason)
				.asString()
				.contains("owns a repository");
	}

	@Test
	void extras_areReportedAndNeverRemoved() {
		var group = group(
				Map.of(),
				Map.of(),
				new ActualCollaborators(
						Map.of("stray", "pull"),
						Map.of("others", "pull")
				),
				true
		);

		var fixes = group.detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.allMatch(item -> item instanceof DriftItem.SectionExtra)
				.extracting(DriftItem::path)
				.containsExactlyInAnyOrder(
						"collaborators.stray",
						"collaborators.teams.others"
				);
		for (var fix : fixes) {
			assertThat(fix.fix().execute().unfixedItems()).singleElement()
					.extracting(FixResult.Unfixed::reason)
					.asString()
					.endsWith(
							": they would lose their access to the repository"
					);
			assertThat(fix.actionable()).isFalse();
		}
	}

	@Test
	void anotherCaseIsTheSameUserAndTeam() {
		var group = group(
				Map.of("Alice", Drifty.CollaboratorPermission.PUSH),
				Map.of("Core", Drifty.CollaboratorPermission.MAINTAIN),
				new ActualCollaborators(
						Map.of("alice", "push", "malice", "pull"),
						Map.of("core", "maintain", "score", "pull")
				),
				true
		);

		assertThat(group.detect()).flatExtracting(DriftFix::items)
				.extracting(DriftItem::message)
				.containsExactly(
						"collaborators.malice: extra (should not exist)",
						"collaborators.teams.score: extra (should not exist)"
				);
	}

	/** The listing shows a custom role as the level below it. */
	@Test
	void aCustomRoleUnderAnotherCaseIsLeftAlone() {
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/owner/repo/collaborators/Alice/permission"
						)
				).willReturn(okJson("""
						{"permission": "read", "role_name": "auditor"}
						"""))
		);
		stubFor(put(anyUrl()).willReturn(aResponse().withStatus(204)));

		for (String got : List
				.of("pull", ActualCollaborators.unknownRole("auditor"))) {
			var fixes = group(
					Map.of("Alice", Drifty.CollaboratorPermission.PUSH),
					Map.of(),
					new ActualCollaborators(Map.of("alice", got), Map.of()),
					true
			).detect();

			assertThat(fixes).flatExtracting(DriftFix::items)
					.containsExactly(
							new DriftItem.FieldMismatch(
									"collaborators.Alice",
									"push",
									got
							)
					);
			assertThat(fixes.getFirst().fix().execute().unfixedItems())
					.hasSize(1);
		}
		verify(0, putRequestedFor(anyUrl()));
	}

	@Test
	void aTeamsCustomRoleUnderAnotherCaseIsLeftAlone() {
		stubFor(put(anyUrl()).willReturn(aResponse().withStatus(204)));
		var fixes = group(
				Map.of(),
				Map.of("Core", Drifty.CollaboratorPermission.PUSH),
				new ActualCollaborators(
						Map.of(),
						Map.of(
								"core",
								ActualCollaborators.unknownRole("auditor")
						)
				),
				true
		).detect();

		assertThat(fixes).singleElement()
				.satisfies(
						fix -> assertThat(fix.fix().execute().unfixedItems())
								.hasSize(1)
				);
		verify(0, putRequestedFor(anyUrl()));
	}

}
