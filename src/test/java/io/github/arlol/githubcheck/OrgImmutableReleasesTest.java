package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static io.github.arlol.githubcheck.pkl.Drifty.ActionsEnabledRepositories.ALL;
import static io.github.arlol.githubcheck.pkl.Drifty.ActionsEnabledRepositories.NONE;
import static io.github.arlol.githubcheck.pkl.Drifty.ActionsEnabledRepositories.SELECTED;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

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

/** Where releases are immutable for good, also while a fix is under way. */
class OrgImmutableReleasesTest {

	private static final String GROUP = "org_immutable_releases.";

	private static final Map<String, Long> REPOSITORIES = Map
			.of("one", 1L, "two", 2L, "three", 3L);

	private static final Server GITHUB = new Server();

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(GITHUB))
			.build();

	@BeforeEach
	void setUp() {
		GITHUB.reset("none");
		wm.stubFor(any(anyUrl()).willReturn(ok()));
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme"))
						.willReturn(okJson("{\"login\": \"acme\"}"))
		);
		wm.stubFor(get(urlPathEqualTo("/orgs/acme/repos")).willReturn(okJson("""
				[{"id": 1, "name": "one", "archived": false},
				 {"id": 2, "name": "two", "archived": false},
				 {"id": 3, "name": "three", "archived": false}]
				""")));
	}

	// ─── Reading ─────────────────────────────────────────────────────────

	@Test
	void undeclaredSendsNothing() {
		assertThat(run(true, null, null).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests).isEmpty();
	}

	@Test
	void theListIsReadOnlyWhereDeclaredAndInForce() {
		assertThat(run(false, NONE, List.of("one")).diffs()).isEmpty();
		assertThat(GITHUB.requests).containsExactly("GET ");

		GITHUB.reset("selected", "one");
		assertThat(run(false, SELECTED, null).diffs()).isEmpty();
		assertThat(GITHUB.requests).containsExactly("GET ");

		assertThat(run(false, SELECTED, List.of("ONE")).diffs()).isEmpty();
		assertThat(GITHUB.requests)
				.containsExactly("GET ", "GET ", "GET /repositories");
	}

	/** A plan without the setting, say, does not end the check. */
	@ParameterizedTest
	@ValueSource(ints = { 403, 404 })
	void aRefusedReadIsReportedOnEachDeclaredField(int status) {
		GITHUB.readStatus = status;

		CheckResult.Entry entry = run(true, SELECTED, List.of("one"));

		assertThat(
				run(false, SELECTED, List.of("one")).diffs()
		).containsExactly(
				GROUP + "enforced_repositories: want=selected unavailable: HTTP "
						+ status
						+ " GET /settings/immutable-releases on acme: Not for you",
				GROUP + "selected_repositories: want=[one] unavailable: HTTP "
						+ status
						+ " GET /settings/immutable-releases on acme: Not for you"
		);
		assertThat(failures(entry)).hasSize(2);
		assertThat(GITHUB.enforced).isEmpty();
	}

	// ─── Writing ─────────────────────────────────────────────────────────

	@Test
	void allAndNoneNeedNoList() {
		assertThat(run(false, ALL, null).diffs()).containsExactly(
				GROUP + "enforced_repositories: want=all got=none"
		);
		assertThat(run(true, ALL, null).fixReports())
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(run(true, NONE, null).fixReports())
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.enforced).containsExactly("all", "none");
		assertThat(GITHUB.bodies).containsExactly(
				"{\"enforced_repositories\":\"all\"}",
				"{\"enforced_repositories\":\"none\"}"
		);
	}

	/** Never the remembered list, not even for a moment. */
	@ParameterizedTest
	@ValueSource(strings = { "all", "none" })
	void theSwitchCarriesTheList(String before) {
		GITHUB.reset(before, "three");

		assertThat(run(false, SELECTED, List.of("one")).diffs())
				.containsExactly(
						GROUP + "enforced_repositories: want=selected got="
								+ before,
						GROUP + "selected_repositories missing: [one]"
				);
		assertThat(run(true, SELECTED, List.of("one")).fixReports()).hasSize(2)
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.enforced).containsExactly("[one]");
		assertThat(run(false, SELECTED, List.of("one")).diffs()).isEmpty();
	}

	/** GitHub would enforce the list it remembers until the next request. */
	@Test
	void anEmptyListDoesNotSwitchTheEnforcementOn() {
		GITHUB.reset("none", "three");

		CheckResult.Entry checked = run(false, SELECTED, List.of());

		assertThat(checked.diffs()).singleElement()
				.asString()
				.contains("want=selected got=none", "(not written by --fix: ");
		assertThat(checked.fixPreview()).isEmpty();
		assertThat(failures(run(true, SELECTED, List.of()))).hasSize(1);
		assertThat(GITHUB.enforced).isEmpty();
	}

	@Test
	void fromAllAnEmptyListFollowsTheSwitch() {
		GITHUB.reset("all", "three");

		assertThat(run(true, SELECTED, List.of()).fixReports())
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.enforced).containsExactly("[three]", "[]");
	}

	/** Not seen, but it would enforce what nobody declared. */
	@Test
	void aRememberedListThatSurvivesTheSwitchIsReplaced() {
		GITHUB.reset("none", "three");
		GITHUB.ignoringListInSwitch = true;

		assertThat(run(true, SELECTED, List.of("one")).fixReports())
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.enforced).containsExactly("[three]", "[one]");
	}

	/** The remembered list would go on making releases immutable. */
	@Test
	void aSwitchWhoseListFailsGoesBackToNone() {
		GITHUB.reset("none", "three");
		GITHUB.ignoringListInSwitch = true;
		GITHUB.refusingListWrites = true;

		assertThat(failures(run(true, SELECTED, List.of("one")))).hasSize(2)
				.allMatch(message -> message.contains("HTTP 409"))
				.allMatch(
						message -> message.contains("; set back to \"none\"")
				);
		assertThat(GITHUB.enforced).containsExactly("[three]", "none");
	}

	/** The text does not say which of the two settings it is about. */
	@Test
	void aPlanRefusalOverSeveralSettingsIsAFailure() {
		GITHUB.reset("none", "three");
		GITHUB.ignoringListInSwitch = true;
		GITHUB.refusingListWrites = true;
		GITHUB.listRefusal = "Upgrade to GitHub Team to use this feature";

		assertThat(failures(run(true, SELECTED, List.of("one")))).hasSize(2)
				.allMatch(message -> message.contains(": FAILED ("))
				.allMatch(message -> message.contains("Upgrade to GitHub"));
	}

	/** An empty list is no setting of its own, but the switch was made. */
	@Test
	void aPlanRefusalAfterTheSwitchIsAFailure() {
		GITHUB.reset("all", "three");
		GITHUB.refusingListWrites = true;
		GITHUB.listRefusal = "Upgrade to GitHub Team to use this feature";

		assertThat(failures(run(true, SELECTED, List.of()))).singleElement()
				.asString()
				.contains(": FAILED (", "Upgrade to GitHub");
	}

	@Test
	void aSwitchWhoseListIsNotKnownFailsAndSaysSo() {
		GITHUB.reset("none", "three");
		GITHUB.ignoringListInSwitch = true;
		GITHUB.refusingListWrites = true;
		GITHUB.refusingNone = true;

		assertThat(failures(run(true, SELECTED, List.of("one")))).hasSize(2)
				.allMatch(
						message -> message
								.contains(
										"not known to be back at \"none\": HTTP 403"
								)
								&& message.contains(
										"\"selected\" is on with the list [three]"
								)
				);

		GITHUB.refusingLists = true;
		GITHUB.mode = "none";
		assertThat(failures(run(true, SELECTED, List.of("one")))).hasSize(2)
				.allMatch(
						message -> message.contains(
								"\"selected\" may be on with another list than this one"
						)
				);
	}

	/** Everything was enforced before, so there is less now, not more. */
	@Test
	void fromAllAFailedListLeavesSelectedOnAndNamesItsList() {
		GITHUB.reset("all", "three");
		GITHUB.ignoringListInSwitch = true;
		GITHUB.refusingListWrites = true;

		assertThat(failures(run(true, SELECTED, List.of("one")))).hasSize(2)
				.allMatch(
						message -> message.contains(
								"\"selected\" is on with the list [three]"
						)
				);
		assertThat(GITHUB.enforced).containsExactly("[three]");
	}

	/** What GitHub has afterwards says whether it went through. */
	@Test
	void aSwitchWithoutAClearAnswerIsReadAgain() {
		GITHUB.switchStatus = 502;
		assertThat(run(true, SELECTED, List.of("one")).fixReports()).hasSize(2)
				.allMatch(CheckResult.FixReport::fixed);

		GITHUB.reset("none");
		GITHUB.switchStatus = 502;
		GITHUB.ignoring = true;
		assertThat(failures(run(true, SELECTED, List.of("one")))).hasSize(2)
				.allMatch(message -> message.contains("FAILED (HTTP 502"))
				.noneMatch(message -> message.contains("may be on"));

		GITHUB.reset("none");
		GITHUB.switchStatus = 502;
		GITHUB.refusingLists = true;
		assertThat(failures(run(true, SELECTED, List.of("one")))).hasSize(2)
				.allMatch(
						message -> message.contains("HTTP 502")
								&& message.contains("; set back to \"none\"")
				);
	}

	/** The irreversible part: GitHub would enforce a list nobody can see. */
	@Test
	void theSwitchWithoutAListIsNotTurnedOn() {
		CheckResult.Entry checked = run(false, SELECTED, null);

		assertThat(checked.diffs()).singleElement()
				.asString()
				.startsWith(
						GROUP + "enforced_repositories: want=selected got=none"
				)
				.contains("declare selectedRepositories");
		assertThat(checked.fixPreview()).isEmpty();
		assertThat(failures(run(true, SELECTED, null))).singleElement()
				.asString()
				.contains(": LEFT ALONE (");
		assertThat(failures(run(true, SELECTED, List.of()))).singleElement()
				.asString()
				.contains(": FAILED (GitHub ignores an empty list");
		assertThat(GITHUB.enforced).isEmpty();
	}

	@Test
	void aListWithoutItsSwitchIsAFailure() {
		CheckResult.Entry entry = run(false, null, List.of("one"));

		assertThat(entry.diffs()).containsExactly(
				GROUP + "selected_repositories: applies only under \"selected\", and GitHub has \"none\": declare enforcedRepositories = \"selected\""
		);
		assertThat(entry.fixPreview()).isEmpty();
		assertThat(failures(run(true, null, List.of("one")))).singleElement()
				.asString()
				.contains(": FAILED (");
		assertThat(GITHUB.enforced).isEmpty();
	}

	/** Without the switch, which somebody may have turned off since. */
	@Test
	void theListAloneGoesToItsOwnEndpoint() {
		GITHUB.reset("selected", "one", "three");

		assertThat(
				run(false, null, List.of("two", "one")).diffs()
		).containsExactly(
				GROUP + "selected_repositories missing: [two], extra: [three]"
		);
		assertThat(run(true, null, List.of("two", "one")).fixReports())
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.enforced).containsExactly("[one, two]");
		assertThat(GITHUB.requests).contains("PUT /repositories")
				.doesNotContain("PUT ");
	}

	@Test
	void anUnknownRepositoryStopsTheFixBeforeAnythingIsSent() {
		assertThat(failures(run(true, SELECTED, List.of("one", "typo"))))
				.hasSize(2)
				.allMatch(
						message -> message
								.contains("no repository typo in acme")
				);
		assertThat(GITHUB.enforced).isEmpty();
	}

	@Test
	void aWriteGitHubIgnoresFails() {
		GITHUB.ignoring = true;
		String ignored = "GitHub accepted the change but did not apply it: it still reports ";

		assertThat(failures(run(true, ALL, null))).singleElement()
				.asString()
				.contains(ignored + "none");
		assertThat(failures(run(true, SELECTED, List.of("two")))).hasSize(2)
				.allMatch(message -> message.contains(ignored + "none"));

		GITHUB.reset("selected", "one");
		GITHUB.ignoring = true;
		assertThat(failures(run(true, SELECTED, List.of("two"))))
				.singleElement()
				.asString()
				.contains(ignored + "[one]");
	}

	// ─── Fixtures ────────────────────────────────────────────────────────

	private static CheckResult.Entry run(
			boolean fix,
			Drifty.@Nullable ActionsEnabledRepositories enforced,
			@Nullable List<String> selected
	) {
		var client = new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token"
		);
		CheckResult.Entry entry = new OrganizationChecker(
				client,
				fix,
				Map.of(),
				new DriftyState()
		).check(
				"acme",
				Desired.organization()
						.withImmutableReleases(
								new Drifty.OrgImmutableReleases(
										enforced,
										selected
								)
						)
						.withManaged(
								new Drifty.OrgManaged(
										Drifty.ManageMode.ONLY,
										List.of(
												Drifty.OrgGroupName.ORG_IMMUTABLE_RELEASES
										)
								)
						),
				client.listOrgRepos("acme").orElseThrow()
		);
		assertThat(entry.error()).isNull();
		return entry;
	}

	private static List<String> failures(CheckResult.Entry entry) {
		return entry.fixReports()
				.stream()
				.filter(report -> !report.fixed())
				.map(CheckResult.FixReport::message)
				.toList();
	}

	/**
	 * GitHub's side, as it was seen on 2026-12-26: the list answers 409 unless
	 * {@code selected} is on, is remembered, and can be sent with the switch,
	 * which ignores an empty one.
	 */
	private static final class Server
			implements ResponseDefinitionTransformerV2 {

		private static final String PATH = "/settings/immutable-releases";
		private static final Pattern MODE = Pattern
				.compile("\"enforced_repositories\"\\s*:\\s*\"(\\w+)\"");

		private String mode;
		private List<Long> list;
		private int readStatus;
		private int switchStatus;
		private boolean ignoring;
		private boolean ignoringListInSwitch;
		private boolean refusingLists;
		private boolean refusingListWrites;
		private String listRefusal;
		private boolean refusingNone;
		private final List<String> requests = new ArrayList<>();
		private final List<String> bodies = new ArrayList<>();
		/** Where it was enforced after each write, in order. */
		private final List<String> enforced = new ArrayList<>();

		private void reset(String mode, String... names) {
			this.mode = mode;
			list = List.of(names).stream().map(REPOSITORIES::get).toList();
			readStatus = 200;
			switchStatus = 204;
			ignoring = false;
			ignoringListInSwitch = false;
			refusingLists = false;
			refusingListWrites = false;
			listRefusal = "Not now";
			refusingNone = false;
			requests.clear();
			bodies.clear();
			enforced.clear();
		}

		@Override
		public ResponseDefinition transform(ServeEvent event) {
			var request = event.getRequest();
			int at = request.getUrl().indexOf(PATH);
			if (at < 0) {
				return event.getResponseDefinition();
			}
			String path = request.getUrl()
					.substring(at + PATH.length())
					.replaceAll("\\?.*", "");
			requests.add(request.getMethod() + " " + path);
			if (!path.isEmpty()
					&& (refusingLists || !mode.equals("selected"))) {
				return error(409, "Immutable releases not enforced");
			}
			if (!RequestMethod.PUT.equals(request.getMethod())) {
				return readStatus != 200 ? error(readStatus, "Not for you")
						: okJson(path.isEmpty() ? modeJson() : listJson())
								.build();
			}
			String body = request.getBodyAsString();
			bodies.add(body);
			if (refusingListWrites && !path.isEmpty()) {
				return error(409, listRefusal);
			}
			if (refusingNone && body.contains("\"none\"")) {
				return error(403, "Not for you");
			}
			if (!ignoring) {
				if (path.isEmpty()) {
					var matcher = MODE.matcher(body);
					matcher.find();
					mode = matcher.group(1);
				}
				var ids = Pattern.compile("\\d+")
						.matcher(body)
						.results()
						.map(match -> Long.valueOf(match.group()))
						.toList();
				if (!path.isEmpty()
						|| !ids.isEmpty() && !ignoringListInSwitch) {
					list = ids;
				}
			}
			enforced.add(mode.equals("selected") ? names().toString() : mode);
			return aResponse().withStatus(path.isEmpty() ? switchStatus : 204)
					.build();
		}

		private String modeJson() {
			return "{\"enforced_repositories\": \"" + mode + "\"}";
		}

		private String listJson() {
			return names().stream()
					.map(
							name -> "{\"id\": " + REPOSITORIES.get(name)
									+ ", \"name\": \"" + name
									+ "\", \"archived\": false}"
					)
					.collect(
							Collectors.joining(
									",",
									"{\"total_count\": " + list.size()
											+ ", \"repositories\": [",
									"]}"
							)
					);
		}

		private List<String> names() {
			return REPOSITORIES.entrySet()
					.stream()
					.filter(entry -> list.contains(entry.getValue()))
					.map(Map.Entry::getKey)
					.sorted()
					.toList();
		}

		private static ResponseDefinition error(int status, String message) {
			ResponseDefinitionBuilder response = aResponse().withStatus(status)
					.withBody("{\"message\": \"" + message + "\"}");
			return response.build();
		}

		@Override
		public String getName() {
			return "immutable-releases";
		}

	}

}
