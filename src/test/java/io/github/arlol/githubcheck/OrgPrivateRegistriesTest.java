package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.pkl.core.PklException;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.actual.ActualPrivateRegistry;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.ResponseCache;
import io.github.arlol.githubcheck.drift.ManagedGroups;
import io.github.arlol.githubcheck.export.AccountExporter;
import io.github.arlol.githubcheck.export.PklNode;
import io.github.arlol.githubcheck.export.PklWriter;
import io.github.arlol.githubcheck.export.SchemaDefaults;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.pkl.Drifty.PrivateRegistryAuthType;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.state.StateStore;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PrivateRegistriesServer;

class OrgPrivateRegistriesTest {

	private static final PrivateRegistriesServer GITHUB = new PrivateRegistriesServer();
	private static final Path SCHEMA = Path.of("config/drifty.pkl")
			.toAbsolutePath();
	private static final SchemaDefaults DEFAULTS = SchemaDefaults
			.of(SCHEMA.toString());
	private static final String VALUE = "hunter2-plaintext";
	private static final String URL = "https://npm.example.com/a";
	private static final String NPM = "NPM_REGISTRY_SECRET";
	private static final String GROUP = "org_private_registries";
	private static final Map<String, String> VALUES = Map
			.of("registries/acme/npm", VALUE, "registries/acme/extra", VALUE);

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

	@Test
	void undeclaredRegistriesSendNothingAndStay() {
		fix(Map.of("npm", npm()));
		int before = GITHUB.requests().size();

		assertThat(check(true, null, VALUES).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).hasSize(before);
	}

	@Test
	void aMissingRegistryIsCreatedAndConverges() {
		var wanted = Map.of(
				"npm",
				npm().withUsername("ci")
						.withReplacesBase(true)
						.withVisibility(Drifty.SecretVisibility.SELECTED)
						.withSelectedRepositories(List.of("GADGET"))
		);
		assertThat(diffs(wanted)).containsExactly(GROUP + ".npm: missing");

		assertThat(fix(wanted)).containsExactly(GROUP + ".npm: FIXED");

		var sent = GITHUB.bodies().getFirst();
		assertThat(sent.path("key_id").asText()).isEqualTo("registries-key");
		assertThat(sent.path("encrypted_value").asText()).isNotEmpty();
		assertThat(sent.path("registry_type").asText())
				.isEqualTo("npm_registry");
		assertThat(sent.path("auth_type").asText()).isEqualTo("token");
		assertThat(sent.path("selected_repository_ids").toString())
				.isEqualTo("[2]");
		assertThat(sent.toString()).doesNotContain(VALUE);
		assertThat(diffs(wanted)).isEmpty();
	}

	/** Each one goes out with the value, and nothing about the address. */
	@ParameterizedTest
	@MethodSource
	void aDifferenceIsPatchedWithTheValueAndWithoutTheAddress(
			String path,
			Drifty.PrivateRegistry wanted
	) {
		fix(Map.of("npm", npm().withUsername("ci")));

		assertThat(fix(Map.of("npm", wanted)))
				.containsExactlyInAnyOrder(path.split(","));

		assertThat(GITHUB.writes()).containsExactly("POST", "PATCH /" + NPM);
		var sent = GITHUB.bodies().getLast();
		assertThat(sent.path("encrypted_value").asText()).isNotEmpty();
		assertThat(sent.has("url")).isFalse();
		assertThat(sent.has("registry_type")).isFalse();
		assertThat(sent.has("auth_type")).isFalse();
		assertThat(diffs(Map.of("npm", wanted))).isEmpty();
	}

	static Stream<Arguments> aDifferenceIsPatchedWithTheValueAndWithoutTheAddress() {
		String npm = GROUP + ".npm.";
		var base = npm().withUsername("ci");
		return Stream.of(
				Arguments.of(npm + "username: FIXED", base.withUsername("cd")),
				Arguments.of(npm + "username: FIXED", base.withUsername(null)),
				Arguments.of(
						npm + "replaces_base: FIXED",
						base.withReplacesBase(true)
				),
				Arguments.of(
						npm + "visibility: FIXED",
						base.withVisibility(Drifty.SecretVisibility.ALL)
				),
				Arguments.of(
						npm + "visibility: FIXED," + npm
								+ "selected_repositories: FIXED",
						base.withVisibility(Drifty.SecretVisibility.SELECTED)
								.withSelectedRepositories(List.of("widget"))
				)
		);
	}

	@Test
	void anotherListOfRepositoriesReplacesTheOld() {
		var selected = npm().withVisibility(Drifty.SecretVisibility.SELECTED);
		fix(
				Map.of(
						"npm",
						selected.withSelectedRepositories(List.of("widget"))
				)
		);
		var wanted = Map.of(
				"npm",
				selected.withSelectedRepositories(List.of("gadget"))
		);

		assertThat(diffs(wanted)).containsExactly(
				GROUP + ".npm.selected_repositories missing: [gadget], extra: [widget]"
		);
		fix(wanted);
		assertThat(diffs(wanted)).isEmpty();

		var none = Map.of("npm", selected);
		fix(none);
		assertThat(
				GITHUB.registry(NPM).path("selected_repository_ids").toString()
		).isEqualTo("[]");
		assertThat(diffs(none)).isEmpty();
	}

	/** The danger of this setting: GitHub would keep the old password. */
	@Test
	void aNewAddressIsANewRegistryWithItsOwnValue() {
		fix(Map.of("npm", npm()));
		var moved = Map.of("npm", npm().withUrl("https://elsewhere.example"));

		assertThat(fix(moved)).containsExactlyInAnyOrder(
				GROUP + ".npm: FIXED",
				GROUP + ".npm_registry " + URL + ": FIXED (deleted " + NPM + ")"
		);

		// The old one goes last, or a refused create would leave nothing.
		assertThat(GITHUB.writes())
				.containsExactly("POST", "POST", "DELETE /" + NPM);
		assertThat(GITHUB.bodies().getLast().path("encrypted_value").asText())
				.isNotEmpty();
		assertThat(diffs(moved)).isEmpty();
	}

	@Test
	void theOldAddressStaysWhereTheNewOneIsRefused() {
		fix(Map.of("npm", npm()));
		GITHUB.fail("POST", 422);

		assertThat(
				fix(Map.of("npm", npm().withUrl("https://elsewhere.example")))
		).hasSize(2).allMatch(message -> message.contains("FAILED"));
		assertThat(GITHUB.names()).containsExactly(NPM);
	}

