package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.http.RequestMethod;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.SecretStore;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;

/**
 * {@code unknownSecrets} through the whole of a run but its command line. What
 * matters most: no request may take away a secret nobody has the value of.
 */
@ExtendWith(LoopbackWireMock.class)
class UnknownSecretsTest {

	private static final Path SCHEMA = Path.of("config/drifty.pkl")
			.toAbsolutePath();
	private static final RepoRef WIDGET = new RepoRef("acme", "widget");
	private static final String LEFT_ALONE = ": LEFT ALONE (needs the secret's value, which is unknown: once you have it, delete \"%s\" from unknownSecrets and set it in DRIFTY_GITHUB_SECRETS)";
	private static final String CANNOT_CREATE = ": FAILED (cannot create it, its value is unknown: once you have it, delete \"%s\" from unknownSecrets and set it in DRIFTY_GITHUB_SECRETS)";

	/** Every kind of place that can have a secret, by its key. */
	private static final Map<String, String> PLACES = new TreeMap<>(
			Map.ofEntries(
					Map.entry("widget-A", "action_secrets.A"),
					Map.entry("dependabot/widget-A", "dependabot_secrets.A"),
					Map.entry("codespaces/widget-A", "codespaces_secrets.A"),
					Map.entry("agents/widget-A", "agents_secrets.A"),
					Map.entry(
							"widget-prod-A",
							"environment_secrets.prod.secrets.A"
					),
					Map.entry("widget-webhook-ci", "webhooks.ci"),
					Map.entry("org-acme-A", "org_action_secrets.A"),
					Map.entry(
							"dependabot/org-acme-A",
							"org_dependabot_secrets.A"
					),
					Map.entry(
							"codespaces/org-acme-A",
							"org_codespaces_secrets.A"
					),
					Map.entry("agents/org-acme-A", "org_agents_secrets.A"),
					Map.entry(
							"registries/acme/npm",
							"org_private_registries.npm"
					),
					Map.entry("org-acme-webhook-ci", "org_webhooks.ci")
			)
	);

	private static final String HOOK = """
			{"id": 7, "name": "web", "active": true, "events": ["push"],
			 "config": {"url": "https://ci.example.com/hook", "content_type": "json",
			  "insecure_ssl": "0", "secret": "********"},
			 "updated_at": "2024-01-03T00:00:00Z"}
			""";
	private static final String REGISTRY = """
			{"name": "NPM_REGISTRY_SECRET", "registry_type": "npm_registry",
			 "auth_type": "token", "url": "https://npm.example.com",
			 "username": "ci", "replaces_base": false, "visibility": "private",
			 "updated_at": "2024-01-02T00:00:00Z"}
			""";
	private static final String WIDGET_HOOKS = "/repos/acme/widget/hooks";
	private static final String ORG_HOOKS = "/orgs/acme/hooks";

	@TempDir
	Path dir;

	private GitHubClient client;
	private DriftyState state = new DriftyState();

	@BeforeEach
	void setUp(WireMockRuntimeInfo wm) {
		client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		stubFor(any(anyUrl()).willReturn(ok()));
		answer("/orgs/acme", "{\"login\": \"acme\"}");
		answer("/orgs/acme/repos", """
				[{"id": 1, "name": "widget", "archived": false,
				  "visibility": "public"}]
				""");
		answer("/repos/acme/widget", PatchResponse.REPOSITORY);
		answer("/repos/acme/widget/environments", """
				{"environments": [{"name": "prod"}]}
				""");
		for (String secrets : List.of(
				"/repos/acme/widget/actions/secrets",
				"/repos/acme/widget/dependabot/secrets",
				"/repos/acme/widget/codespaces/secrets",
				"/repos/acme/widget/agents/secrets",
				"/repos/acme/widget/environments/prod/secrets",
				"/orgs/acme/actions/secrets",
				"/orgs/acme/dependabot/secrets",
				"/orgs/acme/codespaces/secrets",
				"/orgs/acme/agents/secrets"
		)) {
			answer(secrets, """
					{"secrets": [{"name": "A", "visibility": "private",
					 "updated_at": "2024-01-02T00:00:00Z"}]}
					""");
		}
		answer(WIDGET_HOOKS, "[" + HOOK + "]");
		answer(ORG_HOOKS, "[" + HOOK + "]");
		registry(REGISTRY);
	}

	private static void answer(String path, String json) {
		stubFor(get(urlPathEqualTo(path)).willReturn(okJson(json)));
	}

	private static void registry(String json) {
		answer(
				"/orgs/acme/private-registries",
				"{\"configurations\": [" + json + "]}"
		);
		answer("/orgs/acme/private-registries/NPM_REGISTRY_SECRET", json);
	}

