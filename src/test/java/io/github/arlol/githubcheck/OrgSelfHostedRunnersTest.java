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
import org.junit.jupiter.params.provider.EnumSource;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.SelfHostedRunnersServer;
import io.github.arlol.githubcheck.testsupport.SelfHostedRunnersServer.EarlyList;

/** Who may have runners of their own, also while a fix is under way. */
class OrgSelfHostedRunnersTest {

	private static final String GROUP = "org_self_hosted_runners.";

	private static final SelfHostedRunnersServer GITHUB = new SelfHostedRunnersServer();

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
	void aListWithoutItsSwitchIsReportedAndLeftAlone() {
		CheckResult.Entry entry = run(true, null, List.of("one"));

		assertThat(entry.diffs()).containsExactly(
				GROUP + "selected_repositories: applies only under \"selected\", and GitHub has \"all\": declare enabledRepositories = \"selected\""
		);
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

	/** Nobody sees what is stored, and it applies with the switch. */
	@Test
	void theListIsWrittenBeforeTheSwitch() {
		GITHUB.reset("none", "three");

		assertThat(run(false, SELECTED, List.of("one")).diffs())
				.containsExactly(
						GROUP + "enabled_repositories: want=selected got=none",
						GROUP + "selected_repositories missing: [one]"
				);
		assertThat(run(true, SELECTED, List.of("one")).fixReports()).hasSize(2)
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.allowed()).containsExactly("none", "[one]");
	}

	/** One run, although a check has no list to compare the empty one with. */
	@ParameterizedTest
	@EnumSource(EarlyList.class)
	void anEmptyListIsWrittenWithTheSwitchToo(EarlyList early) {
		GITHUB.reset("all", "three");
		GITHUB.early(early);

		assertThat(run(true, SELECTED, List.of()).fixReports())
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.allowed().getLast()).isEqualTo("[]");
		assertThat(run(false, SELECTED, List.of()).diffs()).isEmpty();
	}

	/** All repositories could have runners before, so this opens nothing. */
	@Test
	void fromAllTheSwitchGoesFirstWhereGitHubWantsThat() {
		GITHUB.reset("all", "three");
		GITHUB.early(EarlyList.REFUSED);

		assertThat(run(true, SELECTED, List.of("one")).fixReports())
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.allowed()).containsExactly("all", "[three]", "[one]");
	}

	@Test
	void fromNoneTheSwitchNeverGoesFirst() {
		GITHUB.reset("none", "three");
		GITHUB.early(EarlyList.REFUSED);

		CheckResult.Entry entry = run(true, SELECTED, List.of("one"));

		assertThat(failures(entry)).hasSize(2)
				.allMatch(message -> message.contains("Turn it on by hand"))
				.allMatch(
						message -> message
								.contains("Not for these repositories")
				);
		assertThat(GITHUB.allowed()).containsExactly("none");
	}

	/** Accepted is not applied: the switch then brings back the old list. */
	@Test
	void anIgnoredEarlyListIsWrittenAgain() {
		GITHUB.reset("none", "three");
		GITHUB.early(EarlyList.IGNORED);

		assertThat(run(true, SELECTED, List.of("one")).fixReports())
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.allowed())
				.containsExactly("none", "[three]", "[one]");
	}

	/** The one case where the stored list applies for a moment. */
	@Test
	void theSwitchGoesBackToNoneWhereTheListDoesNotFollow() {
		GITHUB.reset("none", "three");
		GITHUB.early(EarlyList.IGNORED);
		GITHUB.refuseListsOnceOn();

		assertThat(failures(run(true, SELECTED, List.of("one")))).hasSize(2)
				.allMatch(message -> message.contains("set back to \"none\""));
		assertThat(GITHUB.mode()).isEqualTo("none");
	}

	@Test
	void fromAllARefusedListLeavesTheStricterStoredOne() {
		GITHUB.reset("all", "three");
		GITHUB.refuseLists();

		assertThat(failures(run(true, SELECTED, List.of("one")))).hasSize(2)
				.allMatch(
						message -> message
								.contains("Not for these repositories")
				);
		assertThat(GITHUB.mode()).isEqualTo("selected");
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
				.allMatch(message -> message.contains("still reports none"));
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