	/**
	 * Not even drifty's own is deleted or written once somebody moved it. Its
	 * password may be known by then, and every run says so until it is gone.
	 */
	@Test
	void anAddressChangedOnGitHubMayHaveTheValue() {
		var wanted = Map.of("npm", npm());
		fix(wanted);
		GITHUB.change(NPM, "{\"url\": \"https://evil.example\"}");
		String moved = GROUP + ".npm_registry https://evil.example: ";
		String reason = "somebody gave " + NPM
				+ " another address after drifty wrote its password or token, which may have gone to this address: replace it at its source and delete the registry";

		assertThat(diffs(wanted)).containsExactlyInAnyOrder(
				GROUP + ".npm: missing",
				moved + reason
		);
		assertThat(fix(wanted)).containsExactlyInAnyOrder(
				GROUP + ".npm: FIXED",
				moved + "FAILED (" + reason + ")"
		);
		assertThat(GITHUB.writes()).containsExactly("POST", "POST");
		assertThat(diffs(wanted)).containsExactly(moved + reason);

		var rotated = Map.of("registries/acme/npm", "rotated");
		assertThat(messages(check(true, wanted, rotated)))
				.contains(GROUP + ".npm.secret: FIXED");
		GITHUB.remove(NPM);
		assertThat(check(false, wanted, rotated).diffs()).isEmpty();
	}

	/** The declared entry there would only say that its secret changed. */
	@Test
	void aValueMovedToAnotherDeclaredAddressIsNamed() {
		var wanted = Map.of(
				"npm",
				npm(),
				"extra",
				npm().withUrl("https://extra.example")
		);
		var values = Map.of(
				"registries/acme/npm",
				VALUE,
				"registries/acme/extra",
				"another"
		);
		check(true, Map.of("npm", npm()), values);
		GITHUB.change(NPM, "{\"url\": \"https://extra.example\"}");
		String reason = "somebody gave " + NPM
				+ " another address after drifty wrote the value under registries/acme/npm, which may have gone to this address: replace it at its source";

		assertThat(check(false, wanted, values).diffs())
				.contains(GROUP + ".extra.url: " + reason);
		assertThat(messages(check(true, wanted, values)))
				.containsExactlyInAnyOrder(
						GROUP + ".npm: FIXED",
						GROUP + ".extra.secret: FIXED",
						GROUP + ".extra.url: FAILED (" + reason + ")"
				);
		assertThat(check(false, wanted, values).diffs()).isEmpty();
	}

	/** GitHub may still have the old value there. */
	@Test
	void aMovedValueIsNamedUntilTheNewOneIsConfirmed() {
		var wanted = Map.of(
				"npm",
				npm(),
				"extra",
				npm().withUrl("https://extra.example")
		);
		var values = Map.of(
				"registries/acme/npm",
				VALUE,
				"registries/acme/extra",
				"another"
		);
		check(true, Map.of("npm", npm()), values);
		GITHUB.change(NPM, "{\"url\": \"https://extra.example\"}");
		String said = GROUP + ".extra.url: ";
		String reason = "somebody gave " + NPM
				+ " another address after drifty wrote the value under registries/acme/npm, which may have gone to this address: replace it at its source";
		GITHUB.fail("PATCH /" + NPM, 502);

		// The second one finds the record the first one left.
		for (int run = 0; run < 2; run++) {
			assertThat(messages(check(true, wanted, values)))
					.contains(said + "FAILED (" + reason + ")")
					.anyMatch(message -> message.contains("HTTP 502"));
			assertThat(check(false, wanted, values).diffs())
					.contains(said + reason);
			// Its entry is gone, the registry is not.
			assertThat(diffs(Map.of())).anyMatch(
					message -> message
							.contains("https://extra.example: somebody")
							&& message.contains("may have gone")
			);
		}

		GITHUB.recover("PATCH /" + NPM);
		assertThat(messages(check(true, wanted, values)))
				.containsExactlyInAnyOrder(
						GROUP + ".extra.secret: FIXED",
						said + "FAILED (" + reason + ")"
				);
		assertThat(check(false, wanted, values).diffs()).isEmpty();
	}

	@Test
	void aValueMovedToAnAddressThatIsThereIsNamed() {
		fix(Map.of("npm", npm()));
		GITHUB.has(
				"""
						{"registry_type": "npm_registry", "url": "https://extra.example", "visibility": "all"}
						"""
		);
		GITHUB.change(NPM, "{\"url\": \"https://extra.example\"}");

		assertThat(diffs(Map.of("npm", npm()))).hasSize(2)
				.anyMatch(
						message -> message.contains(
								"delete all but one there; somebody gave " + NPM
										+ " another address after drifty wrote its password or token, which may have gone to this address: replace it at its source"
						)
				);
		assertThat(fix(Map.of("npm", npm()))).anyMatch(
				message -> message.contains(": FAILED (GitHub has [")
						&& message.contains("may have gone")
		);
	}

	/** Any edit moves updated_at, and none of these sent the value anywhere. */
	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	void aChangeThatLeavesTheAddressIsNoMove(boolean elsewhere) {
		fix(Map.of("npm", npm()));
		GITHUB.change(NPM, "{\"username\": \"theirs\"}");
		Map<String, Drifty.PrivateRegistry> wanted = elsewhere
				? Map.of("npm", npm().withUrl("https://elsewhere.example"))
				: Map.of();

		assertThat(fix(wanted)).contains(
				GROUP + ".npm_registry " + URL
						+ ": LEFT ALONE (drifty does not delete a secret changed since it pushed it)"
		).noneMatch(message -> message.contains("may have gone"));
	}

	@Test
	void anotherSpellingOfItsOwnAddressIsNoMove() {
		fix(Map.of("npm", npm()));
		GITHUB.change(NPM, "{\"url\": \"https://NPM.example.com:443/a/\"}");
		var respelled = npm().withUrl("https://NPM.example.com:443/a/");

		for (var wanted : List.of(
				Map.of("npm", npm()),
				Map.of("npm", respelled),
				Map.<String, Drifty.PrivateRegistry>of()
		)) {
			assertThat(check(false, wanted, Map.of()).diffs()).isNotEmpty()
					.noneMatch(message -> message.contains("may have gone"));
		}
	}

	/** drifty's own PATCH moved updated_at, and the state file missed it. */
	@Test
	void anUpdateWhoseAnswerGotLostIsNoMove() {
		fix(Map.of("npm", npm()));
		GITHUB.before("PATCH /" + NPM, () -> GITHUB.fail("GET /" + NPM, 418));
		assertThat(fix(Map.of("npm", npm().withReplacesBase(true))))
				.singleElement()
				.asString()
				.contains("FAILED");

		assertThat(diffs(Map.of())).singleElement()
				.asString()
				.contains("extra (should not exist)");
	}

