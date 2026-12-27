package io.github.arlol.githubcheck;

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

import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.RepositorySelectionServer;

/** Who may have runners of their own, also while a fix is under way. */
class OrgSelfHostedRunnersTest {

	private static final String GROUP = "org_self_hosted_runners.";

	private static final RepositorySelectionServer GITHUB = new RepositorySelectionServer(
			"/actions/permissions/self-hosted-runners"
	);

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(GITHUB))
			.build();

	@BeforeEach
	void setUp() {
		GITHUB.reset("all");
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
		assertThat(GITHUB.requests()).isEmpty();
	}

	@Test
	void theListIsReadOnlyWhereDeclaredAndInForce() {
		GITHUB.reset("selected", "one");

		assertThat(run(false, SELECTED, null).diffs()).isEmpty();
		assertThat(GITHUB.requests()).containsExactly("GET ");

		assertThat(run(false, SELECTED, List.of("ONE")).diffs()).isEmpty();
		assertThat(GITHUB.requests())
				.containsExactly("GET ", "GET ", "GET /repositories");
	}

	/** The switch is the config's to declare, not drifty's to assume. */
	@Test
	void aListWithoutItsSwitchIsAFailure() {
		CheckResult.Entry entry = run(true, null, List.of("one"));

		assertThat(entry.diffs()).containsExactly(
				GROUP + "selected_repositories: applies only under \"selected\", and GitHub has \"all\": declare enabledRepositories = \"selected\""
		);
		assertThat(entry.fixReports()).singleElement()
				.extracting(CheckResult.FixReport::outcome)
				.isEqualTo(CheckResult.Outcome.FAILED);
		assertThat(GITHUB.allowed()).isEmpty();
	}

	// ─── Writing ─────────────────────────────────────────────────────────

	@Test
	void theSwitchAloneIsOneRequest() {
		assertThat(run(true, NONE, List.of("one")).fixReports())
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.allowed()).containsExactly("none");

		assertThat(run(true, ALL, null).fixReports())
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.allowed()).containsExactly("none", "all");
	}

	@Test
	void theListIsReplacedInOneRequest() {
		GITHUB.reset("selected", "one", "three");

		assertThat(
				run(false, SELECTED, List.of("two", "one")).diffs()
		).containsExactly(
				GROUP + "selected_repositories missing: [two], extra: [three]"
		);
		assertThat(run(true, SELECTED, List.of("two", "one")).fixReports())
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.allowed()).containsExactly("[one, two]");
	}

	@Test
	void anEmptyListEmptiesIt() {
		GITHUB.reset("selected", "one");

		assertThat(run(true, SELECTED, List.of()).fixReports())
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.allowed()).containsExactly("[]");
	}

	/** GitHub takes it no earlier, so the old list applies in between. */
	@ParameterizedTest
	@ValueSource(strings = { "all", "none" })
	void theListFollowsTheSwitchAtOnce(String before) {
		GITHUB.reset(before, "three");

		assertThat(run(false, SELECTED, List.of("one")).diffs())
				.containsExactly(
						GROUP + "enabled_repositories: want=selected got="
								+ before,
						GROUP + "selected_repositories missing: [one]"
				);
		assertThat(run(true, SELECTED, List.of("one")).fixReports()).hasSize(2)
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.allowed()).containsExactly("[three]", "[one]");
		assertThat(run(false, SELECTED, List.of("one")).diffs()).isEmpty();
	}

	/** One run, although a check has no list to compare the empty one with. */
	@ParameterizedTest
	@ValueSource(strings = { "all", "none" })
	void anEmptyListIsWrittenWithTheSwitchToo(String before) {
		GITHUB.reset(before, "three");

		assertThat(run(true, SELECTED, List.of()).fixReports())
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.allowed()).containsExactly("[three]", "[]");
		assertThat(run(false, SELECTED, List.of()).diffs()).isEmpty();
	}

	@Test
	void theSwitchGoesBackToNoneWhereTheListDoesNotFollow() {
		GITHUB.reset("none", "three");
		GITHUB.refuseLists();

		assertThat(failures(run(true, SELECTED, List.of("one")))).hasSize(2)
				.allMatch(message -> message.contains("set back to \"none\""));
		assertThat(GITHUB.mode()).isEqualTo("none");
	}

	@Test
	void fromAllARefusedListLeavesTheStricterOldOne() {
		GITHUB.reset("all", "three");
		GITHUB.refuseLists();

		assertThat(failures(run(true, SELECTED, List.of("one")))).hasSize(2)
				.allMatch(
						message -> message
								.contains("Not for these repositories")
				)
				.allMatch(message -> message.contains("\"selected\" is on"));
		assertThat(GITHUB.mode()).isEqualTo("selected");
	}

	/** GitHub may have made the switch, and then the old list applies. */
	@Test
	void aSwitchWithoutAClearAnswerGoesBackToNone() {
		GITHUB.reset("none", "three");
		GITHUB.loseNextAnswer();

		assertThat(failures(run(true, SELECTED, List.of("one")))).hasSize(2)
				.allMatch(message -> message.contains("HTTP 502"))
				.allMatch(message -> message.contains("set back to \"none\""));
		assertThat(GITHUB.allowed()).containsExactly("[three]", "none");
	}

	@Test
	void fromAllASwitchWithoutAClearAnswerSaysWhatMayApply() {
		GITHUB.reset("all", "three");
		GITHUB.loseNextAnswer();

		assertThat(failures(run(true, SELECTED, List.of("one")))).hasSize(2)
				.allMatch(
						message -> message.contains("HTTP 502")
								&& message.contains(
										"\"selected\" may be on all the same, with the list from before"
								)
				);
	}

	@Test
	void aRefusedSwitchChangesNothing() {
		GITHUB.reset("none", "three");
		GITHUB.refuseMode();

		assertThat(failures(run(true, SELECTED, List.of("one")))).hasSize(2)
				.allMatch(
						message -> message.contains("The enterprise decides")
				);
		assertThat(GITHUB.allowed()).containsOnly("none");
	}

	@Test
	void aWriteGitHubIgnoresFails() {
		GITHUB.reset("selected", "one");
		GITHUB.ignoreWrites();

		for (var enabled : List.of(ALL, SELECTED)) {
			assertThat(failures(run(true, enabled, List.of("two"))))
					.singleElement()
					.asString()
					.contains(
							"GitHub accepted the change but did not apply it"
					);
		}

		GITHUB.reset("none");
		GITHUB.ignoreWrites();
		assertThat(failures(run(true, SELECTED, List.of("two")))).hasSize(2)
				.allMatch(message -> message.contains("HTTP 409"));
	}

	@Test
	void anUnknownRepositoryStopsTheFixBeforeAnythingIsSent() {
		GITHUB.reset("none");

		assertThat(failures(run(true, SELECTED, List.of("one", "typo"))))
				.hasSize(2)
				.allMatch(
						message -> message
								.contains("no repository typo in acme")
				);
		assertThat(GITHUB.allowed()).isEmpty();
	}

	/** The list that would apply is in no config and in no report. */
	@Test
	void theSwitchWithoutAListIsNotTurnedOn() {
		CheckResult.Entry checked = run(false, SELECTED, null);

		assertThat(checked.diffs()).singleElement()
				.asString()
				.startsWith(
						GROUP + "enabled_repositories: want=selected got=all"
				)
				.contains("declare selectedRepositories");
		assertThat(checked.fixPreview()).isEmpty();
		assertThat(failures(run(true, SELECTED, null))).hasSize(1);
		assertThat(GITHUB.allowed()).isEmpty();
	}

	// ─── Fixtures ────────────────────────────────────────────────────────

	/** The text does not say which of the two settings it is about. */
	@Test
	void aPlanRefusalOverSeveralSettingsIsAFailure() {
		GITHUB.refuseLists("Upgrade to GitHub Team to use this feature");

		assertThat(failures(run(true, SELECTED, List.of("one")))).hasSize(2)
				.allMatch(message -> message.contains(": FAILED ("));
	}

	/** An empty list is no setting of its own, but the switch was made. */
	@Test
	void aPlanRefusalAfterTheSwitchIsAFailure() {
		GITHUB.refuseLists("Upgrade to GitHub Team to use this feature");

		assertThat(failures(run(true, SELECTED, List.of()))).singleElement()
				.asString()
				.contains(": FAILED (", "Upgrade to GitHub");
	}

	private static CheckResult.Entry run(
			boolean fix,
			Drifty.@Nullable ActionsEnabledRepositories enabled,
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
						.withSelfHostedRunners(
								new Drifty.SelfHostedRunners(enabled, selected)
						)
						.withManaged(
								new Drifty.OrgManaged(
										Drifty.ManageMode.ONLY,
										List.of(
												Drifty.OrgGroupName.ORG_SELF_HOSTED_RUNNERS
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

}
