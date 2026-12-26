package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.noContent;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.SecretStore;
import io.github.arlol.githubcheck.drift.ManagedGroups;
import io.github.arlol.githubcheck.drift.SecretValues;
import io.github.arlol.githubcheck.export.AccountExporter;
import io.github.arlol.githubcheck.export.PklNode;
import io.github.arlol.githubcheck.export.PklWriter;
import io.github.arlol.githubcheck.export.SchemaDefaults;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

/**
 * An organization that shares a secret, a variable and a runner group with
 * selected repositories. The lists are what GitHub answered on 2026-12-26: a
 * repository in them has no {@code archived}, unlike in the listing.
 */
class OrgSelectedRepositoriesTest {

	private static final String ACTIONS = "/orgs/acme/actions";
	private static final String LIST = """
			{"total_count": 1, "repositories": [
			  {"id": 1, "node_id": "R_1", "name": "widget",
			   "full_name": "acme/widget", "private": false,
			   "owner": {"login": "acme", "id": 5}, "description": null,
			   "fork": false, "url": "https://api.github.com/repos/acme/widget"}
			]}
			""";
	private static final Drifty.OrgManaged MANAGED = new Drifty.OrgManaged(
			Drifty.ManageMode.ONLY,
			List.of(
					Drifty.OrgGroupName.ORG_ACTION_SECRETS,
					Drifty.OrgGroupName.ORG_ACTION_VARIABLES,
					Drifty.OrgGroupName.ORG_RUNNER_GROUPS
			)
	);

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options())
			.build();

	private final DriftyState state = new DriftyState();

	@BeforeEach
	void setUp() {
		answers("/orgs/acme", "{\"login\": \"acme\"}");
		answers("/orgs/acme/repos", """
				[{"id": 1, "name": "widget", "archived": false}]
				""");
		answers(ACTIONS + "/secrets", """
				{"secrets": [{"name": "TOKEN", "visibility": "selected",
				  "updated_at": "2024-01-01T00:00:00Z"}]}
				""");
		answers(
				ACTIONS + "/variables",
				"""
						{"variables": [{"name": "REGION", "value": "eu", "visibility": "selected"}]}
						"""
		);
		answers(ACTIONS + "/runner-groups", """
				{"runner_groups": [{"id": 2, "name": "gpu", "default": false,
				  "visibility": "selected", "inherited": false,
				  "allows_public_repositories": false,
				  "restricted_to_workflows": false, "selected_workflows": []}]}
				""");
		answers(ACTIONS + "/secrets/TOKEN/repositories", LIST);
		answers(ACTIONS + "/variables/REGION/repositories", LIST);
		answers(ACTIONS + "/runner-groups/2/repositories", LIST);
		state.recordOrgSecret(
				SecretStore.ACTIONS,
				"acme",
				"TOKEN",
				"2024-01-01T00:00:00Z",
				state.hash("value")
		);
	}

	@Test
	void aCheckComparesTheLists() {
		assertThat(check(false, "eu", "widget").diffs()).isEmpty();

		assertThat(check(false, "eu").diffs()).containsExactlyInAnyOrder(
				"org_action_secrets.TOKEN.selected_repositories extra: [widget]",
				"org_action_variables.REGION.selected_repositories extra: [widget]",
				"org_runner_groups.gpu.selected_repositories extra: [widget]"
		);
	}

	@Test
	void aFixWritesTheOrganization() {
		wm.stubFor(any(anyUrl()).atPriority(9).willReturn(noContent()));
		wm.stubFor(
				patch(urlPathEqualTo(ACTIONS + "/variables/REGION"))
						.willReturn(noContent())
		);

		assertThat(check(true, "us", "widget").fixReports())
				.extracting(CheckResult.FixReport::message)
				.containsExactly("org_action_variables.REGION.value: FIXED");

		wm.verify(
				1,
				patchRequestedFor(urlPathEqualTo(ACTIONS + "/variables/REGION"))
		);
	}

	@Test
	void anExportNamesTheRepositories() {
		var failures = FetchFailures.collecting();
		var read = new OrganizationStateReader(client(), failures)
				.fetchState("acme", ManagedGroups.of(MANAGED));

		String exported = PklWriter.write(
				new PklNode.Obj(
						List.of(
								AccountExporter.organization(
										read,
										failures.failures(),
										List.of(),
										SchemaDefaults.of(
												Path.of("config/drifty.pkl")
														.toAbsolutePath()
														.toString()
										)
								)
						)
				)
		);

		assertThat(exported.split("\"widget\"", -1)).hasSize(4);
		assertThat(exported)
				.contains("[\"TOKEN\"]", "[\"REGION\"]", "[\"gpu\"]");
	}

	/** There it decides what is compared, so a missing one is not false. */
	@ParameterizedTest
	@ValueSource(strings = { "/orgs/acme/repos", "/user/repos" })
	void aListingWithoutArchivedIsRefused(String listing) {
		answers(listing, "[{\"id\": 1, \"name\": \"widget\"}]");

		assertThatThrownBy(
				() -> (listing.startsWith("/user")
						? client().listUserRepos("acme")
						: client().listOrgRepos("acme").orElseThrow()).size()
		).hasStackTraceContaining("archived");
	}

	private CheckResult.Entry check(
			boolean fix,
			String region,
			String... repositories
	) {
		var selected = List.of(repositories);
		var entry = new OrganizationChecker(
				client(),
				fix,
				Map.of(
						SecretValues
								.orgKey(SecretStore.ACTIONS, "acme", "TOKEN"),
						"value"
				),
				state
		).check(
				"acme",
				Desired.organization()
						.withManaged(MANAGED)
						.withActionsSecrets(
								Map.of(
										"TOKEN",
										Desired.orgSecret()
												.withVisibility(
														Drifty.SecretVisibility.SELECTED
												)
												.withSelectedRepositories(
														selected
												)
								)
						)
						.withActionsVariables(
								Map.of(
										"REGION",
										Desired.orgVariable(region)
												.withVisibility(
														Drifty.SecretVisibility.SELECTED
												)
												.withSelectedRepositories(
														selected
												)
								)
						)
						.withRunnerGroups(
								Map.of(
										"gpu",
										Desired.runnerGroup()
												.withVisibility(
														Drifty.RunnerGroupVisibility.SELECTED
												)
												.withSelectedRepositories(
														selected
												)
								)
						),
				client().listOrgRepos("acme").orElseThrow()
		);
		assertThat(entry.error()).isNull();
		return entry;
	}

	private static void answers(String path, String body) {
		wm.stubFor(get(urlPathEqualTo(path)).willReturn(okJson(body)));
	}

	private static GitHubClient client() {
		return new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token"
		);
	}

}