	private static void nothingIsOnGitHub() {
		for (String secrets : List.of(
				"/repos/acme/widget/actions/secrets",
				"/repos/acme/widget/dependabot/secrets",
				"/repos/acme/widget/codespaces/secrets",
				"/repos/acme/widget/agents/secrets",
				"/repos/acme/widget/environments/prod/secrets",
				"/orgs/acme/actions/secrets",
				"/orgs/acme/dependabot/secrets",
				"/orgs/acme/codespaces/secrets",
				"/orgs/acme/agents/secrets"
		)) {
			answer(secrets, "{\"secrets\": []}");
		}
		answer(WIDGET_HOOKS, "[]");
		answer(ORG_HOOKS, "[]");
		answer("/orgs/acme/private-registries", "{\"configurations\": []}");
	}

	/** Twelve secrets, one of each kind. */
	private static String declarations() {
		return """
				organizations {
				  ["acme"] {
				    managed {
				      mode = "only"
				      groups {
				        "org_action_secrets"
				        "org_dependabot_secrets"
				        "org_codespaces_secrets"
				        "org_agents_secrets"
				        "org_private_registries"
				        "org_webhooks"
				      }
				    }
				    actionsSecrets { ["A"] {} }
				    dependabotSecrets { ["A"] {} }
				    codespacesSecrets { ["A"] {} }
				    agentsSecrets { ["A"] {} }
				    privateRegistries {
				      ["npm"] = new PrivateRegistry {
				        type = "npm_registry"
				        url = "https://npm.example.com"
				        username = "ci"
				      }
				    }
				    webhooks { ["ci"] = hook }
				    repositories {
				      new {
				        name = "widget"
				        managed {
				          mode = "only"
				          groups {
				            "action_secrets"
				            "dependabot_secrets"
				            "codespaces_secrets"
				            "agents_secrets"
				            "environment_secrets"
				            "webhooks"
				          }
				        }
				        actionsSecrets { "A" }
				        dependabotSecrets { "A" }
				        codespacesSecrets { "A" }
				        agentsSecrets { "A" }
				        environments { ["prod"] { secrets { "A" } } }
				        webhooks { ["ci"] = hook }
				      }
				    }
				  }
				}

				local hook = new Webhook {
				  url = "https://ci.example.com/hook"
				  contentType = "json"
				  secret = true
				}
				""";
	}

	private DriftyConfig config(String declarations, String... unknown)
			throws Exception {
		return load(
				"amends \"" + SCHEMA.toUri() + "\"\nunknownSecrets {\n"
						+ Stream.of(unknown)
								.map(key -> "  \"" + key + "\"\n")
								.reduce("", String::concat)
						+ "}\n" + declarations
		);
	}

	private DriftyConfig load(String text) throws Exception {
		return PklConfigLoader
				.load(Files.writeString(dir.resolve("config.pkl"), text));
	}

	private DriftyConfig allUnknown(String declarations) throws Exception {
		return config(declarations, PLACES.keySet().toArray(String[]::new));
	}

	private CheckResult run(boolean fix, DriftyConfig config, String... values)
			throws Exception {
		var secrets = new HashMap<String, String>();
		for (String key : values) {
			secrets.put(key, "hunter2-plaintext");
		}
		assertThat(GitHubCheck.unknownSecretErrors(config, secrets)).isEmpty();
		WireMock.resetAllRequests();
		return GitHubCheck.check(
				config,
				client,
				GitHubCheck.organizationChecker(
						config,
						client,
						fix,
						secrets,
						state
				),
				GitHubCheck
						.repositoryChecker(config, client, fix, secrets, state)
		);
	}

	private static List<CheckResult.Entry> entries(CheckResult result) {
		return Stream.concat(result.orgs().stream(), result.repos().stream())
				.toList();
	}

	private static List<String> unknown(CheckResult result) {
		return entries(result).stream()
				.flatMap(entry -> entry.unknownSecrets().stream())
				.toList();
	}

	private static List<String> diffs(CheckResult result) {
		return entries(result).stream()
				.flatMap(entry -> entry.diffs().stream())
				.toList();
	}

	private static List<String> reports(CheckResult result) {
		return entries(result).stream()
				.flatMap(entry -> entry.fixReports().stream())
				.map(CheckResult.FixReport::message)
				.toList();
	}

	private static List<String> preview(CheckResult result) {
		return entries(result).stream()
				.flatMap(entry -> entry.fixPreview().stream())
				.toList();
	}

	/** Every request but a read, GraphQL's included. */
	private static List<String> writes() {
		return WireMock.getAllServeEvents()
				.stream()
				.map(event -> event.getRequest())
				.filter(
						request -> !RequestMethod.GET
								.equals(request.getMethod())
				)
				.map(request -> request.getMethod() + " " + request.getUrl())
				.filter(line -> !line.equals("POST /graphql"))
				.toList();
	}

