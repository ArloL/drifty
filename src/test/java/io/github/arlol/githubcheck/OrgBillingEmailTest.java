package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;

/** The address an organization gets its receipts at. */
@ExtendWith(LoopbackWireMock.class)
class OrgBillingEmailTest {

	private static final String ADDRESS = "billing@example.com";

	private static final String PATH = "org_settings.billing_email";

	private static final String OWNER = """
			{
			  "login": "my-org",
			  "default_repository_permission": "read",
			  "default_repository_branch": "main",
			  "has_organization_projects": true,
			  "has_repository_projects": true,
			  "billing_email": %s
			}
			""";

	/** What GitHub answers a token without owner rights. */
	private static final String NO_OWNER = """
			{
			  "login": "my-org",
			  "has_organization_projects": true,
			  "has_repository_projects": true
			}
			""";

	private GitHubClient client;

	@BeforeEach
	void setUp(WireMockRuntimeInfo wm) {
		client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
	}

	@Test
	void anUndeclaredAddressIsNotCompared() {
		stubOrg(OWNER.formatted("\"" + ADDRESS + "\""));

		assertThat(run(false, null).status()).isEqualTo(CheckResult.Status.OK);
	}

	@Test
	void theDeclaredAddressMatches() {
		stubOrg(OWNER.formatted("\"" + ADDRESS + "\""));

		assertThat(run(false, ADDRESS).status())
				.isEqualTo(CheckResult.Status.OK);
	}

	@Test
	void anotherAddressIsReportedAndReplaced() {
		stubOrg(OWNER.formatted("\"old@example.com\""));
		stubPatch(OWNER.formatted("\"old@example.com\""));

		assertThat(run(false, ADDRESS).diffs()).containsExactly(
				PATH + ": want=" + ADDRESS + " got=old@example.com"
		);

		assertThat(run(true, ADDRESS).fixReports()).singleElement()
				.returns(PATH, CheckResult.FixReport::path)
				.returns(true, CheckResult.FixReport::fixed);
		verifySent(ADDRESS);
	}

	/** An organization always has one, so null is not "none". */
	@Test
	void anOwnersAnswerWithoutAnAddressIsUnknownToo() {
		stubOrg(OWNER.formatted("null"));

		assertThat(run(true, ADDRESS).fixReports()).singleElement()
				.returns(PATH, CheckResult.FixReport::path)
				.returns(true, CheckResult.FixReport::unavailable);

		verify(0, patchRequestedFor(urlPathEqualTo("/orgs/my-org")));
	}

	@Test
	void anAddressGitHubDoesNotShowIsUnknownAndNotWritten() {
		stubOrg(NO_OWNER);
		stubPatch(NO_OWNER);

		assertThat(run(false, ADDRESS).diffs())
				.filteredOn(diff -> diff.startsWith(PATH))
				.singleElement()
				.asString()
				.startsWith(PATH + ": want=" + ADDRESS + " unavailable: ")
				.contains("only to an owner");

		assertThat(run(true, ADDRESS).fixReports())
				.filteredOn(report -> report.path().equals(PATH))
				.singleElement()
				.returns(false, CheckResult.FixReport::fixed)
				.returns(true, CheckResult.FixReport::unavailable);

		verify(0, patchRequestedFor(urlPathEqualTo("/orgs/my-org")));
	}

	private CheckResult.Entry run(boolean fix, @Nullable String address) {
		return new OrganizationChecker(
				client,
				fix,
				Map.of(),
				new DriftyState()
		).check(
				"my-org",
				Desired.organization()
						.withManaged(
								new Drifty.OrgManaged(
										Drifty.ManageMode.ONLY,
										List.of(
												Drifty.OrgGroupName.ORG_SETTINGS
										)
								)
						)
						.withBillingEmail(address),
				List.of()
		);
	}

	private static void stubOrg(String answer) {
		stubFor(get(urlPathEqualTo("/orgs/my-org")).willReturn(okJson(answer)));
	}

	private static void stubPatch(String entity) {
		stubFor(
				patch(urlPathEqualTo("/orgs/my-org"))
						.willReturn(PatchResponse.applying(entity))
		);
	}

	private static void verifySent(String address) {
		verify(
				1,
				patchRequestedFor(urlPathEqualTo("/orgs/my-org"))
						.withRequestBody(
								equalToJson(
										"{\"billing_email\": \"" + address
												+ "\"}"
								)
						)
		);
	}

}