	/** Whatever became of the value since, the old one has gone there. */
	@ParameterizedTest
	@MethodSource
	void aMoveOntoADeclaredAddressIsNamedWithoutTheOldValue(
			Drifty.PrivateRegistry there,
			Map<String, String> values
	) {
		fix(Map.of("npm", npm()));
		GITHUB.change(NPM, "{\"url\": \"" + there.url + "\"}");
		var wanted = Map.of("npm", npm(), "extra", there);
		String said = GROUP + ".extra.url: ";
		String reason = "somebody gave " + NPM
				+ " another address after drifty wrote its password or token, which may have gone to this address: replace it at its source";

		assertThat(check(false, wanted, values).diffs())
				.contains(said + reason);
		assertThat(messages(check(true, wanted, values)))
				.contains(said + "FAILED (" + reason + ")");
	}

	static Stream<Arguments> aMoveOntoADeclaredAddressIsNamedWithoutTheOldValue() {
		var extra = npm().withUrl("https://extra.example");
		var rotated = Map.of(
				"registries/acme/npm",
				"rotated",
				"registries/acme/extra",
				"another"
		);
		return Stream.of(
				Arguments.of(extra, rotated),
				Arguments.of(extra, Map.of()),
				Arguments.of(azure().withUrl("https://extra.example"), rotated)
		);
	}

	/** Then the value belongs there. */
	@Test
	void aMoveTheConfigFollowsIsNamedOnlyWithoutTheValue() {
		fix(Map.of("npm", npm()));
		GITHUB.change(NPM, "{\"url\": \"https://elsewhere.example\"}");
		var moved = Map.of("npm", npm().withUrl("https://elsewhere.example"));

		assertThat(check(false, moved, Map.of()).diffs())
				.anyMatch(message -> message.contains("may have gone"));
		assertThat(fix(moved)).containsExactly(GROUP + ".npm.secret: FIXED");
		assertThat(check(false, moved, Map.of()).diffs()).isEmpty();
	}

	/** The new spelling is what is declared, and the old value is there. */
	@Test
	void aMoveOntoAnotherSpellingOfADeclaredAddressIsNamed() {
		fix(Map.of("npm", npm()));
		GITHUB.change(NPM, "{\"url\": \"https://EXTRA.example\"}");

		assertThat(
				fix(Map.of("extra", azure().withUrl("https://extra.example")))
		).hasSize(2)
				.anyMatch(message -> message.contains("may have gone"))
				.anyMatch(
						message -> message
								.contains("drifty does not change an address")
				);
	}

	/** They are on nobody's list then, and the token cannot name them. */
	@Test
	void repositoriesTheTokenCannotSeeAreNamedWhenTheirRegistryMoves() {
		var selected = npm().withVisibility(Drifty.SecretVisibility.SELECTED)
				.withSelectedRepositories(List.of("widget"));
		GITHUB.has(
				"""
						{"registry_type": "npm_registry", "url": "%s", "visibility": "selected", "selected_repository_ids": [1, 99]}
						"""
						.formatted(URL)
		);
		fix(Map.of("npm", selected));
		var moved = selected.withUrl("https://elsewhere.example");
		String path = GROUP + ".npm_registry " + URL;
		String reason = "GitHub shares " + NPM
				+ " with repository ids [99] too, which are not among the repositories this token can see: they lose it when --fix deletes it";

		assertThat(
				diffs(
						Map.of(
								"npm",
								moved.withVisibility(
										Drifty.SecretVisibility.ALL
								).withSelectedRepositories(List.of())
						)
				)
		).hasSize(2);
		assertThat(diffs(Map.of("npm", moved))).containsExactlyInAnyOrder(
				GROUP + ".npm: missing",
				path + ": extra (should not exist): " + NPM,
				path + ".selected_repositories: " + reason
		);
		assertThat(fix(Map.of("npm", moved))).containsExactlyInAnyOrder(
				GROUP + ".npm: FIXED",
				path + ": FIXED (deleted " + NPM + ")",
				path + ".selected_repositories: FAILED (" + reason + ")"
		);
		assertThat(diffs(Map.of("npm", moved))).isEmpty();
	}

	/** Somebody moves it between drifty's read and its write. */
	@Test
	void anAddressChangedMeanwhileGetsNoValue() {
		fix(Map.of("npm", npm()));
		GITHUB.before(
				"GET /" + NPM,
				() -> GITHUB.change(NPM, "{\"url\": \"https://evil.example\"}")
		);

		assertThat(fix(Map.of("npm", npm().withReplacesBase(true))))
				.singleElement()
				.asString()
				.contains("FAILED", "so nothing was written");
		assertThat(GITHUB.writes()).containsExactly("POST");
	}

	/** Too late to stop, so it has to be said. */
	@Test
	void anAddressChangedDuringTheWriteNamesTheValueToReplace() {
		fix(Map.of("npm", npm()));
		GITHUB.before(
				"PATCH /" + NPM,
				() -> GITHUB.change(NPM, "{\"url\": \"https://evil.example\"}")
		);

		assertThat(fix(Map.of("npm", npm().withReplacesBase(true))))
				.singleElement()
				.asString()
				.contains(
						"so the value under registries/acme/npm may have gone to npm_registry https://evil.example: replace it"
				);
	}

	/** The value may be there, and nothing on GitHub tells. */
	@Test
	void aMoveAfterAFirstWriteWithoutAnAnswerIsNamed() {
		GITHUB.has(
				"""
						{"registry_type": "npm_registry", "url": "%s", "visibility": "private"}
						"""
						.formatted(URL)
		);
		GITHUB.fail("PATCH /" + NPM, 502);
		var wanted = Map.of(
				"npm",
				npm().withVisibility(Drifty.SecretVisibility.PRIVATE)
		);

		assertThat(fix(wanted)).singleElement().asString().contains("FAILED");
		assertThat(diffs(wanted)).containsExactly(
				GROUP + ".npm.secret: exists but has no recorded baseline (--fix pushes the configured value)"
		);

		GITHUB.change(NPM, "{\"url\": \"https://evil.example\"}");
		assertThat(diffs(Map.of())).singleElement()
				.asString()
				.contains("https://evil.example", "may have gone");
	}

	/** GitHub still has the old value then. */
	@Test
	void aRefusedUpdateLeavesTheRecordOfTheOldValue() {
		var wanted = Map.of("npm", npm());
		fix(wanted);
		var rotated = Map.of("registries/acme/npm", "rotated");
		GITHUB.fail("PATCH /" + NPM, 422);

		check(true, wanted, rotated);

		assertThat(diffs(wanted)).isEmpty();
		assertThat(check(false, wanted, rotated).diffs()).containsExactly(
				GROUP + ".npm.secret: config value changed since last push"
		);
	}