	// ─── Every place ──────────────────────────────────────────────────────

	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void aListedSecretIsNoDriftAndNothingIsSentForIt(boolean fix)
			throws Exception {
		var config = allUnknown(declarations());

		assertThat(GitHubCheck.collectMissingSecrets(config, Map.of()))
				.isEmpty();
		CheckResult result = run(fix, config);

		assertThat(diffs(result)).isEmpty();
		assertThat(result.hasDrift()).isFalse();
		assertThat(writes()).isEmpty();
		assertThat(unknown(result)).containsExactlyInAnyOrderElementsOf(
				PLACES.keySet()
						.stream()
						.map(
								key -> key + " (last changed "
										+ (key.contains("webhook")
												? "2024-01-03"
												: "2024-01-02")
										+ ")"
						)
						.toList()
		);
		assertThat(result.unknownSecretCount()).isEqualTo(12);
	}

	@Test
	void aMissingListedSecretFailsAndTheRunGoesOn() throws Exception {
		nothingIsOnGitHub();
		var config = allUnknown(declarations());

		CheckResult check = run(false, config);
		assertThat(diffs(check)).containsExactlyInAnyOrderElementsOf(
				PLACES.values()
						.stream()
						.map(
								path -> path
										+ ": missing, and its value is unknown"
						)
						.toList()
		);
		assertThat(preview(check)).isEmpty();
		assertThat(unknown(check)).isEmpty();

		CheckResult fix = run(true, config);
		assertThat(reports(fix)).containsExactlyInAnyOrderElementsOf(
				PLACES.entrySet()
						.stream()
						.map(
								place -> place.getValue() + CANNOT_CREATE
										.formatted(place.getKey())
						)
						.toList()
		);
		assertThat(fix.fixFailures()).hasSize(12);
		assertThat(writes()).isEmpty();
	}

	/** Without a value only what is listed gets past the preflight. */
	@Test
	void eachPlaceStillNeedsAValueWhereItIsNotListed() throws Exception {
		for (String key : PLACES.keySet()) {
			var others = new ArrayList<>(PLACES.keySet());
			others.remove(key);
			var config = config(declarations(), others.toArray(String[]::new));

			assertThat(GitHubCheck.collectMissingSecrets(config, Map.of()))
					.containsExactly(key);
			assertThat(diffs(run(false, config))).singleElement()
					.asString()
					.contains("exists but has no recorded baseline");
		}
	}

	@Test
	void aRecordOfAListedSecretIsNeitherUsedNorChanged() throws Exception {
		for (SecretStore store : SecretStore.values()) {
			state.recordSecret(store, WIDGET, "A", "other", "hash");
			state.recordOrgSecret(store, "acme", "A", "other", "hash");
		}
		state.recordEnvironmentSecret(WIDGET, "prod", "A", "other", "hash");
		state.recordWebhookSecret(WIDGET, "ci", "other", "hash");
		state.recordOrgWebhookSecret("acme", "ci", "other", "hash");
		// Of another address, which would be a warning otherwise.
		state.recordPrivateRegistry(
				"acme",
				"NPM_REGISTRY_SECRET",
				"other",
				"hash",
				"elsewhere"
		);

		CheckResult result = run(true, allUnknown(declarations()));

		assertThat(reports(result)).isEmpty();
		assertThat(result.hasDrift()).isFalse();
		assertThat(writes()).isEmpty();
		for (SecretStore store : SecretStore.values()) {
			assertThat(state.secretRecord(store, WIDGET, "A").updatedAt())
					.isEqualTo("other");
			assertThat(state.orgSecretRecord(store, "acme", "A").updatedAt())
					.isEqualTo("other");
		}
		assertThat(
				state.environmentSecretRecord(WIDGET, "prod", "A").updatedAt()
		).isEqualTo("other");
		assertThat(state.webhookSecretRecord(WIDGET, "ci").updatedAt())
				.isEqualTo("other");
		assertThat(state.orgWebhookSecretRecord("acme", "ci").updatedAt())
				.isEqualTo("other");
		assertThat(
				state.privateRegistryRecord("acme", "NPM_REGISTRY_SECRET")
						.updatedAt()
		).isEqualTo("other");
	}

	// ─── Webhooks ─────────────────────────────────────────────────────────

