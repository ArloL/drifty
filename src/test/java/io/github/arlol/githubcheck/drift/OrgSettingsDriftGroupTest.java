package io.github.arlol.githubcheck.drift;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.findAll;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Actual;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;

@ExtendWith(LoopbackWireMock.class)
class OrgSettingsDriftGroupTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	/** The rows the schema's defaults leave out. */
	private static Drifty.Organization withMemberRights() {
		return Desired.organization()
				.withDefaultRepositoryPermission(
						Drifty.RepositoryPermission.READ
				)
				.withMembersCanCreateRepositories(true)
				.withMembersCanCreatePublicRepositories(true)
				.withMembersCanCreatePrivateRepositories(true)
				.withMembersCanCreatePages(true)
				.withMembersCanCreatePublicPages(true)
				.withMembersCanCreatePrivatePages(true)
				.withTwoFactorRequirementEnabled(false)
				.withMembersCanDeleteRepositories(true)
				.withMembersCanChangeRepoVisibility(true)
				.withMembersCanInviteOutsideCollaborators(true)
				.withMembersCanCreateTeams(true)
				.withMembersCanViewDependencyInsights(true)
				.withReadersCanCreateDiscussions(true)
				.withSecretScanningPushProtectionCustomLink(
						"https://example.com/leaked-secrets"
				)
				.withBillingEmail("billing@example.com");
	}

	@Test
	void noDriftWhenEverythingMatches() {
		var group = new OrgSettingsDriftGroup(
				Desired.organization(),
				Actual.organization(),
				null,
				"my-org"
		);

		assertThat(group.detect().getFirst().items()).isEmpty();
	}

	/** GitHub's default would give back a right somebody has taken away. */
	@Test
	void whatMembersMayDoIsComparedOnlyWhereDeclared() {
		var group = new OrgSettingsDriftGroup(
				Desired.organization(),
				Actual.driftedOrganization(),
				null,
				"my-org"
		);

		assertThat(group.detect().getFirst().items())
				.extracting(DriftItem::path)
				.contains(
						// These defaults take rights away.
						"org_settings.members_can_create_internal_repositories",
						"org_settings.members_can_fork_private_repositories",
						// Drift here is a right given to members.
						"org_settings.members_can_delete_issues"
				)
				.doesNotContain(
						"org_settings.default_repository_permission",
						"org_settings.members_can_create_repositories",
						"org_settings.members_can_create_public_repositories",
						"org_settings.members_can_create_private_repositories",
						"org_settings.members_can_create_pages",
						"org_settings.members_can_create_public_pages",
						"org_settings.members_can_create_private_pages",
						"org_settings.two_factor_requirement_enabled",
						"org_settings.members_can_delete_repositories",
						"org_settings.members_can_change_repo_visibility",
						"org_settings.members_can_invite_outside_collaborators",
						"org_settings.members_can_create_teams",
						"org_settings.members_can_view_dependency_insights",
						"org_settings.readers_can_create_discussions",
						"org_settings.secret_scanning_push_protection_custom_link",
						"org_settings.billing_email"
				);
	}

	@Test
	void detectsWritableDrift() {
		var group = new OrgSettingsDriftGroup(
				Desired.organization().withDescription("wanted"),
				Actual.organization(),
				null,
				"my-org"
		);

		List<DriftItem> items = group.detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();

		assertThat(items).extracting(DriftItem::path)
				.containsExactly("org_settings.description");
	}

	@Test
	void checkOnlySettingIsReportedAndNotWritten() {
		var group = new OrgSettingsDriftGroup(
				Desired.organization().withMembersCanDeleteRepositories(false),
				Actual.organization(),
				null,
				"my-org"
		);

		FixResult result = group.detect().getFirst().fix().execute();

		assertThat(result.unfixedItems()).singleElement().satisfies(unfixed -> {
			assertThat(unfixed.item().path())
					.isEqualTo("org_settings.members_can_delete_repositories");
			assertThat(unfixed.reason())
					.contains("cannot be changed through the API");
		});
	}

	/**
	 * Every writable row writes the setting it compared, checked one row at a
	 * time and derived from the table itself, so a row added to it is a case
	 * added here.
	 * <p>
	 * The rows pair a comparison with a builder call by hand. A row that
	 * compared {@code members_can_create_public_pages} and wrote
	 * {@code members_can_create_private_pages} passed every other test in this
	 * suite and would quietly write the wrong setting to a live organization.
	 * <p>
	 * Everything drifts here and the PATCH is refused, which is what makes each
	 * field arrive as its own request: the group re-sends them individually to
	 * find out which one GitHub actually rejected. Each of those requests is
	 * one wire field, and it has to be the field the drift item it belongs to
	 * named, carrying the value that item wanted.
	 */
	@Test
	void everyWritableSettingWritesTheFieldItCompared(WireMockRuntimeInfo wm)
			throws Exception {
		stubFor(
				patch(urlPathEqualTo("/orgs/my-org")).willReturn(
						aResponse().withStatus(422)
								.withBody("{\"message\": \"nope\"}")
				)
		);
		var group = new OrgSettingsDriftGroup(
				withMemberRights(),
				Actual.driftedOrganization(),
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				"my-org"
		);

		FixResult result = group.detect().getFirst().fix().execute();

		// A row with no write is reported with its own reason and never sent,
		// so the ones GitHub refused are exactly the writable ones.
		Map<String, JsonNode> wanted = new LinkedHashMap<>();
		for (FixResult.Unfixed unfixed : result.unfixedItems()) {
			if (unfixed.reason().contains("HTTP 422")) {
				var mismatch = (DriftItem.FieldMismatch) unfixed.item();
				wanted.put(
						mismatch.path().substring("org_settings.".length()),
						MAPPER.valueToTree(mismatch.wanted())
				);
			}
		}
		assertThat(wanted).as("writable settings").hasSize(23);

		List<LoggedRequest> requests = findAll(
				patchRequestedFor(urlPathEqualTo("/orgs/my-org"))
		);
		assertThat(requests).hasSize(wanted.size() + 1);

		ObjectNode batch = MAPPER.createObjectNode();
		wanted.forEach(batch::set);
		assertThat(body(requests.getFirst()))
				.as("the first request carries every drifted writable setting")
				.isEqualTo(batch);

		Map<String, JsonNode> sent = new LinkedHashMap<>();
		for (LoggedRequest request : requests.subList(1, requests.size())) {
			ObjectNode body = body(request);
			assertThat(body.size()).as("fields in %s", body).isEqualTo(1);
			var field = body.fields().next();
			sent.put(field.getKey(), field.getValue());
		}
		assertThat(sent).isEqualTo(wanted);
	}

	private static ObjectNode body(LoggedRequest request) throws Exception {
		return (ObjectNode) MAPPER.readTree(request.getBodyAsString());
	}

	/**
	 * Every writable row, answered by a GitHub that applied it, reads back as
	 * fixed — a row whose write named a different field than it compared would
	 * read back unchanged and be reported as not applied.
	 */
	@Test
	void everyWritableSettingIsConfirmedByTheAnswerOfAPatchThatTookIt(
			WireMockRuntimeInfo wm
	) {
		stubFor(
				patch(urlPathEqualTo("/orgs/my-org"))
						.willReturn(PatchResponse.applyingToOrganization())
		);
		var group = new OrgSettingsDriftGroup(
				withMemberRights(),
				Actual.driftedOrganization(),
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				"my-org"
		);

		FixResult result = group.detect().getFirst().fix().execute();

		assertThat(result.unfixedItems())
				.as("only the settings the PATCH does not accept")
				.hasSize(9)
				.allSatisfy(
						unfixed -> assertThat(unfixed.reason())
								.startsWith("cannot be changed through the API")
				);
	}

	@Test
	void aSettingGitHubAcceptsAndIgnoresIsNotFixed(WireMockRuntimeInfo wm) {
		stubFor(
				patch(urlPathEqualTo("/orgs/my-org")).willReturn(
						PatchResponse.ignoring(PatchResponse.ORGANIZATION)
				)
		);
		var group = new OrgSettingsDriftGroup(
				Desired.organization().withDescription("wanted"),
				Actual.organization(),
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				"my-org"
		);

		FixResult result = group.detect().getFirst().fix().execute();

		assertThat(result.unfixedItems()).singleElement().satisfies(unfixed -> {
			assertThat(unfixed.item().path())
					.isEqualTo("org_settings.description");
			assertThat(unfixed.reason()).startsWith(
					"GitHub accepted the change but did not apply it"
			);
		});
	}

}
