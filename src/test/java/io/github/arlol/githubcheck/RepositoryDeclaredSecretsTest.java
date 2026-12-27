package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.SecretStore;
import io.github.arlol.githubcheck.drift.ManagedGroups;
import io.github.arlol.githubcheck.drift.SecretValues;
import io.github.arlol.githubcheck.export.PklWriter;
import io.github.arlol.githubcheck.export.RepositoryExporter;
import io.github.arlol.githubcheck.export.SchemaDefaults;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;
import io.github.arlol.githubcheck.testsupport.SecretsServer;

/**
 * The secrets that are compared only when declared, through the checker: their
 * requests, and that nothing drifty did not push is touched. The others are
 * always compared, see {@code DependabotSecretsDriftGroupTest}.
 */
class RepositoryDeclaredSecretsTest {

	private static final SecretsServer GITHUB = new SecretsServer();
	private static final RepoRef WIDGET = new RepoRef("acme", "widget");
	private static final SchemaDefaults DEFAULTS = SchemaDefaults
			.of(Path.of("config/drifty.pkl").toAbsolutePath().toString());
	private static final String VALUE = "hunter2-plaintext";

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(GITHUB))
			.build();

	private final DriftyState state = new DriftyState();

	@BeforeEach
	void setUp() {
		GITHUB.reset();
		wm.stubFor(any(anyUrl()).willReturn(ok()));
		wm.stubFor(get(urlPathEqualTo("/orgs/acme/repos")).willReturn(okJson("""
				[{"name": "widget", "archived": false, "visibility": "public"}]
				""")));
		wm.stubFor(
				get(urlPathEqualTo("/repos/acme/widget"))
						.willReturn(okJson(PatchResponse.REPOSITORY))
		);
	}

	@ParameterizedTest
	@EnumSource(
			mode = EnumSource.Mode.EXCLUDE,
			names = { "ACTIONS", "DEPENDABOT" }
	)
	void undeclaredSecretsSendNothingAndStay(SecretStore store)
			throws Exception {
		GITHUB.has(store.path(), "TOKEN");
		state.recordSecret(
				store,
				WIDGET,
				"TOKEN",
				"2024-01-01T00:00:01Z",
				state.hash(VALUE)
		);

		var entry = check(
				true,
				Desired.repository("widget").withManaged(only(store))
		);

		assertThat(entry.status()).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
	}

	@ParameterizedTest
	@EnumSource(
			mode = EnumSource.Mode.EXCLUDE,
			names = { "ACTIONS", "DEPENDABOT" }
	)
	void anUnmanagedOrArchivedDeclarationSendsNothing(SecretStore store)
			throws Exception {
		var declared = declare(store, List.of("TOKEN"));

		check(
				true,
				declared.withManaged(
						new Drifty.Managed(
								Drifty.ManageMode.ONLY,
								List.of(Drifty.GroupName.TOPICS)
						)
				)
		);
		check(true, declared.withArchived(true));

		assertThat(GITHUB.requests()).isEmpty();
	}

	/** GitHub lists names in upper case, whatever the config writes. */
	@ParameterizedTest
	@EnumSource(
			mode = EnumSource.Mode.EXCLUDE,
			names = { "ACTIONS", "DEPENDABOT" }
	)
	void aMissingSecretIsCreatedAndConverges(SecretStore store)
			throws Exception {
		assertThat(run(false, store, "Token").diffs())
				.containsExactly(group(store) + ".Token: missing");

		var entry = run(true, store, "Token");

		assertThat(reports(entry))
				.containsExactly(group(store) + ".Token: FIXED");
		assertThat(GITHUB.requests()).containsExactly(
				"GET " + store.path(),
				"GET " + store.path(),
				"GET " + store.path() + "/public-key",
				"PUT " + store.path() + "/Token",
				"GET " + store.path() + "/Token"
		);
		// Sealed with the store's own key, and without the value.
		wm.verify(
				1,
				putRequestedFor(
						urlPathEqualTo(
								"/repos/acme/widget/" + store.path()
										+ "/secrets/Token"
						)
				).withRequestBody(
						matchingJsonPath(
								"$[?(@.key_id == '" + store.path() + "-key')]"
						)
				)
		);
		assertThat(wm.getAllServeEvents()).noneMatch(
				event -> event.getRequest().getBodyAsString().contains(VALUE)
		);
		assertThat(state.secretRecord(store, WIDGET, "TOKEN").valueHash())
				.isEqualTo(state.hash(VALUE));
		assertThat(run(false, store, "Token").diffs()).isEmpty();
	}

	@ParameterizedTest
	@EnumSource(
			mode = EnumSource.Mode.EXCLUDE,
			names = { "ACTIONS", "DEPENDABOT" }
	)
	void aSecretSomebodyElseWroteIsOverwrittenAndConverges(SecretStore store)
			throws Exception {
		run(true, store, "TOKEN");
		GITHUB.has(store.path(), "TOKEN");

		assertThat(run(false, store, "TOKEN").diffs()).singleElement()
				.asString()
				.startsWith(
						group(store)
								+ ".TOKEN: changed outside drifty (recorded"
				);
		assertThat(reports(run(true, store, "TOKEN")))
				.containsExactly(group(store) + ".TOKEN: FIXED");
		assertThat(run(false, store, "TOKEN").diffs()).isEmpty();
	}

	/** An empty declaration is the whole list too. */
	@ParameterizedTest
	@EnumSource(
			mode = EnumSource.Mode.EXCLUDE,
			names = { "ACTIONS", "DEPENDABOT" }
	)
	void onlyWhatDriftyPushedAndNobodyChangedIsDeleted(SecretStore store)
			throws Exception {
		run(true, store, "MINE", "CHANGED");
		GITHUB.has(store.path(), "CHANGED");
		GITHUB.has(store.path(), "THEIRS");

		assertThat(reports(run(true, store))).containsExactlyInAnyOrder(
				group(store) + ".MINE: FIXED",
				group(
						store
				) + ".CHANGED: LEFT ALONE (drifty does not delete a secret changed since it pushed it)",
				group(
						store
				) + ".THEIRS: LEFT ALONE (drifty does not delete secrets it did not create)"
		);

		assertThat(GITHUB.secrets()).containsExactly(
				store.path() + "/CHANGED",
				store.path() + "/THEIRS"
		);
		assertThat(state.secretRecord(store, WIDGET, "MINE")).isNull();
	}

	/** Read as "none", every declared secret would be pushed over. */
	@ParameterizedTest
	@EnumSource(
			mode = EnumSource.Mode.EXCLUDE,
			names = { "ACTIONS", "DEPENDABOT" }
	)
	void aTokenThatMayNotListThemCostsThemAlone(SecretStore store)
			throws Exception {
		GITHUB.has(store.path(), "TOKEN");
		GITHUB.answerListWith(403);

		RefusedRead.staysOnItsSetting(
				wm,
				groupName(store),
				declare(store, List.of("TOKEN")),
				group(store) + ": want=[TOKEN]",
				" secrets on widget",
				"Not for this token"
		);
		assertThat(GITHUB.requests()).containsOnly("GET " + store.path());
	}

	@ParameterizedTest
	@EnumSource(
			mode = EnumSource.Mode.EXCLUDE,
			names = { "ACTIONS", "DEPENDABOT" }
	)
	void aRefusedPushIsFailedWithGitHubsReasonAndNotRecorded(SecretStore store)
			throws Exception {
		GITHUB.answerPutWith(403);

		assertThat(reports(run(true, store, "TOKEN"))).singleElement()
				.asString()
				.startsWith(group(store) + ".TOKEN: FAILED (HTTP 403 PUT ")
				.contains("GitHub refuses this one")
				.doesNotContain(VALUE);
		assertThat(state.secretRecord(store, WIDGET, "TOKEN")).isNull();
	}

	@ParameterizedTest
	@EnumSource(
			mode = EnumSource.Mode.EXCLUDE,
			names = { "ACTIONS", "DEPENDABOT" }
	)
	void aFailedReadOfThePublicKeyIsFailedWithGitHubsReason(SecretStore store)
			throws Exception {
		GITHUB.answerPublicKeyWith(403);

		assertThat(reports(run(true, store, "TOKEN"))).singleElement()
				.asString()
				.startsWith(group(store) + ".TOKEN: FAILED (HTTP 403 GET ")
				.contains("No key for this token");
	}

	/** Excluded as well, the file would never compare them once declared. */
	@ParameterizedTest
	@EnumSource(
			mode = EnumSource.Mode.EXCLUDE,
			names = { "ACTIONS", "DEPENDABOT" }
	)
	void anExportNotesSecretsItMayNotListAndLeavesThemManaged(SecretStore store)
			throws Exception {
		GITHUB.answerListWith(403);
		var failures = FetchFailures.collecting();

		var read = new RepositoryStateReader(client(), failures).fetchState(
				WIDGET,
				ManagedGroups.of(only(store)),
				false,
				Set.of(),
				false,
				OptInReads.ALL
		);

		assertThat(
				PklWriter.write(
						RepositoryExporter
								.entry(read, failures.failures(), DEFAULTS)
				)
		).contains("// " + group(store) + ": HTTP 403 for ")
				.doesNotContain("managed {");
	}

	private static String group(SecretStore store) {
		return store.path() + "_secrets";
	}

	private static Drifty.Repository declare(
			SecretStore store,
			List<String> names
	) {
		var repository = Desired.repository("widget").withManaged(only(store));
		return switch (store) {
		case ACTIONS, DEPENDABOT -> repository.withDependabotSecrets(names);
		case CODESPACES -> repository.withCodespacesSecrets(names);
		case AGENTS -> repository.withAgentsSecrets(names);
		};
	}

	private static Drifty.Managed only(SecretStore store) {
		return new Drifty.Managed(
				Drifty.ManageMode.ONLY,
				List.of(groupName(store))
		);
	}

	private static Drifty.GroupName groupName(SecretStore store) {
		return switch (store) {
		case ACTIONS, DEPENDABOT -> Drifty.GroupName.DEPENDABOT_SECRETS;
		case CODESPACES -> Drifty.GroupName.CODESPACES_SECRETS;
		case AGENTS -> Drifty.GroupName.AGENTS_SECRETS;
		};
	}

	private static List<String> reports(CheckResult.Entry entry) {
		return entry.fixReports()
				.stream()
				.map(CheckResult.FixReport::message)
				.toList();
	}

	/** One run over this store alone. */
	private CheckResult.Entry run(
			boolean fix,
			SecretStore store,
			String... names
	) throws Exception {
		CheckResult.Entry entry = check(fix, declare(store, List.of(names)));
		assertThat(entry.error()).isNull();
		return entry;
	}

	private static GitHubClient client() {
		return new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token"
		);
	}

	private CheckResult.Entry check(boolean fix, Drifty.Repository desired)
			throws Exception {
		var client = client();
		var values = new LinkedHashMap<String, String>();
		for (String store : List.of("codespaces", "agents")) {
			for (String name : List.of("Token", "TOKEN", "MINE", "CHANGED")) {
				values.put(store + "/widget-" + name, VALUE);
			}
		}
		List<CheckResult.Entry> entries = new RepositoryChecker(
				client,
				fix,
				new SecretValues(Map.copyOf(values), Set.of()),
				state
		).check(
				"acme",
				client.listOrgRepos("acme").orElseThrow(),
				List.of(desired)
		);
		assertThat(entries).hasSize(1);
		return entries.getFirst();
	}

}