	/**
	 * A PATCH of a hook replaces its whole config, so without the value it
	 * would clear the secret.
	 */
	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			contentType = "form"            | content_type
			insecureSsl = true              | insecure_ssl
			active = false                  | active
			events { "release" }            | events
			events { "push"; "release" }    | events
			""")
	void aListedHookThatDiffersGetsNoRequest(String wanted, String field)
			throws Exception {
		String changed = declarations()
				.replace("  secret = true", "  secret = true\n  " + wanted)
				.replace(
						wanted.startsWith("contentType")
								? "  contentType = \"json\"\n"
								: "\0",
						""
				);
		var config = allUnknown(changed);

		CheckResult check = run(false, config);
		assertThat(diffs(check)).hasSize(2)
				.anyMatch(diff -> diff.startsWith("webhooks.ci." + field))
				.anyMatch(diff -> diff.startsWith("org_webhooks.ci." + field));
		assertThat(preview(check)).isEmpty();
		assertThat(unknown(check)).hasSize(12);

		CheckResult fix = run(true, config);
		assertThat(reports(fix)).containsExactlyInAnyOrder(
				"webhooks.ci." + field
						+ LEFT_ALONE.formatted("widget-webhook-ci"),
				"org_webhooks.ci." + field
						+ LEFT_ALONE.formatted("org-acme-webhook-ci")
		);
		assertThat(fix.fixFailures()).isEmpty();
		assertThat(fix.hasDrift()).isTrue();
		assertThat(writes()).isEmpty();
	}

	@Test
	void aListedHookWithoutASecretGetsNoRequestEither() throws Exception {
		String without = "[" + HOOK.replace(", \"secret\": \"********\"", "")
				.replace("\"active\": true", "\"active\": false") + "]";
		answer(WIDGET_HOOKS, without);
		answer(ORG_HOOKS, without);
		var config = allUnknown(declarations());

		assertThat(diffs(run(false, config))).containsExactlyInAnyOrder(
				"webhooks.ci.secret: missing, and its value is unknown",
				"webhooks.ci.active: want=true got=false",
				"org_webhooks.ci.secret: missing, and its value is unknown",
				"org_webhooks.ci.active: want=true got=false"
		);
		CheckResult fix = run(true, config);

		assertThat(reports(fix)).containsExactlyInAnyOrder(
				"webhooks.ci.secret"
						+ CANNOT_CREATE.formatted("widget-webhook-ci"),
				"webhooks.ci.active"
						+ LEFT_ALONE.formatted("widget-webhook-ci"),
				"org_webhooks.ci.secret"
						+ CANNOT_CREATE.formatted("org-acme-webhook-ci"),
				"org_webhooks.ci.active"
						+ LEFT_ALONE.formatted("org-acme-webhook-ci")
		);
		assertThat(unknown(fix)).hasSize(10);
		assertThat(writes()).isEmpty();
	}

	/**
	 * With another url, in the config or on GitHub, the hook with the secret
	 * looks like one nobody declared.
	 */
	@Test
	void aHookThatMayBeTheListedOneUnderAnotherUrlIsNotDeleted()
			throws Exception {
		String hooks = "[" + HOOK.replace("/hook", "/moved") + ","
				+ HOOK.replace("/hook", "/open")
						.replace("\"id\": 7", "\"id\": 8")
						.replace(", \"secret\": \"********\"", "")
				+ "]";
		answer(WIDGET_HOOKS, hooks);
		answer(ORG_HOOKS, hooks);
		var config = allUnknown(declarations());

		assertThat(diffs(run(false, config))).contains(
				"webhooks.https://ci.example.com/moved: extra (should not exist), left alone by --fix (it may be ci with another url, whose secret nobody has the value of): a webhook for push; content type json; with a secret, which GitHub does not show",
				"webhooks.https://ci.example.com/open: extra (should not exist): a webhook for push; content type json"
		);
		CheckResult fix = run(true, config);

		assertThat(reports(fix)).contains(
				"webhooks.https://ci.example.com/moved: LEFT ALONE (it may be ci with another url, whose secret nobody has the value of)",
				"org_webhooks.https://ci.example.com/moved: LEFT ALONE (it may be ci with another url, whose secret nobody has the value of)"
		);
		assertThat(writes()).containsExactlyInAnyOrder(
				"DELETE " + WIDGET_HOOKS + "/8",
				"DELETE " + ORG_HOOKS + "/8"
		);
	}

	/** Somebody may have moved the listed one by hand and made another. */
	@Test
	void theUndeclaredHookStaysWhileTheListedOneHasNoSecret() throws Exception {
		String hooks = "["
				+ HOOK.replace("\"id\": 7", "\"id\": 8")
						.replace(", \"secret\": \"********\"", "")
				+ "," + HOOK.replace("/hook", "/moved") + "]";
		answer(WIDGET_HOOKS, hooks);
		answer(ORG_HOOKS, hooks);
		var config = allUnknown(declarations());

		assertThat(diffs(run(false, config))).contains(
				"webhooks.https://ci.example.com/moved: extra (should not exist), left alone by --fix (it may be ci with another url, whose secret nobody has the value of): a webhook for push; content type json; with a secret, which GitHub does not show"
		);
		CheckResult fix = run(true, config);

		assertThat(reports(fix)).containsExactlyInAnyOrder(
				"webhooks.ci.secret"
						+ CANNOT_CREATE.formatted("widget-webhook-ci"),
				"webhooks.https://ci.example.com/moved: LEFT ALONE (it may be ci with another url, whose secret nobody has the value of)",
				"org_webhooks.ci.secret"
						+ CANNOT_CREATE.formatted("org-acme-webhook-ci"),
				"org_webhooks.https://ci.example.com/moved: LEFT ALONE (it may be ci with another url, whose secret nobody has the value of)"
		);
		assertThat(writes()).isEmpty();
	}

	/** Then the other entry's value, or none, would replace the secret. */
	@Test
	void anotherEntryWithTheUrlOfAListedHookIsNotWritten() throws Exception {
		String twice = declarations().replace(
				"webhooks { [\"ci\"] = hook }",
				"webhooks { [\"first\"] = (hook) { secret = false; active = false }; [\"ci\"] = hook }"
		);

		CheckResult fix = run(true, allUnknown(twice));

		assertThat(reports(fix)).hasSize(4)
				.contains(
						"webhooks.first.active"
								+ LEFT_ALONE.formatted("widget-webhook-ci")
				);
		assertThat(writes()).isEmpty();
	}

	@Test
	void anUnlistedHookIsWrittenAsBefore() throws Exception {
		var others = new ArrayList<>(PLACES.keySet());
		others.remove("widget-webhook-ci");
		stubFor(
				WireMock.patch(urlPathEqualTo(WIDGET_HOOKS + "/7"))
						.willReturn(okJson(HOOK))
		);

		CheckResult fix = run(
				true,
				config(declarations(), others.toArray(String[]::new)),
				"widget-webhook-ci"
		);

		assertThat(reports(fix)).containsExactly("webhooks.ci.secret: FIXED");
		assertThat(writes()).containsExactly("PATCH " + WIDGET_HOOKS + "/7");
		assertThat(state.webhookSecretRecord(WIDGET, "ci").updatedAt())
				.isEqualTo("2024-01-03T00:00:00Z");
	}

	// ─── Organization secrets and registries ──────────────────────────────

	@Test
	void aListedOrganizationSecretThatDiffersGetsNoRequest() throws Exception {
		var config = allUnknown(
				declarations().replace(
						"[\"A\"] {}",
						"[\"A\"] { visibility = \"selected\"; selectedRepositories { \"widget\" } }"
				)
		);

		CheckResult check = run(false, config);
		assertThat(diffs(check)).hasSize(8);
		assertThat(preview(check)).isEmpty();
		CheckResult fix = run(true, config);

		var expected = new ArrayList<String>();
		for (String store : List
				.of("action", "dependabot", "codespaces", "agents")) {
			String key = (store.equals("action") ? "" : store + "/")
					+ "org-acme-A";
			for (String field : List
					.of("visibility", "selected_repositories")) {
				expected.add(
						"org_" + store + "_secrets.A." + field
								+ LEFT_ALONE.formatted(key)
				);
			}
		}
		assertThat(reports(fix)).containsExactlyInAnyOrderElementsOf(expected);
		assertThat(writes()).isEmpty();
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			username = "cd"          | username
			replacesBase = true      | replaces_base
			visibility = "all"       | visibility
			""")
	void aListedRegistryThatDiffersGetsNoRequest(String wanted, String field)
			throws Exception {
		var config = allUnknown(
				declarations().replace("username = \"ci\"", wanted)
		);
		registry(
				field.equals("username") ? REGISTRY
						: REGISTRY.replace("\"username\": \"ci\",", "")
		);

		CheckResult check = run(false, config);
		assertThat(diffs(check)).singleElement()
				.asString()
				.startsWith("org_private_registries.npm." + field);
		assertThat(preview(check)).isEmpty();
		CheckResult fix = run(true, config);

		assertThat(reports(fix)).containsExactly(
				"org_private_registries.npm." + field
						+ LEFT_ALONE.formatted("registries/acme/npm")
		);
		assertThat(writes()).isEmpty();
	}

	/** Deleting it, as the usual report says, would lose the token. */
	@Test
	void aListedRegistryWithAnotherLoginIsNotToBeDeleted() throws Exception {
		var config = allUnknown(
				declarations().replace(
						"username = \"ci\"",
						"username = \"ci\"\nauthType = \"username_password\""
				)
		);

		assertThat(reports(run(true, config))).containsExactly(
				"org_private_registries.npm.auth_type" + LEFT_ALONE
						.formatted("registries/acme/npm")
						.replace(
								"(needs",
								"(GitHub cannot change how a registry logs in, and drifty cannot create it again: it needs"
						)
		);
		assertThat(writes()).isEmpty();
	}

	/** drifty pushed it once, so it would be deleted otherwise. */
	@Test
	void aRegistryStaysWhileTheListedOneIsMissing() throws Exception {
		registry(REGISTRY.replace("npm.example.com", "old.example.com"));
		state.recordPrivateRegistry(
				"acme",
				"NPM_REGISTRY_SECRET",
				"2024-01-02T00:00:00Z",
				state.hash("lost"),
				state.hash("npm_registry https://old.example.com")
		);
		var config = allUnknown(declarations());

		assertThat(preview(run(false, config))).isEmpty();
		CheckResult fix = run(true, config);

		assertThat(reports(fix)).hasSize(2)
				.contains(
						"org_private_registries.npm"
								+ CANNOT_CREATE.formatted("registries/acme/npm")
				);
		assertThat(writes()).isEmpty();
	}

	/** It may be the one somebody made in place of the listed one. */
	@ParameterizedTest
	@ValueSource(
			strings = { "username = \"cd\"",
					"username = \"ci\"\nauthType = \"username_password\"" }
	)
	void aRegistryStaysWhileTheListedOneDiffers(String wanted)
			throws Exception {
		String old = REGISTRY.replace("npm.example.com", "old.example.com")
				.replace("NPM_REGISTRY_SECRET", "OLD_REGISTRY_SECRET");
		answer(
				"/orgs/acme/private-registries",
				"{\"configurations\": [" + REGISTRY + "," + old + "]}"
		);
		answer("/orgs/acme/private-registries/OLD_REGISTRY_SECRET", old);
		state.recordPrivateRegistry(
				"acme",
				"OLD_REGISTRY_SECRET",
				"2024-01-02T00:00:00Z",
				state.hash("lost"),
				state.hash("npm_registry https://old.example.com")
		);

		run(
				true,
				allUnknown(declarations().replace("username = \"ci\"", wanted))
		);
		assertThat(writes()).isEmpty();

		run(true, allUnknown(declarations()));
		assertThat(writes()).containsExactly(
				"DELETE /orgs/acme/private-registries/OLD_REGISTRY_SECRET"
		);
	}

	// ─── The list itself ──────────────────────────────────────────────────

	@Test
	void anEntryWithAValueIsRefused() throws Exception {
		var config = config(declarations(), "widget-A", "org-acme-webhook-ci");

		assertThat(
				GitHubCheck.unknownSecretErrors(
						config,
						Map.of("widget-A", "x", "org-acme-webhook-ci", "")
				)
		).containsExactly(
				"widget-A has a value: delete it from unknownSecrets, or if the value is another config's, list @acme/widget/A in its place",
				"org-acme-webhook-ci has a value: delete it from unknownSecrets"
		);
	}

	@Test
	void anEntryNoSecretHasIsRefused() throws Exception {
		var config = config(
				declarations().replace("  secret = true\n", ""),
				"widget-TYPO",
				"widget-webhook-ci"
		);

		assertThat(
				GitHubCheck.unknownSecretErrors(config, Map.of())
		).containsExactly(
				"widget-TYPO: the config declares no secret with this key. Correct it, or delete it from unknownSecrets",
				"widget-webhook-ci: the config declares no secret with this key. Correct it, or delete it from unknownSecrets"
		);
	}

	/** The value is there, under the key that says which account is meant. */
	@Test
	void aShortEntryWithAValueUnderTheFullKeyIsRefused() throws Exception {
		assertThat(
				GitHubCheck.unknownSecretErrors(
						config(declarations(), "widget-A"),
						Map.of("@acme/widget/A", "x")
				)
		).containsExactly(
				"widget-A has a value, under @acme/widget/A: delete it from unknownSecrets"
		);
		assertThat(
				GitHubCheck.unknownSecretErrors(
						config(declarations(), "@acme/widget/A"),
						Map.of("@acme/widget/A", "x")
				)
		).containsExactly(
				"@acme/widget/A has a value: delete it from unknownSecrets"
		);
	}

	/**
	 * Configs may share the values, so the one under the short key can be
	 * another account's.
	 */
	@Test
	void aFullEntryIsNotGivenTheValueUnderTheShortKey() throws Exception {
		var keys = new ArrayList<>(PLACES.keySet());
		keys.remove("widget-A");
		keys.remove("widget-webhook-ci");
		keys.add("@acme/widget/A");
		keys.add("webhook/@acme/widget/ci");
		var config = config(declarations(), keys.toArray(String[]::new));

		CheckResult fix = run(true, config, "widget-A", "widget-webhook-ci");

		assertThat(writes()).isEmpty();
		assertThat(fix.hasDrift()).isFalse();
		assertThat(unknown(fix)).hasSize(12);
	}

	/** Its one line would go for a value that then reaches both. */
	@ParameterizedTest
	@CsvSource(
			delimiter = '|',
			textBlock = """
					widget      | environments { ["prod"] { secrets { "A" } } }  | widget-prod | actionsSecrets { "A" }     | widget-prod-A         | @acme/widget-prod/A, @acme/widget/prod-A
					widget      | environments { ["webhook"] { secrets { "A" } }}| widget      | webhooks { ["A"] = hook }  | widget-webhook-A      | @acme/widget/webhook-A, webhook/@acme/widget/A
					widget      | webhooks { ["A"] = hook }                      | widget-webhook | actionsSecrets { "A" }  | widget-webhook-A      | @acme/widget-webhook/A, webhook/@acme/widget/A
					"""
	)
	void aShortKeyOfTwoSecretsIsRefused(
			String repository,
			String declaration,
			String other,
			String otherDeclaration,
			String shortKey,
			String fullKeys
	) throws Exception {
		String repositories = repository.equals(other)
				? "new { name = \"" + repository + "\"; " + declaration + "; "
						+ otherDeclaration + " }"
				: "new { name = \"" + repository + "\"; " + declaration
						+ " }; new { name = \"" + other + "\"; "
						+ otherDeclaration + " }";
		String declarations = "local hook = new Webhook { url = \"https://example.com\"; secret = true }\n"
				+ "organizations { [\"acme\"] { repositories { " + repositories
				+ " } } }\n";
		String[] full = fullKeys.split(", ");

		for (var values : List
				.of(Map.<String, String>of(), Map.of(shortKey, "x"))) {
			assertThat(
					GitHubCheck.unknownSecretErrors(
							config(declarations, shortKey),
							values
					)
			).containsExactly(
					shortKey + " is the key of several secrets: write "
							+ full[0] + ", " + full[1]
							+ ", or only those without a value"
			);
			assertThat(
					GitHubCheck.unknownSecretErrors(
							config(declarations, full),
							values
					)
			).isEmpty();
		}
	}

	/** The organization's secret has no other key, so that one stays. */
	@ParameterizedTest
	@ValueSource(strings = { "", "dependabot/", "codespaces/", "agents/" })
	void anOrganizationsKeyThatARepositoryHasTooNeedsTheOther(String prefix)
			throws Exception {
		String field = (prefix.isEmpty() ? "actions" : prefix.replace("/", ""))
				+ "Secrets";
		String declarations = """
				organizations {
				  ["acme"] {
				    %1$s { ["A"] {} }
				    repositories { new { name = "org-acme"; %1$s { "A" } } }
				  }
				}
				""".formatted(field);
		String key = prefix + "org-acme-A";
		String full = prefix + "@acme/org-acme/A";

		assertThat(
				GitHubCheck.unknownSecretErrors(
						config(declarations, key),
						Map.of()
				)
		).containsExactly(
				key + " is the key of several secrets: list " + full
						+ " too, or set its value under that key"
		);
		assertThat(
				GitHubCheck.unknownSecretErrors(
						config(declarations, key, full),
						Map.of()
				)
		).isEmpty();
		assertThat(
				GitHubCheck.unknownSecretErrors(
						config(declarations, key),
						Map.of(full, "x")
				)
		).isEmpty();
	}

	/** In a check too, and whatever the platform ends a line with. */
	@Test
	void theErrorsArePrintedALineEach() throws Exception {
		PrintStream original = System.err;
		var printed = new ByteArrayOutputStream();
		try (var err = new PrintStream(printed, true, StandardCharsets.UTF_8)) {
			System.setErr(err);
			assertThat(
					GitHubCheck.reportUnknownSecretErrors(
							config(declarations(), "widget-A", "widget-B"),
							Map.of("widget-A", "hunter2-plaintext")
					)
			).isTrue();
		} finally {
			System.setErr(original);
		}

		assertThat(
				printed.toString(StandardCharsets.UTF_8).lines()
		).containsExactly(
				"ERROR: unknownSecrets of the config is wrong:",
				"  widget-A has a value: delete it from unknownSecrets, or if the value is another config's, list @acme/widget/A in its place",
				"  widget-B: the config declares no secret with this key. Correct it, or delete it from unknownSecrets"
		);
	}

	/** Both have the short key {@code widget-webhook-ci}. */
	@Test
	void aValueOfAnotherSecretIsNoneOfTheListedOne() throws Exception {
		var config = config(
				declarations().replace("\"prod\"", "\"webhook\"")
						.replace("secrets { \"A\" }", "secrets { \"ci\" }"),
				"webhook/@acme/widget/ci"
		);

		assertThat(
				GitHubCheck.unknownSecretErrors(
						config,
						Map.of("widget-webhook-ci", "of the environment")
				)
		).isEmpty();
	}

	@Test
	void bothKeysOfOneSecretAreRefused() throws Exception {
		assertThat(
				GitHubCheck.unknownSecretErrors(
						config(declarations(), "widget-A", "@acme/widget/A"),
						Map.of()
				)
		).containsExactly(
				"widget-A is there as @acme/widget/A too: delete one of them from unknownSecrets"
		);
	}

	@Test
	void theFullKeyCountsAndIsTheOneReported() throws Exception {
		var keys = new ArrayList<>(PLACES.keySet());
		keys.remove("widget-A");
		keys.remove("widget-webhook-ci");
		keys.add("@acme/widget/A");
		keys.add("webhook/@acme/widget/ci");
		var config = config(declarations(), keys.toArray(String[]::new));

		assertThat(GitHubCheck.collectMissingSecrets(config, Map.of()))
				.isEmpty();
		CheckResult result = run(true, config);

		assertThat(result.hasDrift()).isFalse();
		assertThat(unknown(result)).contains(
				"@acme/widget/A (last changed 2024-01-02)",
				"webhook/@acme/widget/ci (last changed 2024-01-03)"
		);
	}

	@Test
	void aShortKeyOfARepositoryInTwoAccountsIsRefused() throws Exception {
		var config = config(
				"""
						organizations {
						  ["acme"] { repositories { new { name = "widget"; actionsSecrets { "A" } } } }
						  ["beta"] { repositories { new { name = "widget" } } }
						}
						""",
				"widget-A"
		);

		assertThat(
				GitHubCheck.unknownSecretErrors(config, Map.of())
		).containsExactly(
				"widget-A does not say which account it is for: write @acme/widget/A"
		);
	}

	/** Neither has a longer key. */
	@Test
	void aKeyOfTwoOrganizationsIsRefused() throws Exception {
		var config = config(
				"""
						local hook = new Webhook { url = "https://example.com"; secret = true }
						organizations {
						  ["acme"] { webhooks { ["A"] = hook } }
						  ["acme-webhook"] { actionsSecrets { ["A"] {} } }
						}
						""",
				"org-acme-webhook-A"
		);

		assertThat(
				GitHubCheck.unknownSecretErrors(config, Map.of())
		).containsExactly(
				"org-acme-webhook-A is the key of several secrets: rename the organization's webhook that is one of them"
		);
	}

	/** Nothing is compared there, but the entry is no typo. */
	@Test
	void unmanagedAndArchivedDeclarationsCount() throws Exception {
		var config = config(
				"""
						organizations {
						  ["acme"] {
						    managed { groups { "org_webhooks" } }
						    webhooks { ["ci"] = new Webhook { url = "https://example.com"; secret = true } }
						    repositories {
						      new { name = "widget"; archived = true; actionsSecrets { "A" } }
						      new { name = "gadget"; managed { groups { "action_secrets" } }; actionsSecrets { "A" } }
						    }
						  }
						}
						""",
				"org-acme-webhook-ci",
				"widget-A",
				"gadget-A"
		);

		assertThat(GitHubCheck.unknownSecretErrors(config, Map.of())).isEmpty();
	}

	/** In a check too, and before the first request. */
	@ParameterizedTest
	@CsvSource(
		{ "false, true, 1", "true, true, 1", "true, false, 1",
				"false, false, 0" }
	)
	void aRunThatIsRefusedSendsAndSavesNothing(
			boolean fix,
			boolean typo,
			int exitCode
	) throws Exception {
		var keys = new ArrayList<>(PLACES.keySet());
		if (typo) {
			keys.add("widget-TYPO");
		} else if (fix) {
			keys.remove("widget-A");
		}
		var config = config(declarations(), keys.toArray(String[]::new));
		Path stateFile = dir.resolve("state.json");
		state.recordSecret(SecretStore.ACTIONS, WIDGET, "A", "other", "hash");
		WireMock.resetAllRequests();

		assertThat(
				GitHubCheck.run(config, client, fix, Map.of(), state, stateFile)
		).isEqualTo(exitCode);

		boolean refused = exitCode == 1;
		assertThat(WireMock.getAllServeEvents().isEmpty()).isEqualTo(refused);
		assertThat(Files.exists(stateFile)).isEqualTo(!refused);
	}

	@Test
	void aConfigWithoutTheListOrWithAnOlderSchemaLoadsAsBefore()
			throws Exception {
		assertThat(
				load("amends \"" + SCHEMA.toUri() + "\"\n" + declarations())
						.unknownSecrets()
		).isEmpty();

		String older = Files.readString(SCHEMA)
				.replaceAll("(?m)^ *unknownSecrets.*\\R", "");
		assertThat(older).doesNotContain("unknownSecrets:");
		Path schema = Files.writeString(dir.resolve("older.pkl"), older);
		var config = load(
				"amends \"" + schema.toUri() + "\"\n" + declarations()
		);

		assertThat(config.unknownSecrets()).isEmpty();
		assertThat(GitHubCheck.unknownSecretErrors(config, Map.of())).isEmpty();
		assertThat(GitHubCheck.collectMissingSecrets(config, Map.of()))
				.hasSize(12);
	}

	@Test
	void theExampleListsWhatItDeclares() throws Exception {
		var config = PklConfigLoader
				.load(Path.of("config/example.pkl").toAbsolutePath());

		assertThat(config.unknownSecrets()).isNotEmpty();
		assertThat(GitHubCheck.unknownSecretErrors(config, Map.of())).isEmpty();
	}

}
