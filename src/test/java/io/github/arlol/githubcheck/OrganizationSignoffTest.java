package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.extension.ResponseDefinitionTransformerV2;
import com.github.tomakehurst.wiremock.http.RequestMethod;
import com.github.tomakehurst.wiremock.http.ResponseDefinition;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;

/**
 * The commit sign-off an organization requires of all its repositories: each
 * then answers {@code true}, and GitHub refuses to switch it off.
 */
class OrganizationSignoffTest {

	private static final String ORG = "/orgs/acme";
	private static final String REPOSITORY = "/repos/acme/widget";
	private static final String DRIFT = "repo_settings.web_commit_signoff_required: want=false got=true";

	private static final Server SERVER = new Server();

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(SERVER))
			.build();

	@BeforeEach
	void setUp() {
		SERVER.organization = false;
		SERVER.repository = false;
		SERVER.hidden = false;
		SERVER.refusing = false;
		SERVER.description = "";
		wm.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(404)));
		for (String path : List.of(ORG, REPOSITORY)) {
			wm.stubFor(
					any(urlPathEqualTo(path)).willReturn(
							aResponse().withTransformers(SERVER.getName())
					)
			);
		}
		wm.stubFor(
				get(urlPathEqualTo(ORG + "/hooks")).willReturn(okJson("[]"))
		);
		for (String path : List.of("/orgs/acme/repos", "/user/repos")) {
			wm.stubFor(get(urlPathEqualTo(path)).willReturn(okJson("""
					[{"id": 1, "name": "widget", "archived": false}]
					""")));
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void aFalseIsLeftToTheOrganizationThatRequiresIt(boolean fix)
			throws Exception {
		SERVER.organization = true;

		var result = check(fix, organization(true), silent());

		assertThat(result.hasDrift()).isFalse();
		wm.verify(0, patchRequestedFor(anyUrl()));
		wm.verify(1, getRequestedFor(urlPathEqualTo(ORG)));
	}

	@Test
	void theOtherSettingsAreStillWritten() throws Exception {
		SERVER.organization = true;

		var result = check(
				true,
				organization(true),
				silent().withDescription("new")
		);

		assertThat(result.hasDrift()).isFalse();
		wm.verify(1, patchRequestedFor(anyUrl()));
		wm.verify(
				patchRequestedFor(urlPathEqualTo(REPOSITORY)).withRequestBody(
						equalToJson("{\"description\": \"new\"}")
				)
		);
	}

	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void aSignoffNoOrganizationRequiresIsDrift(boolean fix) throws Exception {
		SERVER.repository = true;

		var result = check(fix, organization(false), silent());

		if (fix) {
			assertThat(result.hasDrift()).isFalse();
			assertThat(SERVER.repository).isFalse();
		} else {
			assertThat(repository(result).diffs()).containsExactly(DRIFT);
		}
	}

	/** The organization is fixed first, so the check may say so too. */
	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void theConfigSwitchesItOn(boolean fix) throws Exception {
		SERVER.repository = true;

		var result = check(fix, organization(true), silent());

		assertThat(repository(result).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(result.hasDrift()).isEqualTo(!fix);
		assertThat(SERVER.organization).isEqualTo(fix);
		assertThat(SERVER.repository).isTrue();
	}

	/** What the repository has of its own shows only once it is off. */
	@ParameterizedTest
	@CsvSource({ "false, true", "true, true", "true, false" })
	void theConfigSwitchesItOff(boolean fix, boolean own) throws Exception {
		SERVER.organization = true;
		SERVER.repository = own;

		var result = check(fix, organization(false), silent());

		assertThat(repository(result).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(result.hasDrift()).isEqualTo(!fix);
		assertThat(SERVER.organization).isEqualTo(!fix);
		assertThat(SERVER.repository).isEqualTo(own && !fix);
	}

	@Test
	void itStaysRequiredWhereSwitchingItOffFails() throws Exception {
		SERVER.organization = true;
		SERVER.refusing = true;

		var result = check(true, organization(false), silent());

		assertThat(repository(result).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(result.fixFailures()).singleElement()
				.asString()
				.startsWith("acme: org_settings.web_commit_signoff_required");
		wm.verify(0, patchRequestedFor(urlPathEqualTo(REPOSITORY)));
	}

	/**
	 * What GitHub has counts then, not the config, which {@code --fix} never
	 * writes.
	 */
	@ParameterizedTest
	@CsvSource({ "false, false", "true, false", "false, true", "true, true" })
	void theOrganizationsSettingsAreUnmanaged(boolean fix, boolean required)
			throws Exception {
		SERVER.organization = required;
		SERVER.repository = true;

		var result = check(
				fix,
				organization(!required, Drifty.OrgGroupName.ORG_WEBHOOKS),
				silent()
		);

		assertThat(repository(result).diffs()).hasSize(required || fix ? 0 : 1);
		assertThat(SERVER.repository).isEqualTo(required || !fix);
		assertThat(SERVER.organization).isEqualTo(required);
	}

	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void anErrorElsewhereInTheOrganizationHidesNothing(boolean fix)
			throws Exception {
		SERVER.organization = true;
		wm.stubFor(
				get(urlPathEqualTo(ORG + "/hooks"))
						.willReturn(aResponse().withStatus(403))
		);

		var result = check(
				fix,
				organization(false, Drifty.OrgGroupName.ORG_WEBHOOKS),
				silent()
		);

		assertThat(result.orgErrorCount()).isEqualTo(1);
		assertThat(repository(result).status())
				.isEqualTo(CheckResult.Status.OK);
		wm.verify(0, patchRequestedFor(anyUrl()));
	}

	/** GitHub shows it to an owner only; its refusal then says it. */
	@Test
	void whatTheTokenCannotSeeIsUnavailable() throws Exception {
		SERVER.organization = true;
		SERVER.hidden = true;
		var unmanaged = organization(false, Drifty.OrgGroupName.ORG_WEBHOOKS);

		assertThat(repository(check(false, unmanaged, silent())).diffs())
				.containsExactly(DRIFT);

		var fixed = check(true, unmanaged, silent().withDescription("new"));
		assertThat(repository(fixed).fixReports())
				.extracting(CheckResult.FixReport::path)
				.containsExactly(
						"repo_settings.description",
						"repo_settings.web_commit_signoff_required"
				);
		assertThat(repository(fixed).fixReports().getLast().message())
				.contains("UNAVAILABLE", "enforced by the organization");
		assertThat(fixed.fixFailures()).isEmpty();
		assertThat(SERVER.description).isEqualTo("new");
	}

	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void aRepositoryDeclaresItItself(boolean required) throws Exception {
		SERVER.organization = required;
		var desired = silent().withWebCommitSignoffRequired(true);

		assertThat(
				repository(check(false, organization(required), desired))
						.diffs()
		).hasSize(required ? 0 : 1);
		assertThat(check(true, organization(required), desired).hasDrift())
				.isFalse();
		assertThat(SERVER.repository).isEqualTo(!required);
	}

	/** Only a false is the organization's to answer. */
	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void aDeclaredTrueIsComparedWhileTheOrganizationsIsPendingOrRefused(
			boolean fix
	) throws Exception {
		SERVER.refusing = fix;

		var result = check(
				fix,
				organization(true),
				silent().withWebCommitSignoffRequired(true)
		);

		if (fix) {
			assertThat(repository(result).fixReports())
					.extracting(CheckResult.FixReport::path)
					.containsExactly(
							"repo_settings.web_commit_signoff_required"
					);
			assertThat(SERVER.repository).isTrue();
		} else {
			assertThat(repository(result).diffs()).containsExactly(
					"repo_settings.web_commit_signoff_required: want=true got=false"
			);
		}
	}

	/** Written down, the true would outlast the organization's. */
	@Test
	void anExportLeavesItToTheOrganizationThatRequiresIt(@TempDir Path dir)
			throws Exception {
		SERVER.organization = true;

		String exported = export(dir);

		assertThat(exported).containsOnlyOnce("webCommitSignoffRequired = true")
				.containsOnlyOnce("Settings equal to the organization's");
		assertThat(exported.indexOf("webCommitSignoffRequired"))
				.isLessThan(exported.indexOf("repositories {"));
		// Only these settings: the server answers 404 to everything else.
		var widget = PklConfigLoader.load(dir.resolve("export.pkl"))
				.organizations()
				.get("acme").repositories.getFirst()
				.withManaged(silent().managed);
		assertThat(widget.webCommitSignoffRequired).isFalse();
		assertThat(repository(check(false, organization(true), widget)).diffs())
				.isEmpty();

		check(true, organization(false), widget);
		assertThat(SERVER.repository).isFalse();
	}

	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void anExportWritesItWhereTheOrganizationIsNotSeenToRequireIt(
			boolean hidden,
			@TempDir Path dir
	) throws Exception {
		SERVER.organization = hidden;
		SERVER.hidden = hidden;
		SERVER.repository = !hidden;

		String exported = export(dir);

		assertThat(exported).containsOnlyOnce("webCommitSignoffRequired = true")
				.doesNotContain("Settings equal to the organization's");
		assertThat(exported.indexOf("webCommitSignoffRequired"))
				.isGreaterThan(exported.indexOf("repositories {"));
	}

	@Test
	void aPersonalAccountsRepositoryIsCompared() throws Exception {
		SERVER.repository = true;

		var result = check(
				false,
				new DriftyConfig(
						Map.of(),
						Map.of("acme", new Drifty.User(List.of(silent())))
				)
		);

		assertThat(repository(result).diffs()).containsExactly(DRIFT);
		wm.verify(0, getRequestedFor(urlPathEqualTo(ORG)));
	}

	// ─── Helpers

	private static String export(Path dir) throws Exception {
		Path out = dir.resolve("export.pkl");
		ExportRunner.run(
				new GitHubClient(
						wm.getRuntimeInfo().getHttpBaseUrl(),
						"test-token"
				),
				List.of("acme"),
				out,
				Path.of("config/drifty.pkl").toAbsolutePath().toString()
		);
		return Files.readString(out);
	}

	private static Drifty.Repository silent() {
		return Desired.repository("widget")
				.withManaged(
						new Drifty.Managed(
								Drifty.ManageMode.ONLY,
								List.of(Drifty.GroupName.REPO_SETTINGS)
						)
				);
	}

	private static Drifty.Organization organization(boolean signoff) {
		return organization(signoff, Drifty.OrgGroupName.ORG_SETTINGS);
	}

	private static Drifty.Organization organization(
			boolean signoff,
			Drifty.OrgGroupName group
	) {
		return Desired.organization()
				.withWebCommitSignoffRequired(signoff)
				.withManaged(
						new Drifty.OrgManaged(
								Drifty.ManageMode.ONLY,
								List.of(group)
						)
				);
	}

	private static CheckResult.Entry repository(CheckResult result) {
		assertThat(result.repos()).hasSize(1);
		assertThat(result.repos().getFirst().error()).isNull();
		return result.repos().getFirst();
	}

	private static CheckResult check(
			boolean fix,
			Drifty.Organization organization,
			Drifty.Repository repository
	) throws Exception {
		return check(
				fix,
				new DriftyConfig(
						Map.of(
								"acme",
								organization
										.withRepositories(List.of(repository))
						),
						Map.of()
				)
		);
	}

	private static CheckResult check(boolean fix, DriftyConfig config)
			throws Exception {
		var client = new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token"
		);
		return GitHubCheck.check(
				config,
				client,
				new OrganizationChecker(
						client,
						fix,
						Map.of(),
						new DriftyState()
				),
				new RepositoryChecker(client, fix)
		);
	}

	/** As GitHub answered on 2026-12-26. */
	private static final class Server
			implements ResponseDefinitionTransformerV2 {

		private static final ObjectMapper MAPPER = new ObjectMapper();
		private static final String SIGNOFF = "web_commit_signoff_required";

		private boolean organization;
		private boolean repository;
		private boolean hidden;
		private boolean refusing;
		private String description = "";

		@Override
		public synchronized ResponseDefinition transform(ServeEvent event) {
			var request = event.getRequest();
			boolean toRepository = request.getUrl().startsWith("/repos/");
			if (request.getMethod().equals(RequestMethod.PATCH)) {
				JsonNode body = json(request.getBodyAsString());
				JsonNode signoff = body.path(SIGNOFF);
				if (toRepository && organization && signoff.isBoolean()
						&& !signoff.booleanValue()) {
					return answer(422, """
							{"message": "Commit signoff is enforced by the \
							organization and cannot be disabled"}
							""");
				}
				if (!toRepository && refusing) {
					return answer(422, "{\"message\": \"No\"}");
				}
				if (toRepository) {
					repository = signoff.asBoolean(repository);
					description = body.path("description").asText(description);
				} else {
					organization = signoff.asBoolean(organization);
				}
			}
			return answer(
					200,
					(toRepository ? repository() : organization()).toString()
			);
		}

		private ObjectNode repository() {
			ObjectNode answer = json(PatchResponse.REPOSITORY);
			answer.put("name", "widget");
			answer.put("description", description);
			answer.put(SIGNOFF, repository || organization);
			return answer;
		}

		private ObjectNode organization() {
			ObjectNode answer = json("""
					{"login": "acme", "default_repository_branch": "main",
					 "has_organization_projects": true,
					 "has_repository_projects": true}
					""");
			if (!hidden) {
				answer.put(SIGNOFF, organization);
				answer.put("default_repository_permission", "read");
			}
			return answer;
		}

		private static ObjectNode json(String text) {
			try {
				return (ObjectNode) MAPPER.readTree(text);
			} catch (JsonProcessingException e) {
				throw new IllegalStateException(e);
			}
		}

		private static ResponseDefinition answer(int status, String body) {
			return new ResponseDefinitionBuilder().withStatus(status)
					.withHeader("Content-Type", "application/json")
					.withBody(body)
					.build();
		}

		@Override
		public boolean applyGlobally() {
			return false;
		}

		@Override
		public String getName() {
			return "organization-signoff";
		}

	}

}