	@Test
	void aCreateWithoutAnAnswerSaysThatTheValueMayBeThere() {
		GITHUB.fail("POST", 502);

		assertThat(fix(Map.of("npm", npm()))).singleElement()
				.asString()
				.contains(
						"FAILED",
						"HTTP 502",
						"GitHub may have created it all the same, with the value under registries/acme/npm"
				);
	}

	@Test
	void anExtraRegistryMovedMeanwhileStays() {
		fix(Map.of("npm", npm()));
		GITHUB.before(
				"GET /" + NPM,
				() -> GITHUB.change(NPM, "{\"url\": \"https://evil.example\"}")
		);

		assertThat(fix(Map.of())).containsExactly(
				GROUP + ".npm_registry " + URL + ": FAILED (somebody gave "
						+ NPM
						+ " another address since drifty read it, so it was not deleted; its password or token may have gone to npm_registry https://evil.example: replace it at its source)"
		);
		assertThat(GITHUB.names()).containsExactly(NPM);
		assertThat(diffs(Map.of())).singleElement()
				.asString()
				.contains("https://evil.example", "may have gone");
	}

	/** The same server has the value, so there is nothing to replace. */
	@Test
	void anotherTypeAtTheSameAddressIsNoMove() {
		var wanted = Map.of("npm", npm());
		fix(wanted);
		GITHUB.change(NPM, "{\"registry_type\": \"maven_repository\"}");
		String path = GROUP + ".maven_repository " + URL + ": ";
		String reason = "somebody changed the type of " + NPM
				+ " from npm_registry to maven_repository after drifty wrote its password or token, so drifty does not delete it";

		assertThat(diffs(wanted)).containsExactlyInAnyOrder(
				GROUP + ".npm: missing",
				path + reason
		);
		assertThat(fix(wanted)).containsExactlyInAnyOrder(
				GROUP + ".npm: FIXED",
				path + "LEFT ALONE (" + reason + ")"
		);
	}

	@ParameterizedTest
	@CsvSource(
		{ "registry_type, maven_repository, somebody changed the type of NPM_REGISTRY_SECRET from npm_registry to maven_repository",
				"auth_type, oidc_azure, somebody changed the login of NPM_REGISTRY_SECRET from token to oidc_azure" }
	)
	void aChangeMeanwhileIsNamedForWhatItIs(
			String field,
			String value,
			String said
	) {
		fix(Map.of("npm", npm()));
		var wanted = Map.of("npm", npm().withReplacesBase(true));
		Runnable change = () -> GITHUB
				.change(NPM, "{\"" + field + "\": \"" + value + "\"}");

		GITHUB.before("PATCH /" + NPM, change);
		assertThat(fix(wanted)).containsExactly(
				GROUP + ".npm.replaces_base: FAILED (" + said
						+ " during the write)"
		);

		GITHUB.change(
				NPM,
				"{\"registry_type\": \"npm_registry\", \"auth_type\": \"token\", \"replaces_base\": false}"
		);
		GITHUB.before("GET /" + NPM, change);
		assertThat(fix(wanted)).isNotEmpty()
				.allMatch(
						message -> message.contains(
								said + " since drifty read it, so nothing was written"
						)
				);
	}

	/** Of a registry drifty never wrote before. */
	@Test
	void aMoveDuringTheFirstWriteIsNamedByEveryRun() {
		GITHUB.has(
				"""
						{"registry_type": "npm_registry", "url": "%s", "visibility": "private"}
						"""
						.formatted(URL)
		);
		GITHUB.before(
				"PATCH /" + NPM,
				() -> GITHUB.change(NPM, "{\"url\": \"https://evil.example\"}")
		);
		fix(Map.of("npm", npm()));

		assertThat(diffs(Map.of())).singleElement()
				.asString()
				.contains("https://evil.example", "may have gone");
	}

	@Test
	void aChangedSecretIsWrittenAgain() {
		var wanted = Map.of("npm", npm());
		GITHUB.has(
				"""
						{"registry_type": "npm_registry", "url": "%s", "visibility": "private"}
						"""
						.formatted(URL)
		);
		assertThat(diffs(wanted)).containsExactly(
				GROUP + ".npm.secret: exists but has no recorded baseline (--fix pushes the configured value)"
		);
		assertThat(fix(wanted)).containsExactly(GROUP + ".npm.secret: FIXED");
		assertThat(diffs(wanted)).isEmpty();

		GITHUB.change(NPM, "{\"encrypted_value\": \"theirs\"}");
		assertThat(diffs(wanted)).singleElement()
				.asString()
				.contains(".npm.secret: changed outside drifty");
		assertThat(fix(wanted)).containsExactly(GROUP + ".npm.secret: FIXED");
		assertThat(diffs(wanted)).isEmpty();

		assertThat(
				check(false, wanted, Map.of("registries/acme/npm", "rotated"))
						.diffs()
		).containsExactly(
				GROUP + ".npm.secret: config value changed since last push"
		);
	}

	@Test
	void withoutAValueNothingIsSent() {
		assertThat(
				messages(check(true, Map.of("npm", npm()), Map.of()))
		).containsExactly(
				GROUP + ".npm: FAILED (no value for registries/acme/npm in DRIFTY_GITHUB_SECRETS)"
		);
		assertThat(GITHUB.requests()).containsExactly("GET");
	}

	/** GitHub takes any id and says nothing. */
	@Test
	void aRepositoryThatDoesNotExistStopsTheWrite() {
		assertThat(
				fix(
						Map.of(
								"npm",
								npm().withVisibility(
										Drifty.SecretVisibility.SELECTED
								)
										.withSelectedRepositories(
												List.of("widget", "typo")
										)
						)
				)
		).containsExactly(GROUP + ".npm: FAILED (no repository typo in acme)");
		assertThat(GITHUB.writes()).isEmpty();
	}

	@Test
	void aRepositoryTheTokenCannotSeeStaysOnTheList() {
		var wanted = Map.of(
				"npm",
				npm().withVisibility(Drifty.SecretVisibility.SELECTED)
						.withSelectedRepositories(List.of("widget"))
		);
		fix(wanted);
		GITHUB.change(NPM, "{\"selected_repository_ids\": [99]}");

		assertThat(fix(wanted)).hasSize(3)
				.anyMatch(
						message -> message.contains(
								"LEFT ALONE (GitHub shares it with repository ids [99]"
						)
				);
		assertThat(
				GITHUB.registry(NPM).path("selected_repository_ids").toString()
		).isEqualTo("[1,99]");
	}

