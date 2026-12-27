package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.noContent;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.status;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.stubbing.Scenario;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.drift.ManagedGroups;
import io.github.arlol.githubcheck.export.AccountExporter;
import io.github.arlol.githubcheck.export.PklNode;
import io.github.arlol.githubcheck.export.PklWriter;
import io.github.arlol.githubcheck.export.SchemaDefaults;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

class OrgDependabotRepositoryAccessTest {

	private static final String PATH = "/orgs/acme/dependabot/repository-access";
	private static final String GROUP = "org_dependabot_repository_access";
	private static final String WIDGET = "{\"id\": 1, \"name\": \"widget\", \"full_name\": \"acme/widget\"}";
	private static final String GADGET = "{\"id\": 2, \"name\": \"gadget\", \"full_name\": \"acme/gadget\"}";
	private static final String FOREIGN = "{\"id\": 9, \"name\": \"widget\", \"full_name\": \"other/widget\"}";

	private static final String STAYS = "drifty does not take off a repository it could not put back: it is not among the organization's own";

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options())
			.build();

	@BeforeEach
	void setUp() {
		wm.stubFor(any(anyUrl()).willReturn(ok()));
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme"))
						.willReturn(okJson("{\"login\": \"acme\"}"))
		);
		wm.stubFor(get(urlPathEqualTo("/orgs/acme/repos")).willReturn(okJson("""
				[{"id": 1, "name": "widget", "archived": false},
				 {"id": 2, "name": "gadget", "archived": false}]
				""")));
	}

	@Test
	void undeclaredSendsNothing() {
		wm.stubFor(get(urlPathEqualTo(PATH)).willReturn(status(404)));

		assertThat(run(true, null).status()).isEqualTo(CheckResult.Status.OK);
		wm.verify(0, getRequestedFor(urlPathEqualTo(PATH)));
	}

	@Test
	void theSameNamesInAnotherCaseAreNoDrift() {
		lists(WIDGET, GADGET);

		assertThat(run(false, List.of("Gadget", "widget")).diffs()).isEmpty();
	}

	@Test
	void oneRequestAddsWhatIsMissingAndTakesOffWhatIsExtra() {
		listsThen(new String[] { WIDGET }, GADGET);

		assertThat(run(false, List.of("gadget")).diffs())
				.containsExactly(GROUP + " missing: [gadget], extra: [widget]");
		wm.verify(0, patchRequestedFor(urlPathEqualTo(PATH)));

		assertThat(messages(run(true, List.of("gadget"))))
				.containsExactly(GROUP + ": FIXED");
		wm.verify(
				1,
				patchRequestedFor(urlPathEqualTo(PATH))
						.withRequestBody(equalToJson("""
								{"repository_ids_to_add": [2],
								 "repository_ids_to_remove": [1]}
								"""))
		);
		assertThat(run(false, List.of("gadget")).diffs()).isEmpty();
	}

	/** GitHub lists it, and drifty has no id to add it with again. */
	@Test
	void anExtraOneOfAnotherAccountIsReportedAndStays() {
		listsThen(new String[] { WIDGET, FOREIGN }, FOREIGN);

		assertThat(messages(run(true, List.of()))).containsExactlyInAnyOrder(
				GROUP + ": FIXED",
				GROUP + ".other/widget: LEFT ALONE (" + STAYS + ")"
		);
		wm.verify(
				1,
				patchRequestedFor(urlPathEqualTo(PATH)).withRequestBody(
						equalToJson("{\"repository_ids_to_remove\": [1]}")
				)
		);

		assertThat(messages(run(true, List.of()))).containsExactly(
				GROUP + ".other/widget: LEFT ALONE (" + STAYS + ")"
		);
		wm.verify(1, patchRequestedFor(urlPathEqualTo(PATH)));
	}

	@Test
	void aDeclaredOneOfAnotherAccountIsNoDrift() {
		lists(FOREIGN);

		assertThat(run(false, List.of("other/widget")).diffs()).isEmpty();
	}

	@Test
	void anEmptyListTakesOffAllAndNamesNothingToAdd() {
		listsThen(new String[] { WIDGET });

		assertThat(messages(run(true, List.of())))
				.containsExactly(GROUP + ": FIXED");
		wm.verify(
				patchRequestedFor(urlPathEqualTo(PATH)).withRequestBody(
						equalToJson("{\"repository_ids_to_remove\": [1]}")
				)
		);
	}

	@Test
	void aRepositoryTheOrganizationDoesNotHaveStopsTheWrite() {
		lists(WIDGET);

		assertThat(messages(run(true, List.of("typo")))).containsExactly(
				GROUP + ": FAILED (no repository typo in acme)"
		);
		wm.verify(0, patchRequestedFor(urlPathEqualTo(PATH)));
	}

	@Test
	void aChangeGitHubTakesAndDoesNotMakeIsNotCalledFixed() {
		lists(WIDGET);
		wm.stubFor(patch(urlPathEqualTo(PATH)).willReturn(noContent()));

		assertThat(messages(run(true, List.of()))).containsExactly(
				GROUP + ": FAILED (GitHub accepted the change but did not apply it: it still reports [widget])"
		);
	}

	@Test
	void anEntryWithoutANameIsReported() {
		lists(WIDGET, "null");

		assertThat(run(false, List.of("widget")).diffs()).singleElement()
				.asString()
				.startsWith(GROUP + ": GitHub lists 1 more without a name");
		assertThat(export()).doesNotContain("dependabotRepositoryAccess")
				.contains("// " + GROUP + ": GitHub lists 1 more");
	}

	@Test
	void aRefusedReadIsReportedOnTheGroupAlone() {
		wm.stubFor(
				get(urlPathEqualTo(PATH)).willReturn(
						status(404).withBody("{\"message\": \"Not Found\"}")
				)
		);

		assertThat(run(false, List.of("widget")).diffs()).containsExactly(
				GROUP + ": want=[widget] unavailable: HTTP 404 GET /dependabot/repository-access on acme: Not Found"
		);
		assertThat(export()).contains("// " + GROUP + ": HTTP 404 GET");
	}

	@Test
	void anExportNamesThem() {
		lists(WIDGET, FOREIGN);

		assertThat(export()).contains("dependabotRepositoryAccess")
				.contains("\"widget\"")
				.contains("\"other/widget\"");
	}

	private static void lists(String... repositories) {
		wm.stubFor(
				get(urlPathEqualTo(PATH)).willReturn(okJson(body(repositories)))
		);
	}

	/** What the list holds, and what it holds after a PATCH. */
	private static void listsThen(String[] before, String... after) {
		wm.stubFor(
				get(urlPathEqualTo(PATH)).inScenario("access")
						.whenScenarioStateIs(Scenario.STARTED)
						.willReturn(okJson(body(before)))
		);
		wm.stubFor(
				patch(urlPathEqualTo(PATH)).inScenario("access")
						.willSetStateTo("written")
						.willReturn(noContent())
		);
		wm.stubFor(
				get(urlPathEqualTo(PATH)).inScenario("access")
						.whenScenarioStateIs("written")
						.willReturn(okJson(body(after)))
		);
	}

	private static String body(String... repositories) {
		return "{\"default_level\": \"public\", \"accessible_repositories\": ["
				+ String.join(",", repositories) + "]}";
	}

	private static GitHubClient client() {
		return new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token"
		);
	}

	private static Drifty.OrgManaged only() {
		return new Drifty.OrgManaged(
				Drifty.ManageMode.ONLY,
				List.of(Drifty.OrgGroupName.ORG_DEPENDABOT_REPOSITORY_ACCESS)
		);
	}

	private static String export() {
		var failures = FetchFailures.collecting();
		var read = new OrganizationStateReader(client(), failures)
				.fetchState("acme", ManagedGroups.of(only()));
		return PklWriter
				.write(
						new PklNode.Obj(
								List.of(
										AccountExporter.organization(
												read,
												failures.failures(),
												List.of(),
												SchemaDefaults
														.of("config/drifty.pkl")
										)
								)
						)
				);
	}

	private static CheckResult.Entry run(
			boolean fix,
			@Nullable List<String> repositories
	) {
		var client = client();
		CheckResult.Entry entry = new OrganizationChecker(
				client,
				fix,
				Map.of(),
				new DriftyState()
		).check(
				"acme",
				Desired.organization()
						.withDependabotRepositoryAccess(repositories)
						.withManaged(only()),
				client.listOrgRepos("acme").orElseThrow()
		);
		assertThat(entry.error()).isNull();
		return entry;
	}

	private static List<String> messages(CheckResult.Entry entry) {
		return entry.fixReports()
				.stream()
				.map(CheckResult.FixReport::message)
				.toList();
	}

}
