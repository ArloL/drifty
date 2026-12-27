package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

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
import io.github.arlol.githubcheck.testsupport.OrgSecretsServer;

/**
 * An organization's secrets that are compared only when declared, through the
 * checker. How a secret is compared is {@code OrgSecretsDriftGroupTest}'s
 * subject.
 */
class OrgDeclaredSecretsTest {

	private static final OrgSecretsServer GITHUB = new OrgSecretsServer();
	private static final SchemaDefaults DEFAULTS = SchemaDefaults
			.of(Path.of("config/drifty.pkl").toAbsolutePath().toString());
	private static final String VALUE = "hunter2-plaintext";
	private static final String PRIVATE = "{\"visibility\": \"private\"}";

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(GITHUB))
			.build();

	private final DriftyState state = new DriftyState();

	@BeforeEach
	void setUp() {
		GITHUB.reset();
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

	/** Not even one drifty pushed. */
	@ParameterizedTest
	@EnumSource(mode = EnumSource.Mode.EXCLUDE, names = "ACTIONS")
	void undeclaredSecretsSendNothingAndStay(SecretStore store) {
		has(store, "TOKEN");
		recordTheFirstPush(store, "TOKEN");
		GITHUB.fail("GET " + path(store), 404);

		assertThat(run(true, store, null).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
	}

	/** GitHub lists names in upper case, whatever the config writes. */
	@ParameterizedTest
	@EnumSource(mode = EnumSource.Mode.EXCLUDE, names = "ACTIONS")
	void aMissingSecretIsCreatedAndConverges(SecretStore store) {
		var wanted = Map.of(
				"token",
				Desired.orgSecret()
						.withVisibility(Drifty.SecretVisibility.SELECTED)
						.withSelectedRepositories(List.of("gadget"))
		);
		assertThat(run(false, store, wanted).diffs())
				.containsExactly(group(store) + ".token: missing");

		assertThat(messages(run(true, store, wanted)))
				.containsExactly(group(store) + ".token: FIXED");

		assertThat(GITHUB.writes())
				.containsExactly("PUT " + path(store) + "/token");
		var written = GITHUB.entry(path(store) + "/TOKEN");
		// Sealed with this store's own key: another's is of no use there.
		assertThat(written.path("key_id").asText())
				.isEqualTo(store.path() + "-key");
		assertThat(written.path("visibility").asText()).isEqualTo("selected");
		assertThat(written.path("selected_repository_ids").toString())
				.isEqualTo("[2]");
		assertThat(written.toString()).doesNotContain(VALUE);
		assertThat(run(false, store, wanted).diffs()).isEmpty();
	}

	/** The PUT takes a visibility only with a value, so both go out. */
	@ParameterizedTest
	@EnumSource(mode = EnumSource.Mode.EXCLUDE, names = "ACTIONS")
	void aChangedVisibilityIsWrittenWithTheValue(SecretStore store) {
		has(store, "TOKEN");
		recordTheFirstPush(store, "TOKEN");
		var wanted = Map.of(
				"TOKEN",
				Desired.orgSecret().withVisibility(Drifty.SecretVisibility.ALL)
		);

		assertThat(messages(run(true, store, wanted)))
				.containsExactly(group(store) + ".TOKEN.visibility: FIXED");
		assertThat(run(false, store, wanted).diffs()).isEmpty();
	}

	@ParameterizedTest
	@EnumSource(mode = EnumSource.Mode.EXCLUDE, names = "ACTIONS")
	void onlyWhatDriftyPushedIsDeleted(SecretStore store) {
		has(store, "PUSHED");
		has(store, "SOMEBODYS");
		recordTheFirstPush(store, "PUSHED");

		assertThat(
				messages(run(true, store, Map.of()))
		).containsExactlyInAnyOrder(
				group(store) + ".PUSHED: FIXED",
				group(
						store
				) + ".SOMEBODYS: LEFT ALONE (drifty does not delete secrets it did not create)"
		);
		assertThat(GITHUB.names()).containsExactly(path(store) + "/SOMEBODYS");
		assertThat(state.orgSecretRecord(store, "acme", "PUSHED")).isNull();
	}

	/** Each store has a value key of its own. */
	@ParameterizedTest
	@EnumSource(mode = EnumSource.Mode.EXCLUDE, names = "ACTIONS")
	void theValueOfAnActionsSecretIsNotUsed(SecretStore store) {
		var entry = check(
				true,
				store,
				Map.of("TOKEN", Desired.orgSecret()),
				Map.of("org-acme-TOKEN", VALUE)
		);

		assertThat(messages(entry)).containsExactly(
				group(store) + ".TOKEN: FAILED (no value for " + store.path()
						+ "/org-acme-TOKEN in DRIFTY_GITHUB_SECRETS)"
		);
		assertThat(GITHUB.writes()).isEmpty();
	}

	/** The plan or the token may be in the way; the rest is checked. */
	@ParameterizedTest
	@EnumSource(mode = EnumSource.Mode.EXCLUDE, names = "ACTIONS")
	void aRefusedReadIsReportedOnTheGroupAlone(SecretStore store) {
		var wanted = Map.of("TOKEN", Desired.orgSecret());
		for (int status : List.of(403, 404)) {
			GITHUB.fail("GET " + path(store), status);

			assertThat(run(false, store, wanted).diffs()).containsExactly(
					group(store) + ": want=[TOKEN] unavailable: HTTP " + status
							+ " GET /" + path(store) + " on acme: Not for you"
			);
			var fixed = run(true, store, wanted);
			assertThat(messages(fixed)).singleElement()
					.asString()
					.startsWith(group(store) + ": UNAVAILABLE (HTTP " + status);
		}
		assertThat(GITHUB.writes()).isEmpty();
	}

	@ParameterizedTest
	@EnumSource(mode = EnumSource.Mode.EXCLUDE, names = "ACTIONS")
	void aRefusedListOfRepositoriesIsReportedTheSameWay(SecretStore store) {
		GITHUB.has(
				path(store) + "/TOKEN",
				"{\"visibility\": \"selected\", \"selected_repository_ids\": [1]}"
		);
		String list = path(store) + "/TOKEN/repositories";
		GITHUB.fail("GET " + list, 403);

		assertThat(
				run(false, store, Map.of("TOKEN", Desired.orgSecret())).diffs()
		).containsExactly(
				group(store) + ": want=[TOKEN] unavailable: HTTP 403 GET /"
						+ list + " on acme: Not for you"
		);
	}

	/** GitHub having trouble says nothing about the setting. */
	@ParameterizedTest
	@EnumSource(mode = EnumSource.Mode.EXCLUDE, names = "ACTIONS")
	void aFailedReadEndsTheCheck(SecretStore store) {
		GITHUB.fail("GET " + path(store), 418);

		var entry = check(
				false,
				store,
				Map.of("TOKEN", Desired.orgSecret()),
				Map.of()
		);

		assertThat(entry.status()).isEqualTo(CheckResult.Status.ERROR);
	}

	@ParameterizedTest
	@EnumSource(mode = EnumSource.Mode.EXCLUDE, names = "ACTIONS")
	void aRefusedWriteIsAFailureAndIsNotRecorded(SecretStore store) {
		GITHUB.fail("PUT " + path(store) + "/TOKEN", 422);

		assertThat(
				messages(run(true, store, Map.of("TOKEN", Desired.orgSecret())))
		).singleElement()
				.asString()
				.startsWith(group(store) + ".TOKEN: FAILED (HTTP 422")
				.doesNotContain(VALUE);
		assertThat(state.orgSecretRecord(store, "acme", "TOKEN")).isNull();
	}

	@ParameterizedTest
	@EnumSource(mode = EnumSource.Mode.EXCLUDE, names = "ACTIONS")
	void anExportNamesThemAndNotesARefusal(SecretStore store) {
		GITHUB.has(
				path(store) + "/TOKEN",
				"{\"visibility\": \"selected\", \"selected_repository_ids\": [1]}"
		);

		assertThat(export(store)).contains(field(store) + " {")
				.contains("[\"TOKEN\"] {")
				.contains("visibility = \"selected\"")
				.contains("\"widget\"")
				.contains("// secret values are never returned by GitHub")
				.doesNotContain("\"" + group(store) + "\"");

		GITHUB.fail("GET " + path(store), 404);

		assertThat(export(store)).doesNotContain(field(store))
				.contains("// " + group(store) + ": HTTP 404 GET")
				.doesNotContain("\"" + group(store) + "\"");
	}

	private static String export(SecretStore store) {
		var failures = FetchFailures.collecting();
		var read = new OrganizationStateReader(client(), failures)
				.fetchState("acme", ManagedGroups.of(only(store)));
		return PklWriter.write(
				new PklNode.Obj(
						List.of(
								AccountExporter.organization(
										read,
										failures.failures(),
										List.of(),
										DEFAULTS
								)
						)
				)
		);
	}

	private static void has(SecretStore store, String name) {
		GITHUB.has(path(store) + "/" + name, PRIVATE);
	}

	/** As if drifty had written what {@link #setUp} left the server with. */
	private void recordTheFirstPush(SecretStore store, String name) {
		state.recordOrgSecret(
				store,
				"acme",
				name,
				"2024-01-01T00:00:01Z",
				state.hash(VALUE)
		);
	}

	private CheckResult.Entry run(
			boolean fix,
			SecretStore store,
			@Nullable Map<String, Drifty.OrgSecret> secrets
	) {
		var values = new HashMap<String, String>();
		if (secrets != null) {
			secrets.keySet()
					.forEach(
							name -> values.put(
									SecretValues.orgKey(store, "acme", name),
									VALUE
							)
					);
		}
		var entry = check(fix, store, secrets, values);
		assertThat(entry.error()).isNull();
		assertThat(entry.toString()).doesNotContain(VALUE);
		return entry;
	}

	private CheckResult.Entry check(
			boolean fix,
			SecretStore store,
			@Nullable Map<String, Drifty.OrgSecret> secrets,
			Map<String, String> values
	) {
		return new OrganizationChecker(client(), fix, values, state).check(
				"acme",
				declare(store, secrets).withManaged(only(store)),
				client().listOrgRepos("acme").orElseThrow()
		);
	}

	private static Drifty.Organization declare(
			SecretStore store,
			@Nullable Map<String, Drifty.OrgSecret> secrets
	) {
		var organization = Desired.organization();
		return switch (store) {
		case ACTIONS -> organization.withActionsSecrets(secrets);
		case DEPENDABOT -> organization.withDependabotSecrets(secrets);
		case CODESPACES -> organization.withCodespacesSecrets(secrets);
		case AGENTS -> organization.withAgentsSecrets(secrets);
		};
	}

	private static Drifty.OrgManaged only(SecretStore store) {
		return new Drifty.OrgManaged(
				Drifty.ManageMode.ONLY,
				List.of(switch (store) {
				case ACTIONS -> Drifty.OrgGroupName.ORG_ACTION_SECRETS;
				case DEPENDABOT -> Drifty.OrgGroupName.ORG_DEPENDABOT_SECRETS;
				case CODESPACES -> Drifty.OrgGroupName.ORG_CODESPACES_SECRETS;
				case AGENTS -> Drifty.OrgGroupName.ORG_AGENTS_SECRETS;
				})
		);
	}

	private static GitHubClient client() {
		return new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token"
		);
	}

	private static String path(SecretStore store) {
		return store.path() + "/secrets";
	}

	private static String field(SecretStore store) {
		return store.path() + "Secrets";
	}

	private static String group(SecretStore store) {
		return "org_" + store.path() + "_secrets";
	}

	private static List<String> messages(CheckResult.Entry entry) {
		return entry.fixReports()
				.stream()
				.map(CheckResult.FixReport::message)
				.toList();
	}

}