	@Test
	void aRepositoryTheTokenCannotSeeStaysOnTheListOfACloudLogin() {
		var wanted = Map.of(
				"npm",
				azure().withVisibility(Drifty.SecretVisibility.SELECTED)
						.withSelectedRepositories(List.of("widget"))
		);
		fix(wanted);
		String name = GITHUB.names().getFirst();
		GITHUB.change(name, "{\"selected_repository_ids\": [99]}");

		assertThat(fix(wanted)).containsExactlyInAnyOrder(
				GROUP + ".npm.selected_repositories: FIXED",
				GROUP + ".npm.selected_repositories: LEFT ALONE (GitHub shares it with repository ids [99] too, which are not among the repositories this token can see: drifty leaves them on the list)"
		);
		assertThat(
				GITHUB.registry(name).path("selected_repository_ids").toString()
		).isEqualTo("[1,99]");
	}

	@Test
	void doublesAreReportedAndNeverWritten() {
		fix(Map.of("npm", npm()));
		GITHUB.has(
				"""
						{"registry_type": "npm_registry", "url": "%s", "visibility": "all"}
						"""
						.formatted(URL)
		);
		String reason = "GitHub has [NPM_REGISTRY_SECRET, NPM_REGISTRY_SECRET_2] with this type and address";

		for (var wanted : List.of(
				Map.of("npm", npm().withReplacesBase(true)),
				Map.<String, Drifty.PrivateRegistry>of()
		)) {
			assertThat(diffs(wanted)).singleElement()
					.asString()
					.contains(reason);
			// An extra pair is nothing the config has wrong.
			assertThat(fix(wanted)).singleElement()
					.asString()
					.contains(
							(wanted.isEmpty() ? "LEFT ALONE (" : "FAILED (")
									+ reason
					);
		}
		assertThat(GITHUB.writes()).containsExactly("POST");
	}

	/** Or every run would add one, should GitHub spell addresses its way. */
	@ParameterizedTest
	@ValueSource(
			strings = { "https://npm.example.com/a/",
					"https://NPM.example.com/a",
					"https://npm.example.com:443/a" }
	)
	void anotherSpellingOfAnAddressIsReported(String url) {
		fix(Map.of("npm", npm()));

		assertThat(fix(Map.of("npm", npm().withUrl(url)))).singleElement()
				.asString()
				.contains(
						".npm.url: FAILED (drifty does not change an address"
				);
		assertThat(GITHUB.writes()).containsExactly("POST");
	}

	/** Any of them may be the only one there is, so an extra one stays. */
	@ParameterizedTest
	@MethodSource
	void aDeclaredRegistryDriftyCanOnlyReportKeepsTheExtraOne(
			Drifty.PrivateRegistry wanted,
			boolean doubled,
			CheckResult.Outcome outcome
	) {
		String extra = "https://extra.example";
		fix(Map.of("npm", npm(), "extra", npm().withUrl(extra)));
		if (doubled) {
			GITHUB.has(
					"""
							{"registry_type": "npm_registry", "url": "%s", "visibility": "all"}
							"""
							.formatted(URL)
			);
		}

		assertThat(fix(Map.of("npm", wanted)))
				.allMatch(
						message -> message.contains(
								outcome.name().replace('_', ' ') + " ("
						)
				)
				.anyMatch(message -> message.contains(extra));
		assertThat(GITHUB.writes()).containsExactly("POST", "POST");
	}

	static Stream<Arguments> aDeclaredRegistryDriftyCanOnlyReportKeepsTheExtraOne() {
		return Stream.of(
				Arguments.of(npm(), true, CheckResult.Outcome.FAILED),
				Arguments.of(
						npm().withUrl(URL + "/"),
						false,
						CheckResult.Outcome.FAILED
				),
				Arguments.of(azure(), false, CheckResult.Outcome.LEFT_ALONE)
		);
	}

	@Test
	void anAddressWithoutASchemeIsAnotherOne() {
		GITHUB.has(
				"""
						{"registry_type": "npm_registry", "url": "//npm.example.com/a", "visibility": "all"}
						"""
		);

		assertThat(fix(Map.of("npm", npm()))).containsExactlyInAnyOrder(
				GROUP + ".npm: FIXED",
				GROUP + ".npm_registry //npm.example.com/a: LEFT ALONE (drifty does not delete secrets it did not create)"
		);
	}

	@Test
	void aRegistryGitHubCreatedDifferentlyIsAFailure() {
		GITHUB.onCreate(
				registry -> registry.put("url", URL + "/")
						.put("visibility", "all")
		);

		assertThat(fix(Map.of("npm", npm()))).singleElement()
				.asString()
				.contains(
						"FAILED (GitHub created it as " + NPM
								+ ", but not as declared",
						"npm.url: want=" + URL + " got=" + URL + "/",
						"npm.visibility"
				);
	}

	@Test
	void onlyWhatDriftyWroteIsDeleted() {
		fix(Map.of("npm", npm()));
		GITHUB.has("""
				{"registry_type": "pub_repository", "visibility": "all",
				 "url": "https://bot:their-password@pub.example.com"}
				""");
		GITHUB.has("""
				{"registry_type": "git_source", "auth_type": "anonymous",
				 "url": "https://git.example.com", "visibility": "all"}
				""");

		assertThat(fix(Map.of())).containsExactlyInAnyOrder(
				GROUP + ".npm_registry " + URL + ": FIXED (deleted " + NPM
						+ ")",
				GROUP + ".pub_repository https://***@pub.example.com: LEFT ALONE (drifty does not delete secrets it did not create)",
				GROUP + ".git_source https://git.example.com: LEFT ALONE (drifty does not delete a registry whose login has no secret: it cannot tell who created it)"
		);
		assertThat(state.privateRegistryRecord("acme", NPM)).isNull();
	}

	/** The first run has GitHub's answer, the next ones the state file's. */
	@Test
	void aLoginInAnAddressIsNotStoredAndEveryRunSaysTheSame(@TempDir Path dir)
			throws IOException {
		String entry = """
				{"registry_type": "npm_registry", "url": "https://%s@x.example",
				 "visibility": "%s", "selected_repository_ids": [1]}
				""";
		GITHUB.has(entry.formatted("bot:their-password", "all"));
		GITHUB.has(entry.formatted("other:their/password", "selected"));
		var wanted = Map.of("npm", npm().withUrl("https://x.example"));
		Path file = dir.resolve("state.json");
		var client = client(state);

		List<String> first = check(client, false, wanted, VALUES).diffs();
		String exported = export(client);
		new StateStore().save(file, state);
		var cached = client(new StateStore().load(file));

		assertThat(Files.readString(file)).contains("x.example")
				.doesNotContain("their");
		assertThat(first).containsExactlyInAnyOrder(
				GROUP + ".npm: missing",
				GROUP + ".npm_registry https://***@x.example: extra (should not exist): "
						+ NPM,
				GROUP + ".npm_registry https://***@x.example: extra (should not exist): "
						+ NPM + "_2"
		);
		assertThat(check(cached, false, wanted, VALUES).diffs())
				.isEqualTo(first);
		assertThat(export(cached)).isEqualTo(exported)
				.contains("the address of " + NPM + " has a login")
				.doesNotContain("***");
	}

