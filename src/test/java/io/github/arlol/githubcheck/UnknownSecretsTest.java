package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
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

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.http.RequestMethod;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.SecretStore;
import io.github.arlol.githubcheck.drift.SecretValues;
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
	private static final String LEFT_ALONE = ": LEFT ALONE (needs the secret's value, which is unknown: once you have it, set it as \"%1$s\" in DRIFTY_GITHUB_SECRETS, then delete \"%1$s\" from unknownSecrets)";
	private static final String CANNOT_CREATE = ": FAILED (cannot create it, its value is unknown: once you have it, set it as \"%1$s\" in DRIFTY_GITHUB_SECRETS, then delete \"%1$s\" from unknownSecrets)";

	private static final String DELETE = "the next step is to delete the line from unknownSecrets, and --fix pushes it";
	private static final String SHORT_VALUE = " has a value. If it is the one of %2$s, "
			+ DELETE
			+ ". If it is another secret's, list %2$s in place of %1$s";
	private static final String NO_SUCH_SECRET = ": the config declares no secret with this key. Correct the key, or declare the secret. Delete the line only if nobody needs the secret any more";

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

	/** The config has {@code json}, no TLS exception, active and push. */
	private static String withHook(String settings) {
		String changed = declarations()
				.replace("  secret = true", "  secret = true\n  " + settings);
		return settings.contains("contentType")
				? changed.replace("  contentType = \"json\"\n", "")
				: changed;
	}

	/** The hook after both requests, either of which may be null. */
	private static String hookAfter(
			@Nullable String settings,
			@Nullable String config
	) throws Exception {
		var json = new ObjectMapper();
		var hook = (ObjectNode) json.readTree(HOOK);
		if (settings != null) {
			hook.setAll((ObjectNode) json.readTree(settings));
		}
		if (config != null) {
			((ObjectNode) hook.get("config"))
					.setAll((ObjectNode) json.readTree(config));
		}
		return hook.toString();
	}

	private static String withoutSecret(String hook) {
		return hook.replaceAll(",\\s*\"secret\":\\s*\"\\*+\"", "");
	}

	/** What GitHub answers to either request and to the read after them. */
	private static void hookAnswers(String toSettings, String read) {
		for (String hooks : List.of(WIDGET_HOOKS, ORG_HOOKS)) {
			stubFor(
					patch(urlPathEqualTo(hooks + "/7"))
							.willReturn(okJson(toSettings))
			);
			stubFor(
					patch(urlPathEqualTo(hooks + "/7/config"))
							.willReturn(okJson("{}"))
			);
			answer(hooks + "/7", read);
		}
	}

	/** The writes below a path, in order, with their bodies. */
	private static List<String> bodies(String path) {
		return WireMock.getAllServeEvents()
				.reversed()
				.stream()
				.map(event -> event.getRequest())
				.filter(
						request -> !RequestMethod.GET
								.equals(request.getMethod())
				)
				.filter(request -> request.getUrl().startsWith(path))
				.map(
						request -> request.getMethod() + " "
								+ request.getUrl().substring(path.length())
								+ " " + request.getBodyAsString()
				)
				.toList();
	}

	/**
	 * A {@code config} without the secret would remove it, so neither request
	 * may have one, and the second no {@code secret}.
	 */
	@ParameterizedTest
	@CsvSource(
			delimiter = '|',
			textBlock = """
					events { "release" }                         | events               | {"events":["release"]}                |
					events { "push"; "release" }                 | events               | {"events":["push","release"]}         |
					active = false                               | active               | {"active":false}                      |
					active = false; events { "release" }         | active events        | {"events":["release"],"active":false} |
					contentType = "form"                         | content_type         |                                       | {"content_type":"form"}
					insecureSsl = true                           | insecure_ssl         |                                       | {"insecure_ssl":"1"}
					contentType = "form"; insecureSsl = true     | content_type insecure_ssl |                                  | {"content_type":"form","insecure_ssl":"1"}
					active = false; insecureSsl = true           | insecure_ssl active  | {"active":false}                      | {"insecure_ssl":"1"}
					contentType = "form"; insecureSsl = true; active = false; events { "release" } | content_type insecure_ssl active events | {"events":["release"],"active":false} | {"content_type":"form","insecure_ssl":"1"}
					"""
	)
	void aListedHookGetsItsOtherFieldsWithoutTheSecret(
			String wanted,
			String fields,
			@Nullable String settings,
			@Nullable String config
	) throws Exception {
		var declared = allUnknown(withHook(wanted));
		String after = hookAfter(settings, config);
		hookAnswers(hookAfter(settings, null), after);
		var paths = Stream.of("webhooks", "org_webhooks")
				.flatMap(
						group -> Stream.of(fields.split(" "))
								.map(field -> group + ".ci." + field)
				)
				.toList();

		CheckResult check = run(false, declared);
		assertThat(diffs(check)).hasSize(paths.size())
				.allMatch(diff -> paths.stream().anyMatch(diff::startsWith));
		assertThat(preview(check))
				.containsExactlyInAnyOrder("webhooks", "org_webhooks");
		assertThat(writes()).isEmpty();

		CheckResult fix = run(true, declared);
		assertThat(reports(fix)).hasSize(paths.size())
				.allMatch(report -> report.contains(": FIXED"));
		assertThat(unknown(fix)).hasSize(12);
		var sent = new ArrayList<String>();
		if (settings != null) {
			sent.add("PATCH /7 " + settings);
		}
		if (config != null) {
			sent.add("PATCH /7/config " + config);
		}
		assertThat(bodies(WIDGET_HOOKS)).isEqualTo(sent);
		assertThat(bodies(ORG_HOOKS)).isEqualTo(sent);
		assertThat(state.webhookSecretRecord(WIDGET, "ci")).isNull();
		assertThat(state.orgWebhookSecretRecord("acme", "ci")).isNull();

		answer(WIDGET_HOOKS, "[" + after + "]");
		answer(ORG_HOOKS, "[" + after + "]");
		CheckResult second = run(true, declared);
		assertThat(second.hasDrift()).isFalse();
		assertThat(writes()).isEmpty();
	}

	private static final String LOST = "the webhook's secret is lost: GitHub shows none after this change. Make a new one, give it to the receiver and set it as \"%1$s\" in DRIFTY_GITHUB_SECRETS, then delete \"%1$s\" from unknownSecrets)";

	@Test
	void aSecretLostWithTheFirstRequestStopsTheSecond() throws Exception {
		String settings = "{\"active\":false}";
		hookAnswers(withoutSecret(hookAfter(settings, null)), HOOK);

		CheckResult fix = run(
				true,
				allUnknown(withHook("active = false; insecureSsl = true"))
		);

		assertThat(reports(fix)).containsExactlyInAnyOrder(
				"webhooks.ci.active: FAILED (written, but "
						+ LOST.formatted("widget-webhook-ci"),
				"webhooks.ci.insecure_ssl: FAILED (not sent, because an earlier change lost the webhook's secret)",
				"org_webhooks.ci.active: FAILED (written, but "
						+ LOST.formatted("org-acme-webhook-ci"),
				"org_webhooks.ci.insecure_ssl: FAILED (not sent, because an earlier change lost the webhook's secret)"
		);
		assertThat(bodies(WIDGET_HOOKS))
				.containsExactly("PATCH /7 " + settings);
		assertThat(bodies(ORG_HOOKS)).containsExactly("PATCH /7 " + settings);
		assertThat(unknown(fix)).hasSize(10);
	}

	/** Nobody has seen how GitHub's answer to that request shows it. */
	@Test
	void aSecretLostWithTheSecondRequestShowsInTheReadAfterIt()
			throws Exception {
		hookAnswers(
				hookAfter("{\"active\":false}", null),
				withoutSecret(
						hookAfter(
								"{\"active\":false}",
								"{\"insecure_ssl\":\"1\"}"
						)
				)
		);

		CheckResult fix = run(
				true,
				allUnknown(withHook("active = false; insecureSsl = true"))
		);

		assertThat(reports(fix)).containsExactlyInAnyOrder(
				"webhooks.ci.active: FIXED",
				"webhooks.ci.insecure_ssl: FAILED (written, but "
						+ LOST.formatted("widget-webhook-ci"),
				"org_webhooks.ci.active: FIXED",
				"org_webhooks.ci.insecure_ssl: FAILED (written, but "
						+ LOST.formatted("org-acme-webhook-ci")
		);
		assertThat(unknown(fix)).hasSize(10);
	}

	@Test
	void whatGitHubRefusesHoldsNoOtherFieldBack() throws Exception {
		String config = "{\"content_type\":\"form\"}";
		hookAnswers(
				hookAfter("{\"active\":false}", null),
				hookAfter(null, config)
		);
		for (String hooks : List.of(WIDGET_HOOKS, ORG_HOOKS)) {
			stubFor(
					patch(urlPathEqualTo(hooks + "/7"))
							.withRequestBody(containing("release"))
							.willReturn(
									aResponse().withStatus(422)
											.withBody("no such event")
							)
			);
		}

		CheckResult fix = run(
				true,
				allUnknown(
						withHook(
								"active = false; events { \"release\" }; contentType = \"form\""
						)
				)
		);

		assertThat(reports(fix)).hasSize(6)
				.contains(
						"webhooks.ci.active: FIXED",
						"webhooks.ci.content_type: FIXED",
						"webhooks.ci.events: FAILED (HTTP 422 updating webhook 7 on acme/widget: no such event)",
						"org_webhooks.ci.active: FIXED",
						"org_webhooks.ci.content_type: FIXED",
						"org_webhooks.ci.events: FAILED (HTTP 422 updating webhook 7 on acme: no such event)"
				);
		var sent = List.of(
				"PATCH /7 {\"events\":[\"release\"],\"active\":false}",
				"PATCH /7 {\"active\":false}",
				"PATCH /7 {\"events\":[\"release\"]}",
				"PATCH /7/config " + config
		);
		assertThat(bodies(WIDGET_HOOKS)).isEqualTo(sent);
		assertThat(bodies(ORG_HOOKS)).isEqualTo(sent);
	}

	@Test
	void whatGitHubAcceptsAndIgnoresIsNotFixed() throws Exception {
		hookAnswers(HOOK, HOOK);

		assertThat(
				reports(
						run(
								true,
								allUnknown(
										withHook(
												"events { \"release\" }; insecureSsl = true"
										)
								)
						)
				)
		).hasSize(4)
				.contains(
						"webhooks.ci.events: FAILED (GitHub accepted the change but did not apply it: it still reports [push])",
						"webhooks.ci.insecure_ssl: FAILED (GitHub accepted the change but did not apply it: it still reports false)"
				);
	}

	@Test
	void aHookThatCannotBeReadAfterTheWriteIsNotFixed() throws Exception {
		hookAnswers(HOOK, HOOK);
		for (String hooks : List.of(WIDGET_HOOKS, ORG_HOOKS)) {
			stubFor(
					get(urlPathEqualTo(hooks + "/7")).willReturn(
							aResponse().withStatus(404).withBody("gone")
					)
			);
		}

		CheckResult fix = run(
				true,
				allUnknown(
						withHook("contentType = \"form\"; insecureSsl = true")
				)
		);

		assertThat(reports(fix)).hasSize(4)
				.contains(
						"webhooks.ci.insecure_ssl: FAILED (GitHub accepted the change, but drifty cannot see whether the webhook still has its secret: HTTP 404 for webhook 7 on acme/widget: gone)",
						"org_webhooks.ci.content_type: FAILED (GitHub accepted the change, but drifty cannot see whether the webhook still has its secret: HTTP 404 for webhook 7 on acme: gone)"
				);
		assertThat(bodies(WIDGET_HOOKS)).hasSize(1);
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
					shortKey + " is the key of several secrets: list " + full[0]
							+ ", " + full[1]
							+ " in its place. A value you have goes under one of these keys, not under "
							+ shortKey
			);
			assertThat(
					GitHubCheck.unknownSecretErrors(
							config(declarations, full),
							values
					)
			).isEmpty();
		}
	}

	// ─── What each message leads to ───────────────────────────────────────

	/**
	 * A config and the values, each of which reads as the full key of the
	 * secret it is meant for.
	 */
	private record Situation(
			String declarations,
			List<String> listed,
			Map<String, String> values
	) {

		Situation {
			listed = listed.stream().sorted().toList();
		}

		Situation list(String... keys) {
			return new Situation(declarations, List.of(keys), values);
		}

		Situation values(String... keysAndValues) {
			var given = new TreeMap<String, String>();
			for (int i = 0; i < keysAndValues.length; i += 2) {
				given.put(keysAndValues[i], keysAndValues[i + 1]);
			}
			return new Situation(declarations, listed, given);
		}

		Situation declare(String old, String now) {
			assertThat(declarations).contains(old);
			return new Situation(
					declarations.replace(old, now),
					listed,
					values
			);
		}

	}

	private record Step(
			Situation before,
			String message,
			Situation after
	) {
	}

	private static final String SEVERAL = """
			local hook = new Webhook { url = "https://example.com"; secret = true }
			organizations {
			  ["acme"] {
			    actionsSecrets { ["A"] {} }
			    webhooks { ["A"] = hook }
			    privateRegistries {
			      ["npm"] = new PrivateRegistry {
			        type = "npm_registry"
			        url = "https://npm.example.com"
			        authType = "anonymous"
			      }
			    }
			    repositories {
			      new {
			        name = "widget"
			        actionsSecrets { "A"; "A" }
			        environments { ["prod"] { secrets { "A" } } }
			        webhooks { ["open"] = (hook) { secret = false } }
			      }
			      new { name = "widget-prod"; actionsSecrets { "A" } }
			      new { name = "org-acme"; actionsSecrets { "A" } }
			      new { name = "both"; actionsSecrets { "A" } }
			    }
			  }
			  ["acme-webhook"] { actionsSecrets { ["A"] {} } }
			}
			users { ["beta"] { repositories { new { name = "both" } } } }
			""";

	/** Every message, and what whoever does as it says has then. */
	private static List<Step> steps() {
		var start = new Situation(SEVERAL, List.of(), Map.of());
		String a = "widget-A";
		String fullA = "@acme/widget/A";
		String org = "org-acme-A";
		String repo = "@acme/org-acme/A";
		String prod = "widget-prod-A";
		String prod1 = "@acme/widget-prod/A";
		String prod2 = "@acme/widget/prod-A";
		String hooks = "org-acme-webhook-A";
		String orgValue = org
				+ " has a value. If it is the one of the organization's secret, "
				+ DELETE
				+ ". If it is another secret's, keep the line and move the value to that secret's own key, such as "
				+ repo;
		String orgAndRepo = org
				+ " has a value and is the key of several secrets. If it is the one of "
				+ repo
				+ ", move it to that key and keep the line. If not, list "
				+ repo + " too";
		String empty = " has an empty value, which would replace the secret: take the key out of DRIFTY_GITHUB_SECRETS until you have the value, and keep the line";
		String covered = " is the key of several secrets: each of them is listed or has a value under its full key, so delete the line of "
				+ prod;
		return List.of(
				// The value is there, as it is for a moment on the usual way.
				new Step(
						start.list(a).values(a, fullA),
						a + SHORT_VALUE.formatted(a, fullA),
						start.list().values(a, fullA)
				),
				new Step(
						start.list(a).values(a, "another config's"),
						a + SHORT_VALUE.formatted(a, fullA),
						start.list(fullA).values(a, "another config's")
				),
				new Step(
						start.list(fullA).values(fullA, fullA),
						fullA + " has a value: " + DELETE,
						start.list().values(fullA, fullA)
				),
				new Step(
						start.list(a)
								.values(a, "another config's", fullA, fullA),
						a + " has a value, under " + fullA + ": " + DELETE,
						start.list().values(a, "another config's", fullA, fullA)
				),
				new Step(start.list(a).values(a, ""), a + empty, start.list(a)),
				new Step(
						start.list(a).values(fullA, ""),
						fullA + empty,
						start.list(a)
				),
				new Step(
						start.list(org).values(org, ""),
						org + empty,
						start.list(org)
				),
				// Both keys, and the short one has another config's value.
				new Step(
						start.list(a, fullA).values(a, "another config's"),
						a + " is there as " + fullA
								+ " too: delete the line of " + a,
						start.list(fullA).values(a, "another config's")
				),
				// The organization's key, which a repository has as well.
				new Step(
						start.list(org),
						org + " is the key of several secrets: keep the line and list "
								+ repo
								+ " too, or set that one's value under its full key",
						start.list(org, repo)
				),
				new Step(
						start.list(org).values(org, repo),
						orgAndRepo,
						start.list(org).values(repo, repo)
				),
				new Step(
						start.list(org).values(org, org),
						orgAndRepo,
						start.list(org, repo).values(org, org)
				),
				new Step(
						start.list(org, repo).values(org, org),
						orgValue,
						start.list(repo).values(org, org)
				),
				new Step(
						start.list(org, repo).values(org, repo),
						orgValue,
						start.list(org, repo).values(repo, repo)
				),
				new Step(
						start.list(org, repo).values(repo, repo),
						repo + " has a value: " + DELETE,
						start.list(org).values(repo, repo)
				),
				// The short key of two repositories' secrets.
				new Step(
						start.list(prod).values(prod, prod1),
						prod + " is the key of several secrets: list " + prod1
								+ ", " + prod2
								+ " in its place. A value you have goes under one of these keys, not under "
								+ prod,
						start.list(prod1, prod2).values(prod1, prod1)
				),
				new Step(
						start.list(prod1, prod2).values(prod1, prod1),
						prod1 + " has a value: " + DELETE,
						start.list(prod2).values(prod1, prod1)
				),
				new Step(
						start.list(prod, prod2).values(prod1, prod1),
						prod + covered,
						start.list(prod2).values(prod1, prod1)
				),
				new Step(
						start.list("both-A"),
						"both-A does not say which account it is for: list @acme/both/A in its place",
						start.list("@acme/both/A")
				),
				// What the declarations lack.
				new Step(
						start.list(hooks),
						hooks + " is the key of several secrets: in the config, rename an organization's webhook that is one of them, and list its new key too",
						start.list(hooks, "org-acme-webhook-B")
								.declare(
										"{ [\"A\"] = hook }",
										"{ [\"B\"] = hook }"
								)
				),
				new Step(
						start.list("widget-webhook-open"),
						"widget-webhook-open: the webhook open of acme/widget is declared without \"secret = true\". Add that and keep the line: without both, --fix removes the secret",
						start.list("widget-webhook-open")
								.declare("secret = false", "secret = true")
				),
				new Step(
						start.list("registries/acme/npm"),
						"registries/acme/npm: the registry npm of acme is declared with authType = \"anonymous\", which has no secret. Declare the authType GitHub has and keep the line",
						start.list("registries/acme/npm")
								.declare("\"anonymous\"", "\"token\"")
				),
				new Step(
						start.list("widget-TYPO"),
						"widget-TYPO" + NO_SUCH_SECRET,
						start.list(a)
				)
		);
	}

	private DriftyConfig config(Situation situation) throws Exception {
		return config(
				situation.declarations(),
				situation.listed().toArray(String[]::new)
		);
	}

	/**
	 * Step by step until drifty goes on. No secret may then have the value of
	 * another one, or an empty one.
	 */
	@ParameterizedTest
	@MethodSource("steps")
	void whoeverDoesAsAMessageSaysOverwritesNothing(Step first)
			throws Exception {
		var next = new HashMap<Situation, Step>();
		steps().forEach(step -> next.put(step.before(), step));

		Situation now = first.before();
		for (Step step = first; step != null; step = next.get(now)) {
			assertThat(
					GitHubCheck.unknownSecretErrors(config(now), now.values())
			).containsExactly(step.message());
			now = step.after();
		}

		var config = config(now);
		assertThat(GitHubCheck.unknownSecretErrors(config, now.values()))
				.isEmpty();
		var values = new SecretValues(
				now.values(),
				config.sharedRepositoryNames(),
				config.unknownSecrets()
		);
		for (var secret : DeclaredSecrets.of(config, values)) {
			String value = now.values().get(secret.key());
			if (value != null && !values.isUnknown(secret.key())) {
				assertThat(value).isEqualTo(secret.keys().full());
			}
		}
	}

	/** The line may mean either, and only one would keep its secret. */
	@Test
	void hooksOfOneShortKeyWithoutASecretAreAllNamed() throws Exception {
		String repository = "{ repositories { new { name = \"widget\"; webhooks { [\"ci\"] = new Webhook { url = \"https://example.com\" } } } } }";
		var config = config(
				"users { [\"acme\"] " + repository + "; [\"beta\"] "
						+ repository + " }",
				"widget-webhook-ci"
		);

		String without = " is declared without \"secret = true\". Add that and keep the line: without both, --fix removes the secret";
		assertThat(GitHubCheck.unknownSecretErrors(config, Map.of()))
				.containsExactly(
						"widget-webhook-ci: the webhook ci of acme/widget"
								+ without + ". Or the webhook ci of beta/widget"
								+ without
								+ ". Add it to each that has a secret on GitHub"
				);
	}

	@Test
	void theSameSecretTwiceCountsOnce() throws Exception {
		var config = config(
				declarations().replace("{ \"A\" }", "{ \"A\"; \"A\" }"),
				PLACES.keySet().toArray(String[]::new)
		);

		assertThat(run(false, config).unknownSecretCount()).isEqualTo(12);
		assertThat(GitHubCheck.collectMissingSecrets(config(SEVERAL), Map.of()))
				.doesNotHaveDuplicates();
	}

	/** One value under a key of two would reach both. */
	@Test
	void theMissingValuesHaveAKeyEachAndAWayWithoutAValue() throws Exception {
		PrintStream original = System.err;
		var printed = new ByteArrayOutputStream();
		try (var err = new PrintStream(printed, true, StandardCharsets.UTF_8)) {
			System.setErr(err);
			GitHubCheck.reportMissingSecrets(config(SEVERAL), Map.of());
		} finally {
			System.setErr(original);
		}

		assertThat(
				printed.toString(StandardCharsets.UTF_8).lines()
		).containsExactly(
				"ERROR: Missing secret values in DRIFTY_GITHUB_SECRETS for fix mode:",
				"  org-acme-A",
				"  org-acme-webhook-A is the key of several secrets: in the config, rename an organization's webhook that is one of them",
				"  widget-A",
				"  @acme/widget/prod-A",
				"  @acme/widget-prod/A",
				"  @acme/org-acme/A",
				"  @acme/both/A",
				"Set each value under its key as shown. If nobody has a value, list its key in unknownSecrets of the config instead.",
				"Several accounts of the config have a repository called both. Write the keys above as shown: a short key, <repo>-..., does not say which account it is for and is not used."
		);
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
				"ERROR: unknownSecrets of the config has to change before drifty can go on:",
				"  widget-A"
						+ SHORT_VALUE.formatted("widget-A", "@acme/widget/A"),
				"  widget-B" + NO_SUCH_SECRET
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

		PrintStream original = System.out;
		var printed = new ByteArrayOutputStream();
		try (var out = new PrintStream(printed, true, StandardCharsets.UTF_8)) {
			System.setOut(out);
			assertThat(
					GitHubCheck.run(
							config,
							client,
							fix,
							Map.of(),
							state,
							stateFile,
							System.currentTimeMillis()
					)
			).isEqualTo(exitCode);
		} finally {
			System.setOut(original);
		}

		boolean refused = exitCode == 1;
		assertThat(
				printed.toString(StandardCharsets.UTF_8)
						.contains("Total execution time: ")
		).isEqualTo(!refused);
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
