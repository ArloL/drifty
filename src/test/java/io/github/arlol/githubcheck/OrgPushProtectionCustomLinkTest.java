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

/** The link an organization shows where push protection stops a push. */
@ExtendWith(LoopbackWireMock.class)
class OrgPushProtectionCustomLinkTest {

	private static final String LINK = "https://example.com/leaked-secrets";

	private static final String PATH = "org_settings.secret_scanning_push_protection_custom_link";

	private static final String OWNER = """
			{
			  "login": "my-org",
			  "default_repository_permission": "read",
			  "default_repository_branch": "main",
			  "has_organization_projects": true,
			  "has_repository_projects": true,
			  "secret_scanning_push_protection_custom_link": %s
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
	void anUndeclaredLinkIsNotCompared() {
		stubOrg(OWNER.formatted("\"" + LINK + "\""));

		assertThat(run(false, null).status()).isEqualTo(CheckResult.Status.OK);
	}

	@Test
	void theDeclaredLinkMatches() {
		stubOrg(OWNER.formatted("\"" + LINK + "\""));

		assertThat(run(false, LINK).status()).isEqualTo(CheckResult.Status.OK);
	}

	@Test
	void noLinkMatchesADeclaredEmptyOne() {
		stubOrg(OWNER.formatted("null"));

		assertThat(run(false, "").status()).isEqualTo(CheckResult.Status.OK);
	}

	@Test
	void aMissingLinkIsSet() {
		stubOrg(OWNER.formatted("null"));
		stubPatch(OWNER.formatted("null"));

		CheckResult.Entry entry = run(true, LINK);

		assertThat(entry.fixReports()).singleElement()
				.returns(PATH, CheckResult.FixReport::path)
				.returns(true, CheckResult.FixReport::fixed);
		verifySent(LINK);
	}

	/** GitHub answers the cleared link as null. */
	@Test
	void anEmptyLinkClearsTheOneGitHubHas() {
		stubOrg(OWNER.formatted("\"" + LINK + "\""));
		stubFor(
				patch(urlPathEqualTo("/orgs/my-org"))
						.willReturn(okJson(OWNER.formatted("null")))
		);

		CheckResult.Entry entry = run(true, "");

		assertThat(entry.fixReports()).singleElement()
				.returns(PATH, CheckResult.FixReport::path)
				.returns(true, CheckResult.FixReport::fixed);
		verifySent("");
	}

	@Test
	void aLinkGitHubDoesNotShowIsUnknownAndNotWritten() {
		stubOrg(NO_OWNER);
		stubPatch(NO_OWNER);

		for (String wanted : List.of(LINK, "")) {
			assertThat(run(false, wanted).diffs())
					.filteredOn(diff -> diff.startsWith(PATH))
					.singleElement()
					.asString()
					.startsWith(PATH + ": want=" + wanted + " unavailable: ")
					.contains("only to an owner");

			assertThat(run(true, wanted).fixReports())
					.filteredOn(report -> report.path().equals(PATH))
					.singleElement()
					.returns(PATH, CheckResult.FixReport::path)
					.returns(false, CheckResult.FixReport::fixed)
					.returns(true, CheckResult.FixReport::unavailable);
		}

		verify(0, patchRequestedFor(urlPathEqualTo("/orgs/my-org")));
	}

	private CheckResult.Entry run(boolean fix, @Nullable String link) {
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
						.withSecretScanningPushProtectionCustomLink(link),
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

	private static void verifySent(String link) {
		verify(
				1,
				patchRequestedFor(
						urlPathEqualTo("/orgs/my-org")
				).withRequestBody(
						equalToJson(
								"{\"secret_scanning_push_protection_custom_link\": \""
										+ link + "\"}"
						)
				)
		);
	}

}