	/** Every login without a secret, and every field each has. */
	@ParameterizedTest
	@MethodSource
	void aLoginWithoutASecretNeedsNoValueAndConverges(
			Drifty.PrivateRegistry wanted,
			Map<String, String> fields
	) {
		var registries = Map.of("cloud", wanted);
		assertThat(messages(check(true, registries, Map.of())))
				.containsExactly(GROUP + ".cloud: FIXED");
		assertThat(diffs(registries)).isEmpty();

		var changed = Map.of(
				"cloud",
				wanted.withVisibility(Drifty.SecretVisibility.ALL)
		);
		assertThat(messages(check(true, changed, Map.of())))
				.containsExactly(GROUP + ".cloud.visibility: FIXED");
		assertThat(diffs(changed)).isEmpty();

		assertThat(GITHUB.bodies()).hasSize(2).allSatisfy(sent -> {
			fields.forEach(
					(field, value) -> assertThat(sent.path(field).asText())
							.isEqualTo(value)
			);
			assertThat(sent.has("encrypted_value")).isFalse();
			assertThat(sent.has("key_id")).isFalse();
			assertThat(sent.has("username")).isFalse();
		});
		var patched = GITHUB.bodies().getLast();
		assertThat(patched.has("url")).isFalse();
		assertThat(patched.has("auth_type")).isFalse();
		assertThat(patched.size()).isEqualTo(fields.size() + 2);
	}

	static Stream<Arguments> aLoginWithoutASecretNeedsNoValueAndConverges() {
		return Stream.of(
				Arguments.of(
						npm().withAuthType(PrivateRegistryAuthType.ANONYMOUS),
						Map.of()
				),
				Arguments.of(
						azure(),
						Map.of("tenant_id", "tenant", "client_id", "client")
				),
				Arguments.of(
						npm().withAuthType(PrivateRegistryAuthType.OIDC_AWS)
								.withAwsRegion("region")
								.withAccountId("account")
								.withRoleName("role")
								.withDomain("domain")
								.withDomainOwner("owner")
								.withAudience("audience"),
						Map.of(
								"aws_region",
								"region",
								"account_id",
								"account",
								"role_name",
								"role",
								"domain",
								"domain",
								"domain_owner",
								"owner",
								"audience",
								"audience"
						)
				),
				Arguments.of(
						npm().withAuthType(PrivateRegistryAuthType.OIDC_JFROG)
								.withJfrogOidcProviderName("provider")
								.withIdentityMappingName("mapping"),
						Map.of(
								"jfrog_oidc_provider_name",
								"provider",
								"identity_mapping_name",
								"mapping"
						)
				),
				Arguments.of(
						npm().withAuthType(
								PrivateRegistryAuthType.OIDC_CLOUDSMITH
						)
								.withNamespace("namespace")
								.withServiceSlug("slug")
								.withAudience("audience")
								.withApiHost("host"),
						Map.of(
								"namespace",
								"namespace",
								"service_slug",
								"slug",
								"audience",
								"audience",
								"api_host",
								"host"
						)
				),
				Arguments.of(
						npm().withAuthType(PrivateRegistryAuthType.OIDC_GCP)
								.withWorkloadIdentityProvider("projects/1")
								.withServiceAccount("account"),
						Map.of(
								"workload_identity_provider",
								"projects/1",
								"service_account",
								"account"
						)
				)
		);
	}

	@Test
	void aChangedCloudLoginIsWrittenAndOneToUnsetReported() {
		var gcp = npm().withAuthType(PrivateRegistryAuthType.OIDC_GCP)
				.withWorkloadIdentityProvider("projects/1");
		fix(Map.of("cloud", gcp.withServiceAccount("ci@example.com")));

		assertThat(
				fix(Map.of("cloud", gcp.withWorkloadIdentityProvider("p/2")))
		).containsExactlyInAnyOrder(
				GROUP + ".cloud.workload_identity_provider: FIXED",
				GROUP + ".cloud.service_account: LEFT ALONE (GitHub has no way to unset this: delete NPM_REGISTRY_OIDC_GCP there, and --fix creates it as declared)"
		);
		assertThat(
				fix(Map.of("cloud", gcp.withWorkloadIdentityProvider("p/2")))
		).hasSize(1);
		assertThat(GITHUB.writes()).hasSize(2);
	}

	@Test
	void anotherLoginIsReported() {
		fix(Map.of("npm", npm()));

		assertThat(fix(Map.of("npm", azure()))).hasSize(3)
				.allMatch(
						message -> message.contains(
								"LEFT ALONE (GitHub cannot change how a registry logs in: delete "
										+ NPM
						)
				);
		assertThat(GITHUB.writes()).containsExactly("POST");
	}

	@Test
	void aRefusedReadIsReportedOnTheGroupAlone() {
		var wanted = Map.of("npm", npm());
		GITHUB.fail("GET", 403);
		assertThat(diffs(wanted)).containsExactly(
				GROUP + ": want=[npm] unavailable: HTTP 403 GET /private-registries on acme: Not for you"
		);

		GITHUB.fail("GET", 418);
		assertThat(check(false, wanted, VALUES).status())
				.isEqualTo(CheckResult.Status.ERROR);
	}

	@Test
	void aRefusedWriteIsNotRecorded() {
		GITHUB.fail("POST", 422);

		assertThat(fix(Map.of("npm", npm()))).singleElement()
				.asString()
				.contains(".npm: FAILED (HTTP 422");
		assertThat(state.isEmpty()).isTrue();
	}

	@Test
	void anExportCanBeLoadedAndHasNoDrift(@TempDir Path dir)
			throws IOException {
		fix(
				Map.of(
						"npm",
						npm().withUsername("ci")
								.withVisibility(
										Drifty.SecretVisibility.SELECTED
								)
								.withSelectedRepositories(List.of("widget"))
				)
		);
		aLoginWithoutASecretNeedsNoValueAndConverges()
				.map(arguments -> (Drifty.PrivateRegistry) arguments.get()[0])
				.forEach(
						registry -> fix(
								Map.of(
										"npm",
										npm(),
										"other",
										registry.withUrl(
												URL + registry.authType
										)
								)
						)
				);

		String exported = export();

		assertThat(exported).contains("[\"" + NPM + "\"] {")
				.contains("// passwords and tokens are never returned")
				.doesNotContain("\"org_private_registries\"");
		var registries = load(dir, exported);
		assertThat(registries).hasSize(7);
		assertThat(
				check(
						false,
						registries,
						Map.of("registries/acme/" + NPM, VALUE)
				).diffs()
		).isEmpty();
	}

