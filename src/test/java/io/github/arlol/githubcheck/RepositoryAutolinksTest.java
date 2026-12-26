package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.drift.ManagedGroups;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.AutolinksServer;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;

/**
 * A repository's autolinks, checked and fixed against a GitHub that keeps them
 * and allows one per prefix.
 */
class RepositoryAutolinksTest {

	private static final String JIRA = "https://jira.example.com/browse/JIRA-<num>";
	private static final String OLD = "https://old.example.com/<num>";

	private static final AutolinksServer GITHUB = new AutolinksServer();

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(GITHUB))
			.build();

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

	@Test
	void undeclaredAutolinksSendNothingAndStay() throws Exception {
		GITHUB.has("JIRA-", JIRA, true);

		assertThat(run(true, null).status()).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
	}

	@Test
	void anUnmanagedGroupSendsNothing() throws Exception {
		GITHUB.has("JIRA-", JIRA, true);

		var entry = check(
				true,
				Desired.repository("widget")
						.withAutolinks(Map.of())
						.withManaged(only(Drifty.GroupName.TOPICS))
		);

		assertThat(entry.status()).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
	}

	@Test
	void aMissingAutolinkIsCreatedAndConverges() throws Exception {
		var declared = Map.of("JIRA-", link(JIRA), "BUG-", link(OLD, false));

		var checked = run(false, declared);

		assertThat(checked.diffs()).containsExactly(
				"autolinks.BUG-: missing",
				"autolinks.JIRA-: missing"
		);
		assertThat(checked.fixPreview()).containsExactly("autolinks");
		assertThat(run(true, declared).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.links()).containsExactlyInAnyOrder(
				"JIRA- " + JIRA + " true",
				"BUG- " + OLD + " false"
		);
		assertThat(run(false, declared).diffs()).isEmpty();
	}

	@Test
	void anEmptyDeclarationDeletesEveryAutolink() throws Exception {
		GITHUB.has("JIRA-", JIRA, true);
		GITHUB.has("BUG-", OLD, false);

		assertThat(run(false, Map.of()).diffs()).containsExactly(
				"autolinks.JIRA-: extra (should not exist): " + JIRA
						+ ", alphanumeric",
				"autolinks.BUG-: extra (should not exist): " + OLD + ", numeric"
		);
		var fixed = run(true, Map.of());
		assertThat(fixed.status()).isEqualTo(CheckResult.Status.OK);
		assertThat(fixed.fixReports())
				.extracting(CheckResult.FixReport::message)
				.containsExactly(
						"autolinks.JIRA-: FIXED (deleted " + JIRA
								+ ", alphanumeric)",
						"autolinks.BUG-: FIXED (deleted " + OLD + ", numeric)"
				);
		assertThat(GITHUB.links()).isEmpty();
	}

	/** The answer may be all that failed, and then the autolink is gone. */
	@Test
	void anExtraAutolinkWhoseDeleteFailsIsNamedWithItsAddress()
			throws Exception {
		GITHUB.has("BUG-", OLD, false);
		GITHUB.answerDeleteWith(502);

		assertThat(failures(run(true, Map.of()))).singleElement()
				.asString()
				.startsWith("autolinks.BUG-: FAILED")
				.contains("HTTP 502", "it was " + OLD + ", numeric");
	}

	@Test
	void aDifferingAutolinkIsReplacedAndTheOthersAreLeftAlone()
			throws Exception {
		GITHUB.has("JIRA-", OLD, false);
		GITHUB.has("BUG-", OLD, false);
		var declared = Map.of("JIRA-", link(JIRA), "BUG-", link(OLD, false));

		assertThat(run(false, declared).diffs()).containsExactly(
				"autolinks.JIRA-.url_template: want=" + JIRA + " got=" + OLD,
				"autolinks.JIRA-.alphanumeric: want=true got=false"
		);
		assertThat(run(true, declared).status())
				.isEqualTo(CheckResult.Status.OK);

		assertThat(GITHUB.requests())
				.containsExactly("GET ", "GET ", "DELETE /1", "POST JIRA-");
		assertThat(run(false, declared).diffs()).isEmpty();
	}

	/** GitHub refuses the new prefix for as long as it has the old one. */
	@ParameterizedTest
	@ValueSource(strings = { "TICK", "TICKET-A" })
	void anExtraAutolinkMakesRoomForAnOverlappingOne(String extra)
			throws Exception {
		GITHUB.has(extra, OLD, true);

		assertThat(run(true, Map.of("TICKET", link(JIRA))).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.links()).containsExactly("TICKET " + JIRA + " true");
	}

	/** GitHub holds some from before it refused them. */
	@Test
	void anExtraAutolinkNoConfigCanDeclareStays() throws Exception {
		GITHUB.has("TICK2", OLD, true);
		GITHUB.has("JIRA-", OLD, true);
		GITHUB.has("jira-x", OLD, true);
		GITHUB.has("BUG-", OLD, true);

		assertThat(run(false, Map.of()).diffs()).hasSize(4)
				.contains(
						"autolinks.TICK2: extra (should not exist): " + OLD
								+ ", alphanumeric"
				);
		assertThat(run(false, Map.of()).fixPreview())
				.containsExactly("autolinks");
		var overlap = "a config cannot declare the prefixes JIRA- and jira-x, which overlap, so drifty could not bring this autolink back";
		assertThat(failures(run(true, Map.of()))).containsExactly(
				"autolinks.TICK2: FAILED (a config cannot declare the prefix TICK2, which ends in a digit, so drifty could not bring this autolink back)",
				"autolinks.JIRA-: FAILED (" + overlap + ")",
				"autolinks.jira-x: FAILED (" + overlap + ")"
		);
		assertThat(GITHUB.links()).containsExactly(
				"TICK2 " + OLD + " true",
				"JIRA- " + OLD + " true",
				"jira-x " + OLD + " true"
		);
	}

	/** The schema takes them, so an export writes them, but GitHub does not. */
	@ParameterizedTest
	@ValueSource(strings = { "-JIRA-", "1JIRA-", "JIRA ", "JIRA!", "J\u00c9-" })
	void anAutolinkWhosePrefixGitHubNoLongerTakesStays(String prefix)
			throws Exception {
		GITHUB.has(prefix, OLD, true);
		String reason = "GitHub takes no new autolink with the prefix "
				+ prefix;

		assertThat(failures(run(true, Map.of()))).singleElement()
				.asString()
				.startsWith("autolinks." + prefix + ": FAILED (" + reason);
		assertThat(failures(run(true, Map.of(prefix, link(JIRA)))))
				.singleElement()
				.asString()
				.startsWith(
						"autolinks." + prefix + ".url_template: FAILED ("
								+ reason
				);
		assertThat(GITHUB.links())
				.containsExactly(prefix + " " + OLD + " true");
	}

	/** Every character GitHub takes. */
	@Test
	void anAutolinkWithAnUnusualPrefixIsStillDeleted() throws Exception {
		GITHUB.has("a1.-_+=:/#", OLD, true);

		assertThat(run(true, Map.of()).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.links()).isEmpty();
	}

	/** Once deleted, neither the new one nor the old one would get in. */
	@Test
	void anAutolinkBesideAnOverlappingOneIsNotReplaced() throws Exception {
		GITHUB.has("JIRA-", OLD, true);
		GITHUB.has("jira-x", OLD, true);

		assertThat(failures(run(true, Map.of("JIRA-", link(JIRA))))).hasSize(2)
				.allMatch(message -> message.contains("which overlap"));
		assertThat(GITHUB.links()).containsExactly(
				"JIRA- " + OLD + " true",
				"jira-x " + OLD + " true"
		);
	}

	@Test
	void anExportNotesAnAutolinkNoConfigCanDeclare() throws Exception {
		GITHUB.has("TICK2", OLD, true);
		var failures = FetchFailures.collecting();

		var state = new RepositoryStateReader(
				new GitHubClient(
						wm.getRuntimeInfo().getHttpBaseUrl(),
						"test-token"
				),
				failures
		).fetchState(
				new RepoRef("acme", "widget"),
				ManagedGroups.of(only(Drifty.GroupName.AUTOLINKS)),
				false,
				Set.of(),
				false,
				OptInReads.ALL
		);

		assertThat(state.autolinks()).isNull();
		assertThat(failures.failures()).singleElement()
				.satisfies(
						failure -> assertThat(failure.reason())
								.contains("cannot declare the prefix TICK2")
				);
	}

	/** Whether GitHub tells such prefixes apart is not documented. */
	@Test
	void aPrefixInAnotherCaseIsAnotherAutolink() throws Exception {
		GITHUB.has("jira-", JIRA, true);
		var declared = Map.of("JIRA-", link(JIRA));

		assertThat(run(false, declared).diffs()).containsExactly(
				"autolinks.jira-: extra (should not exist): " + JIRA
						+ ", alphanumeric",
				"autolinks.JIRA-: missing"
		);
		run(true, declared);
		assertThat(GITHUB.requests())
				.endsWith("GET ", "DELETE /1", "POST JIRA-");
	}

	@Test
	void theOldAutolinkComesBackWhenGitHubRefusesTheNewOne() throws Exception {
		GITHUB.has("JIRA-", OLD, false);
		GITHUB.refuse(body -> body.path("url_template").asText().equals(JIRA));

		var entry = run(true, Map.of("JIRA-", link(JIRA)));

		assertThat(GITHUB.links()).containsExactly("JIRA- " + OLD + " false");
		assertThat(failures(entry)).hasSize(2)
				.allMatch(
						message -> message.contains("HTTP 422")
								&& message.contains("GitHub refuses this one")
								&& message.contains(
										"the old autolink is back: " + OLD
												+ ", numeric"
								)
				);
	}

	@Test
	void anAutolinkThatIsLostIsSaidToBe() throws Exception {
		GITHUB.has("JIRA-", OLD, true);
		GITHUB.refuse(_ -> true);

		var entry = run(true, Map.of("JIRA-", link(JIRA)));

		assertThat(GITHUB.links()).isEmpty();
		assertThat(failures(entry)).singleElement()
				.asString()
				.startsWith("autolinks.JIRA-.url_template: FAILED")
				.contains(
						"GitHub refuses this one",
						"could not be put back",
						"GitHub now has no autolink for JIRA-",
						"it was " + OLD + ", alphanumeric"
				);
	}

	/** By then the old one is deleted, whatever GitHub's text is about. */
	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	void aPlanRefusalAfterTheDeleteIsAFailure(boolean lost) throws Exception {
		GITHUB.has("JIRA-", OLD, true);
		GITHUB.refuse(
				body -> lost || body.path("url_template").asText().equals(JIRA),
				"Upgrade to GitHub Pro to use this feature"
		);

		assertThat(failures(run(true, Map.of("JIRA-", link(JIRA)))))
				.singleElement()
				.asString()
				.startsWith("autolinks.JIRA-.url_template: FAILED (")
				.contains(
						"Upgrade to GitHub Pro",
						lost ? "could not be put back"
								: "the old autolink is back"
				);
	}

	/** Nothing has changed by then, and the text is about this one alone. */
	@Test
	void aPlanRefusalOfAMissingAutolinkIsUnavailable() throws Exception {
		GITHUB.refuse(_ -> true, "Upgrade to GitHub Pro to use this feature");

		assertThat(failures(run(true, Map.of("JIRA-", link(JIRA)))))
				.singleElement()
				.asString()
				.startsWith("autolinks.JIRA-: UNAVAILABLE (");
	}

	@Test
	void anAutolinkSomebodyElseCreatedMeanwhileIsNamed() throws Exception {
		GITHUB.has("JIRA-", OLD, true);
		GITHUB.refuse(_ -> true);
		String theirs = "https://theirs.example.com/<num>";
		GITHUB.afterRefusal(() -> {
			GITHUB.afterRefusal(() -> {
			});
			GITHUB.has("JIRA-", theirs, false);
		});

		assertThat(failures(run(true, Map.of("JIRA-", link(JIRA)))))
				.singleElement()
				.asString()
				.contains("GitHub now has " + theirs + ", numeric");
	}

	/** An answer that got lost: the autolink is there all the same. */
	@Test
	void aFailedCreateThatWorkedIsFixed() throws Exception {
		GITHUB.has("JIRA-", OLD, true);
		GITHUB.refuse(_ -> true);
		GITHUB.afterRefusal(() -> {
			GITHUB.afterRefusal(() -> {
			});
			GITHUB.has("JIRA-", JIRA, true);
		});

		assertThat(run(true, Map.of("JIRA-", link(JIRA))).status())
				.isEqualTo(CheckResult.Status.OK);
	}

	@Test
	void aFailureNobodyCanLookIntoSaysSo() throws Exception {
		GITHUB.has("JIRA-", OLD, true);
		GITHUB.refuse(_ -> true);
		GITHUB.afterRefusal(() -> GITHUB.answerListWith(502));

		assertThat(failures(run(true, Map.of("JIRA-", link(JIRA)))))
				.singleElement()
				.asString()
				.contains(
						"GitHub refuses this one",
						"what GitHub has now could not be read",
						"it was " + OLD + ", alphanumeric"
				);
	}

	@Test
	void aRefusedDeleteCreatesNothing() throws Exception {
		GITHUB.has("JIRA-", OLD, true);
		GITHUB.answerDeleteWith(403);

		assertThat(failures(run(true, Map.of("JIRA-", link(JIRA)))))
				.singleElement()
				.asString()
				.contains(
						"HTTP 403 deleting autolink 1",
						"Not deleted",
						"GitHub now has " + OLD + ", alphanumeric"
				);
		assertThat(GITHUB.requests())
				.containsExactly("GET ", "DELETE /1", "GET ");
	}

	/** The old one is gone all the same, so there is room for the new one. */
	@Test
	void aFailedDeleteThatWorkedIsFollowedByTheCreate() throws Exception {
		GITHUB.has("JIRA-", OLD, true);
		GITHUB.answerDeleteWith(502);
		GITHUB.afterRefusal(() -> GITHUB.lose("JIRA-"));

		assertThat(run(true, Map.of("JIRA-", link(JIRA))).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.links()).containsExactly("JIRA- " + JIRA + " true");
		assertThat(GITHUB.requests())
				.containsExactly("GET ", "DELETE /1", "GET ", "POST JIRA-");
	}

	@Test
	void theOldAutolinkAlsoComesBackAfterAFailedDeleteThatWorked()
			throws Exception {
		GITHUB.has("JIRA-", OLD, true);
		GITHUB.answerDeleteWith(502);
		GITHUB.afterRefusal(() -> GITHUB.lose("JIRA-"));
		GITHUB.refuse(body -> body.path("url_template").asText().equals(JIRA));

		assertThat(failures(run(true, Map.of("JIRA-", link(JIRA)))))
				.singleElement()
				.asString()
				.contains("HTTP 422", "the old autolink is back: " + OLD);
		assertThat(GITHUB.links()).containsExactly("JIRA- " + OLD + " true");
	}

	@Test
	void aFailedDeleteAfterWhichSomebodyElseSetTheAutolinkCreatesNothing()
			throws Exception {
		GITHUB.has("JIRA-", OLD, true);
		GITHUB.answerDeleteWith(502);
		String theirs = "https://theirs.example.com/<num>";
		GITHUB.afterRefusal(() -> {
			GITHUB.lose("JIRA-");
			GITHUB.has("JIRA-", theirs, false);
		});

		assertThat(failures(run(true, Map.of("JIRA-", link(JIRA)))))
				.singleElement()
				.asString()
				.contains("HTTP 502", "GitHub now has " + theirs + ", numeric");
		assertThat(GITHUB.links())
				.containsExactly("JIRA- " + theirs + " false");
	}

	@Test
	void aFailedDeleteNobodyCanLookIntoCreatesNothing() throws Exception {
		GITHUB.has("JIRA-", OLD, true);
		GITHUB.answerDeleteWith(502);
		GITHUB.afterRefusal(() -> GITHUB.answerListWith(503));

		assertThat(failures(run(true, Map.of("JIRA-", link(JIRA)))))
				.singleElement()
				.asString()
				.contains(
						"HTTP 502",
						"what GitHub has now could not be read (HTTP 503",
						"it was " + OLD + ", alphanumeric"
				);
		assertThat(GITHUB.requests())
				.containsExactly("GET ", "DELETE /1", "GET ");
	}

	@Test
	void aRefusedNewAutolinkIsFailedAndTheNextOneIsStillCreated()
			throws Exception {
		GITHUB.refuse(body -> body.path("key_prefix").asText().equals("BUG-"));

		assertThat(
				failures(
						run(
								true,
								Map.of("BUG-", link(OLD), "JIRA-", link(JIRA))
						)
				)
		).singleElement()
				.asString()
				.startsWith("autolinks.BUG-: FAILED")
				.contains("HTTP 422", "GitHub refuses this one");
		assertThat(GITHUB.links()).containsExactly("JIRA- " + JIRA + " true");
	}

	@Test
	void aTemplateGitHubKeepsDifferentlyIsNotReportedAsFixed()
			throws Exception {
		GITHUB.keep(body -> body.put("url_template", OLD));

		assertThat(
				failures(run(true, Map.of("JIRA-", link(JIRA))))
		).containsExactly(
				"autolinks.JIRA-: FAILED (GitHub accepted the change but did not apply it: it still reports "
						+ OLD + ", alphanumeric)"
		);
	}

	/** Only a repository's administrators may read its autolinks. */
	@ParameterizedTest
	@ValueSource(ints = { 403, 404 })
	void aTokenThatMayNotReadThemEndsTheRepositorysCheck(int status)
			throws Exception {
		GITHUB.answerListWith(status);

		var entry = check(
				true,
				Desired.repository("widget")
						.withAutolinks(Map.of("JIRA-", link(JIRA)))
						.withManaged(only(Drifty.GroupName.AUTOLINKS))
		);

		assertThat(entry.error())
				.contains("HTTP " + status + " for autolinks on acme/widget");
		assertThat(GITHUB.requests()).containsExactly("GET ");
	}

	@Test
	void anArchivedRepositorySendsNothing() throws Exception {
		wm.stubFor(get(urlPathEqualTo("/orgs/acme/repos")).willReturn(okJson("""
				[{"name": "widget", "archived": true, "visibility": "public"}]
				""")));

		var entry = check(
				true,
				Desired.repository("widget")
						.withArchived(true)
						.withAutolinks(Map.of("JIRA-", link(JIRA)))
		);

		assertThat(entry.status()).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
	}

	private static Drifty.Autolink link(String urlTemplate) {
		return Desired.autolink(urlTemplate);
	}

	private static Drifty.Autolink link(
			String urlTemplate,
			boolean alphanumeric
	) {
		return link(urlTemplate).withAlphanumeric(alphanumeric);
	}

	private static Drifty.Managed only(Drifty.GroupName group) {
		return new Drifty.Managed(Drifty.ManageMode.ONLY, List.of(group));
	}

	/** One run over this group alone. */
	private static CheckResult.Entry run(
			boolean fix,
			Map<String, Drifty.Autolink> autolinks
	) throws Exception {
		CheckResult.Entry entry = check(
				fix,
				Desired.repository("widget")
						.withAutolinks(autolinks)
						.withManaged(only(Drifty.GroupName.AUTOLINKS))
		);
		assertThat(entry.error()).isNull();
		return entry;
	}

	private static CheckResult.Entry check(
			boolean fix,
			Drifty.Repository desired
	) throws Exception {
		var client = new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token"
		);
		List<CheckResult.Entry> entries = new RepositoryChecker(client, fix)
				.check(
						"acme",
						client.listOrgRepos("acme").orElseThrow(),
						List.of(desired)
				);
		assertThat(entries).hasSize(1);
		return entries.getFirst();
	}

	private static List<String> failures(CheckResult.Entry entry) {
		return entry.fixReports()
				.stream()
				.filter(report -> !report.fixed())
				.map(CheckResult.FixReport::message)
				.toList();
	}

}