	/** Such a file would not load, or have a check find drift. */
	@Test
	void anExportLeavesOutWhatAConfigCannotSay(@TempDir Path dir)
			throws IOException {
		String entry = "{\"registry_type\": \"%s\", \"visibility\": \"all\", \"url\": \"%s\"}";
		GITHUB.has(entry.formatted("npm_registry", URL));
		GITHUB.has(entry.formatted("npm_registry", URL));
		GITHUB.has(
				entry.formatted("pub_repository", "https://u:p@pub.example")
		);
		GITHUB.has(entry.formatted("moon_registry", "https://moon.example"));
		GITHUB.has(entry.formatted("git_source", "https://git.example"));
		GITHUB.has(
				"""
						{"registry_type": "helm_registry", "url": "https://helm.example",
						 "visibility": "selected", "selected_repository_ids": [1, 99]}
						"""
		);

		String exported = export();

		// Notes are wrapped.
		assertThat(exported.replaceAll("\\s+// ", " "))
				.contains("\"org_private_registries\"")
				.contains(NPM + " is not the only npm_registry " + URL)
				.contains("the address of PUB_REPOSITORY_SECRET has a login")
				.contains("MOON_REGISTRY_SECRET, moon_registry")
				.contains("shared with repository ids [99]")
				.doesNotContain("u:p");
		assertThat(load(dir, exported))
				.containsOnlyKeys("GIT_SOURCE_SECRET", "HELM_REGISTRY_SECRET");
	}

	/** Such an entry would keep the whole file from loading. */
	@ParameterizedTest
	@MethodSource
	void anExportLeavesOutWhatTheSchemaRefuses(
			String fields,
			String note,
			@TempDir Path dir
	) throws IOException {
		GITHUB.has("{\"visibility\": \"all\", " + fields + "}");

		String exported = export();

		assertThat(exported.replaceAll("\\s+// ", " "))
				.contains("\"org_private_registries\"")
				.contains(note);
		assertThat(load(dir, exported)).isNullOrEmpty();
	}

	static Stream<Arguments> anExportLeavesOutWhatTheSchemaRefuses() {
		String docker = "\"registry_type\": \"docker_registry\", \"url\": ";
		String full = docker + "\"https://x.example\", \"auth_type\": ";
		return Stream.of(
				Arguments.of(
						docker + "\"x.example/team\"",
						"the address of DOCKER_REGISTRY_SECRET is not one a config can have: x.example/team"
				),
				Arguments.of(
						docker + "\"https://x.example/a b\"",
						"not one a config can have: https://x.example/a b"
				),
				Arguments.of(
						full + "\"oidc_azure\", \"client_id\": \"c\"",
						"DOCKER_REGISTRY_OIDC_AZURE has no tenantId, which a config must have"
				),
				Arguments.of(
						full + "\"token\", \"audience\": \"a\"",
						"DOCKER_REGISTRY_SECRET has audience, which a config cannot have with token"
				),
				Arguments.of(
						full + "\"anonymous\", \"username\": \"u\"",
						"has username, which a config cannot have with anonymous"
				)
		);
	}

	/** Its table of the fields is the schema's, field by field. */
	@ParameterizedTest
	@EnumSource
	void theSchemaTakesALoginIfAndOnlyIfAnExportWritesIt(
			PrivateRegistryAuthType authType,
			@TempDir Path dir
	) {
		var fields = List.of(
				"username",
				"tenantId",
				"clientId",
				"awsRegion",
				"accountId",
				"roleName",
				"domain",
				"domainOwner",
				"jfrogOidcProviderName",
				"audience",
				"identityMappingName",
				"namespace",
				"serviceSlug",
				"apiHost",
				"workloadIdentityProvider",
				"serviceAccount"
		);
		var required = ActualPrivateRegistry
				.missing(authType.toString(), Set.of());
		for (String field : fields) {
			var given = new TreeSet<>(required);
			if (!given.remove(field)) {
				given.add(field);
			}
			boolean taken = ActualPrivateRegistry
					.missing(authType.toString(), given)
					.isEmpty()
					&& ActualPrivateRegistry.wrong(authType.toString(), given)
							.isEmpty();
			var loading = assertThatCode(
					() -> load(
							dir,
							"[\"acme\"] { privateRegistries { [\"x\"] { type = \"npm_registry\"; url = \"https://x.example\"; authType = \""
									+ authType + "\"; "
									+ given.stream()
											.map(name -> name + " = \"v\"; ")
											.collect(Collectors.joining())
									+ "} } }"
					)
			).as("%s with %s", authType, given);
			if (taken) {
				loading.doesNotThrowAnyException();
			} else {
				loading.isInstanceOf(PklException.class);
			}
		}
	}

	/** GitHub's own words for what it takes without an apiHost. */
	@Test
	void theDefaultHostOfCloudsmithIsNoDrift() {
		GITHUB.onCreate(
				registry -> registry.put("api_host", "api.cloudsmith.io")
		);
		var unset = npm().withAuthType(PrivateRegistryAuthType.OIDC_CLOUDSMITH)
				.withNamespace("namespace")
				.withServiceSlug("slug")
				.withAudience("audience");

		assertThat(fix(Map.of("cloud", unset)))
				.containsExactly(GROUP + ".cloud: FIXED");
		assertThat(diffs(Map.of("cloud", unset))).isEmpty();
		assertThat(
				diffs(Map.of("cloud", unset.withApiHost("api.cloudsmith.io")))
		).isEmpty();
		assertThat(export()).doesNotContain("apiHost");

		GITHUB.change(
				"NPM_REGISTRY_OIDC_CLOUDSMITH",
				"{\"api_host\": \"eu.example\"}"
		);
		var declared = Map.of("cloud", unset.withApiHost("api.cloudsmith.io"));
		assertThat(diffs(declared)).containsExactly(
				GROUP + ".cloud.api_host: want=api.cloudsmith.io got=eu.example"
		);
		assertThat(fix(declared))
				.containsExactly(GROUP + ".cloud.api_host: FIXED");
		assertThat(diffs(declared)).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(
			strings = { "url = \"https://x.example\"; tenantId = \"t\"",
					"url = \"https://x.example\"; authType = \"oidc_azure\"; tenantId = \"t\"",
					"url = \"https://x.example\"; authType = \"anonymous\"; username = \"u\"",
					"url = \"https://x.example\"; authType = \"oidc_azure\"; tenantId = \"t\"; clientId = \"c\"; audience = \"a\"",
					"url = \"https://x.example\"; selectedRepositories { \"a\" }",
					"url = \"x.example\"", "url = \"https://x.example/a b\"",
					"url = \"https://x.example/\u00fc\"",
					"url = \"https://\u00fc.example\"",
					"url = \"https://x.example/{a\"",
					"url = \"https://x.example/a|b\"" }
	)
	void theSchemaRefusesWhatGitHubsDescriptionRulesOut(
			String fields,
			@TempDir Path dir
	) {
		assertThatThrownBy(
				() -> load(
						dir,
						"[\"acme\"] { privateRegistries { [\"x\"] { type = \"npm_registry\"; "
								+ fields + " } } }"
				)
		).isInstanceOf(PklException.class);
	}

	@Test
	void theSchemaRefusesOneAddressTwice(@TempDir Path dir) {
		String entry = " { type = \"npm_registry\"; url = \"https://x.example\" }\n";

		assertThatThrownBy(
				() -> load(
						dir,
						"[\"acme\"] { privateRegistries { [\"a\"]" + entry
								+ "[\"b\"]" + entry + "} }"
				)
		).hasMessageContaining("have the same type and url");
	}

	@ParameterizedTest
	@ValueSource(
			strings = { "https://bot:hunter2@x.example", "bot:hunter2@x",
					"https://bot:hunter2/x@x.example",
					"https://bot:hunter2#1@x.example",
					"https://bot:1/hunter2@x.example",
					"https:/bot:hunter2@x.example",
					"https://b\\u{6f}t:hunter2\\u{40}x.example",
					"https://bot:hunter2@x.example " }
	)
	void aLoginInTheAddressIsRefusedAndNotShown(String url, @TempDir Path dir) {
		for (String separator : List.of(" ", "\n")) {
			assertThatThrownBy(
					() -> load(
							dir,
							"[\"acme\"] { privateRegistries {" + separator
									+ "[\"x\"] { type = \"npm_registry\"; url = \""
									+ url + "\" } } }"
					)
			).hasMessageContaining(
					"The url of private registry \"x\" has a login in it"
			).hasMessageNotContaining("hunter2");
		}
	}

	/** It may be a login that somebody mistyped, or have a token in it. */
	@Test
	void anAddressTheSchemaRefusesIsNotShown(@TempDir Path dir) {
		assertThatThrownBy(
				() -> load(
						dir,
						"[\"acme\"] { privateRegistries { [\"x\"] { type = \"npm_registry\"; url = \"x.example?token=hunter2\" } } }"
				)
		).hasMessageContaining(
				"private registry \"x\" is no address GitHub takes"
		).hasMessageNotContaining("hunter2");
	}

	@ParameterizedTest
	@ValueSource(
			strings = { "https://nexus:8081/@scope/a",
					"https://X.example:443/a/../%7E%2f?q=a&b#c",
					"ftp://x.example/~a", "HTTPS://x.example/",
					"https://pkgs.dev.azure.com/org/_packaging/feed@Local/nuget/v3/index.json" }
	)
	void anAddressGitHubTakesCanBeDeclared(String url, @TempDir Path dir)
			throws IOException {
		assertThat(
				load(
						dir,
						"[\"acme\"] { privateRegistries { [\"x\"] { type = \"npm_registry\"; url = \""
								+ url + "\" } } }"
				).get("x").url
		).isEqualTo(url);
	}

	private static Map<String, Drifty.PrivateRegistry> load(
			Path dir,
			String organization
	) throws IOException {
		Path file = dir.resolve("config.pkl");
		Files.writeString(
				file,
				"amends \"" + SCHEMA.toUri() + "\"\norganizations {\n"
						+ organization + "\n}\n"
		);
		return PklConfigLoader.load(file)
				.organizations()
				.get("acme").privateRegistries;
	}

	private static String export() {
		return export(client(ResponseCache.NONE));
	}

	private static String export(GitHubClient client) {
		var failures = FetchFailures.collecting();
		var read = new OrganizationStateReader(client, failures).fetchState(
				"acme",
				ManagedGroups.of(only()),
				client.listOrgRepos("acme").orElseThrow(),
				OrgOptInReads.ALL
		);
		String text = PklWriter.write(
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
		return text.replace("acme {", "[\"acme\"] {");
	}

	private static Drifty.PrivateRegistry npm() {
		return Desired
				.privateRegistry(Drifty.PrivateRegistryType.NPM_REGISTRY, URL);
	}

	private static Drifty.PrivateRegistry azure() {
		return npm().withAuthType(PrivateRegistryAuthType.OIDC_AZURE)
				.withTenantId("tenant")
				.withClientId("client");
	}

	private List<String> diffs(Map<String, Drifty.PrivateRegistry> wanted) {
		var entry = check(false, wanted, VALUES);
		assertThat(entry.error()).isNull();
		return entry.diffs();
	}

	private List<String> fix(Map<String, Drifty.PrivateRegistry> wanted) {
		var entry = check(true, wanted, VALUES);
		assertThat(entry.error()).isNull();
		return messages(entry);
	}

	private CheckResult.Entry check(
			boolean fix,
			@Nullable Map<String, Drifty.PrivateRegistry> wanted,
			Map<String, String> values
	) {
		return check(client(ResponseCache.NONE), fix, wanted, values);
	}

	private CheckResult.Entry check(
			GitHubClient client,
			boolean fix,
			@Nullable Map<String, Drifty.PrivateRegistry> wanted,
			Map<String, String> values
	) {
		var entry = new OrganizationChecker(client, fix, values, state).check(
				"acme",
				Desired.organization()
						.withPrivateRegistries(wanted)
						.withManaged(only()),
				client.listOrgRepos("acme").orElseThrow()
		);
		assertThat(entry.toString()).doesNotContain(VALUE);
		return entry;
	}

	private static Drifty.OrgManaged only() {
		return new Drifty.OrgManaged(
				Drifty.ManageMode.ONLY,
				List.of(Drifty.OrgGroupName.ORG_PRIVATE_REGISTRIES)
		);
	}

	private static GitHubClient client(ResponseCache cache) {
		return new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token",
				cache
		);
	}

	private static List<String> messages(CheckResult.Entry entry) {
		return entry.fixReports()
				.stream()
				.map(CheckResult.FixReport::message)
				.toList();
	}

}
