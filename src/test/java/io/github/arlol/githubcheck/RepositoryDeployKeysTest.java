package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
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
import io.github.arlol.githubcheck.testsupport.DeployKeysServer;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;

/**
 * A repository's deploy keys, checked and fixed against a GitHub that keeps
 * them and takes each one once.
 */
class RepositoryDeployKeysTest {

	private static final String CI = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIAEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEB";
	/** What {@code ssh-keygen -l} says of it. */
	private static final String CI_FINGERPRINT = "SHA256:RXm/ruZ0eTzRXKwi1AQEDynB0VgHQ2ac9KPSFdf/YnA";
	private static final String BACKUP = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIAICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgIC";
	private static final String BACKUP_FINGERPRINT = "SHA256:baqJQcVDEweKmw1OiZxGooCG2MGxYtwsQQzzOstxmiA";

	/** The first key the server has. */
	private static final String CI_ORIGIN = "added 2021-10-15T06:29:16Z, by octocat, last used 2026-12-10T13:49:54Z, id 1, "
			+ CI_FINGERPRINT;

	private static final DeployKeysServer GITHUB = new DeployKeysServer();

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
	void undeclaredKeysSendNothingAndStay() throws Exception {
		GITHUB.has("ci", CI, false);

		assertThat(run(true, null).status()).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
	}

	@Test
	void anUnmanagedGroupSendsNothing() throws Exception {
		var entry = check(
				true,
				Desired.repository("widget")
						.withDeployKeys(List.of())
						.withManaged(only(Drifty.GroupName.TOPICS))
		);

		assertThat(entry.status()).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
	}

	/** GitHub drops the comment, and may hold a key with other spaces. */
	@Test
	void aKeyIsMatchedWithoutItsComment() throws Exception {
		GITHUB.has("ci", CI, true);

		var entry = run(true, List.of(key("ci", CI + " me@laptop\n")));

		assertThat(entry.status()).isEqualTo(CheckResult.Status.OK);
		assertThat(entry.fixReports()).isEmpty();
		assertThat(GITHUB.requests()).containsExactly("GET ");
	}

	@Test
	void missingKeysAreCreatedAndConverge() throws Exception {
		var declared = List
				.of(key("ci", CI + " me@laptop"), writing("backup", BACKUP));

		var checked = run(false, declared);

		assertThat(checked.diffs()).containsExactly(
				"deploy_keys.ci: missing",
				"deploy_keys.backup: missing"
		);
		assertThat(checked.fixPreview()).containsExactly("deploy_keys");
		assertThat(run(true, declared).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.keys()).containsExactly(
				"ci " + CI + " true",
				"backup " + BACKUP + " false"
		);
		assertThat(run(false, declared).diffs()).isEmpty();
	}

	/** Even by a list declared empty: a key is a grant of access. */
	@Test
	void anExtraKeyIsReportedAndNeverDeleted() throws Exception {
		GITHUB.has("old ci", CI, false);
		GITHUB.has("backup", BACKUP, true);

		var checked = run(false, List.of());

		assertThat(checked.diffs()).containsExactly(
				"deploy_keys.old ci: extra (should not exist): can write, "
						+ CI_ORIGIN,
				"deploy_keys.backup: extra (should not exist): read-only, added 2021-10-15T06:29:16Z, by octocat, no known use, id 2, "
						+ BACKUP_FINGERPRINT
		);
		assertThat(checked.fixPreview()).isEmpty();
		assertThat(failures(run(true, List.of()))).hasSize(2)
				.first()
				.asString()
				.startsWith("deploy_keys.old ci: FAILED")
				.contains(
						"does not delete a deploy key",
						"can write, " + CI_ORIGIN
				);
		assertThat(GITHUB.requests()).containsExactly("GET ", "GET ");
	}

	@Test
	void keysWithOneTitleAreToldApart() throws Exception {
		GITHUB.has("ci", CI, true);
		GITHUB.has("ci", BACKUP, true);

		assertThat(run(false, List.of(writing("ci", CI))).diffs())
				.satisfiesExactly(
						extra -> assertThat(extra).startsWith(
								"deploy_keys.ci " + BACKUP_FINGERPRINT
										+ ": extra"
						),
						differs -> assertThat(differs).isEqualTo(
								"deploy_keys.ci " + CI_FINGERPRINT
										+ ".read_only: want=false got=true"
						)
				);
	}

	@Test
	void aKeyWithoutATitleIsNamedByItsFingerprint() throws Exception {
		GITHUB.has("", CI, true);

		assertThat(run(false, List.of()).diffs()).singleElement()
				.asString()
				.startsWith("deploy_keys." + CI_FINGERPRINT + ": extra");
	}

	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	void aKeyWithOtherAccessIsReplacedAndConverges(boolean readOnly)
			throws Exception {
		GITHUB.has("ci", CI, !readOnly);
		GITHUB.has("backup", BACKUP, true);
		var declared = List.of(
				key("ci", CI).withReadOnly(readOnly),
				key("backup", BACKUP)
		);

		assertThat(run(false, declared).diffs()).containsExactly(
				"deploy_keys.ci.read_only: want=" + readOnly + " got="
						+ !readOnly
		);
		assertThat(run(true, declared).status())
				.isEqualTo(CheckResult.Status.OK);

		assertThat(GITHUB.requests()).containsExactly(
				"GET ",
				"GET ",
				"DELETE /1",
				"POST ci " + readOnly
		);
		assertThat(run(false, declared).diffs()).isEmpty();
	}

	/** Not worth the moment without access, nor the risk of losing the key. */
	@Test
	void aKeyThatOnlyHasAnotherTitleIsReported() throws Exception {
		GITHUB.has("old name", CI, true);
		var declared = List.of(key("ci", CI));

		var checked = run(false, declared);

		assertThat(checked.diffs())
				.containsExactly("deploy_keys.ci.title: want=ci got=old name");
		assertThat(checked.fixPreview()).isEmpty();
		assertThat(failures(run(true, declared))).singleElement()
				.asString()
				.contains("GitHub cannot rename a deploy key");
		assertThat(GITHUB.requests()).containsExactly("GET ", "GET ");
	}

	@Test
	void aReplacedKeyTakesTheDeclaredTitleToo() throws Exception {
		GITHUB.has("old name", CI, false);

		assertThat(run(true, List.of(key("ci", CI))).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.keys()).containsExactly("ci " + CI + " true");
	}

	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	void theOldKeyComesBackAsItWasWhenGitHubRefusesTheNewOne(boolean readOnly)
			throws Exception {
		GITHUB.has("old name", CI, !readOnly);
		GITHUB.refuse(body -> body.path("read_only").asBoolean() == readOnly);

		var entry = run(true, List.of(key("ci", CI).withReadOnly(readOnly)));

		assertThat(GITHUB.keys())
				.containsExactly("old name " + CI + " " + !readOnly);
		assertThat(failures(entry)).hasSize(2)
				.allMatch(
						message -> message.contains("HTTP 422")
								&& message.contains("GitHub refuses this one")
								&& message.contains(
										"the old key is back: "
												+ (readOnly ? "can write"
														: "read-only")
								)
				);
	}

	@Test
	void aKeyThatIsLostIsSaidToBe() throws Exception {
		GITHUB.has("ci", CI, false);
		GITHUB.refuse(_ -> true);

		var entry = run(true, List.of(key("ci", CI)));

		assertThat(GITHUB.keys()).isEmpty();
		assertThat(failures(entry)).singleElement()
				.asString()
				.startsWith("deploy_keys.ci.read_only: FAILED")
				.contains(
						"GitHub refuses this one",
						"could not be put back",
						"the repository no longer has this key, which was: can write, "
								+ CI_ORIGIN
				);
	}

	/** An answer that got lost: the key is there all the same. */
	/** By then the old one is deleted, whatever GitHub's text is about. */
	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	void aPlanRefusalAfterTheDeleteIsAFailure(boolean lost) throws Exception {
		GITHUB.has("ci", CI, false);
		GITHUB.refuse(
				body -> lost || body.path("read_only").asBoolean(),
				"Upgrade to GitHub Team to use this feature"
		);

		assertThat(failures(run(true, List.of(key("ci", CI))))).singleElement()
				.asString()
				.startsWith("deploy_keys.ci.read_only: FAILED (")
				.contains(
						"Upgrade to GitHub",
						lost ? "could not be put back" : "the old key is back"
				);
	}

	/** Nothing has changed by then, and the text is about this one alone. */
	@Test
	void aPlanRefusalOfAMissingKeyIsUnavailable() throws Exception {
		GITHUB.refuse(_ -> true, "Upgrade to GitHub Team to use this feature");

		assertThat(failures(run(true, List.of(key("ci", CI))))).singleElement()
				.asString()
				.startsWith("deploy_keys.ci: UNAVAILABLE (");
	}

	@Test
	void aFailedCreateThatWorkedIsFixed() throws Exception {
		GITHUB.has("ci", CI, false);
		GITHUB.refuse(_ -> true);
		GITHUB.afterRefusal(() -> GITHUB.has("ci", CI, true));

		assertThat(run(true, List.of(key("ci", CI))).status())
				.isEqualTo(CheckResult.Status.OK);
	}

	@Test
	void aFailureNobodyCanLookIntoSaysSo() throws Exception {
		GITHUB.has("ci", CI, false);
		GITHUB.refuse(_ -> true);
		GITHUB.afterRefusal(() -> GITHUB.answerListWith(502));

		assertThat(failures(run(true, List.of(key("ci", CI))))).singleElement()
				.asString()
				.contains(
						"GitHub refuses this one",
						"what GitHub has now could not be read (HTTP 502"
				);
	}

	@Test
	void aRefusedDeleteCreatesNothing() throws Exception {
		GITHUB.has("ci", CI, false);
		GITHUB.answerDeleteWith(403);

		assertThat(failures(run(true, List.of(key("ci", CI))))).singleElement()
				.asString()
				.contains(
						"HTTP 403 deleting deploy key 1",
						"GitHub now has: can write"
				);
		assertThat(GITHUB.requests())
				.containsExactly("GET ", "DELETE /1", "GET ");
	}

	/** The old one is gone all the same, so GitHub takes the new one. */
	@Test
	void aFailedDeleteThatWorkedIsFollowedByTheCreate() throws Exception {
		GITHUB.has("ci", CI, false);
		GITHUB.answerDeleteWith(502);
		GITHUB.afterRefusal(() -> GITHUB.lose("ci"));

		assertThat(run(true, List.of(key("ci", CI))).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.keys()).containsExactly("ci " + CI + " true");
	}

	/** GitHub creates a key that can write when the request does not say. */
	@Test
	void aNewKeyThatCanWriteAgainstTheConfigIsDeletedAgain() throws Exception {
		GITHUB.keep(body -> body.put("read_only", false));

		assertThat(failures(run(true, List.of(key("ci", CI))))).singleElement()
				.asString()
				.contains("a key that can write", "deleted it again");
		assertThat(GITHUB.keys()).isEmpty();
	}

	@Test
	void aNewKeyThatCanWriteAndCannotBeDeletedIsNamed() throws Exception {
		GITHUB.keep(body -> body.put("read_only", false));
		GITHUB.answerDeleteWith(502);

		assertThat(failures(run(true, List.of(key("ci", CI))))).singleElement()
				.asString()
				.contains("delete it by hand", "HTTP 502", "id 1");
	}

	@Test
	void aTitleGitHubKeepsDifferentlyIsNotReportedAsFixed() throws Exception {
		GITHUB.keep(body -> body.put("title", "c i"));

		assertThat(failures(run(true, List.of(key("ci", CI))))).singleElement()
				.asString()
				.contains("did not apply it: it now has \"c i\", read-only");
	}

	/** One key of the two is in another repository, say. */
	@Test
	void aRefusedNewKeyIsFailedAndTheNextOneIsStillCreated() throws Exception {
		GITHUB.refuse(body -> body.path("title").asText().equals("ci"));

		assertThat(
				failures(
						run(true, List.of(key("ci", CI), key("backup", BACKUP)))
				)
		).singleElement()
				.asString()
				.startsWith("deploy_keys.ci: FAILED")
				.contains("HTTP 422", "GitHub refuses this one");
		assertThat(GITHUB.keys()).containsExactly("backup " + BACKUP + " true");
	}

	@Test
	void anOrganizationWithoutDeployKeysRefusesANewOneWithItsReason()
			throws Exception {
		GITHUB.disable();

		assertThat(failures(run(true, List.of(key("ci", CI))))).singleElement()
				.asString()
				.contains("Deploy keys are disabled for this repository");
	}

	/** One that is there and gives no access is not what was asked for. */
	@Test
	void aNewKeyThatGitHubSwitchesOffIsNotFixed() throws Exception {
		GITHUB.keep(body -> body.put("enabled", false));

		assertThat(failures(run(true, List.of(key("ci", CI))))).singleElement()
				.asString()
				.contains(
						"GitHub accepted the change but did not apply it",
						"disabled by the organization or its enterprise"
				);
	}

	/** GitHub would delete the key and then take neither it nor the new one. */
	@Test
	void aKeyTheOrganizationHasSwitchedOffIsReportedAndLeftAlone()
			throws Exception {
		GITHUB.disable();
		GITHUB.has("ci", CI, false);
		GITHUB.has("backup", BACKUP, true);
		var declared = List.of(key("ci", CI));

		var checked = run(false, declared);

		assertThat(checked.diffs()).satisfiesExactly(
				extra -> assertThat(extra)
						.startsWith("deploy_keys.backup: extra")
						.contains(
								"read-only, disabled by the organization or its enterprise"
						),
				off -> assertThat(off).isEqualTo(
						"deploy_keys.ci: want=read-only unavailable: the organization or its enterprise has disabled deploy keys, so none gives access"
				),
				differs -> assertThat(differs).isEqualTo(
						"deploy_keys.ci.read_only: want=true got=false"
				)
		);
		assertThat(checked.fixPreview()).isEmpty();
		assertThat(failures(run(true, declared))).hasSize(3);
		assertThat(GITHUB.requests()).containsExactly("GET ", "GET ");
	}

	/** Every check would report such keys, whatever the file declared. */
	@Test
	void anExportLeavesKeysThatAreSwitchedOffUnmanaged() throws Exception {
		GITHUB.disable();
		GITHUB.has("ci", CI, true);
		var failures = FetchFailures.collecting();

		var state = new RepositoryStateReader(client(), failures).fetchState(
				new RepoRef("acme", "widget"),
				ManagedGroups.of(only(Drifty.GroupName.DEPLOY_KEYS)),
				false,
				Set.of(),
				false,
				OptInReads.ALL
		);

		assertThat(state.deployKeys()).hasSize(1);
		assertThat(failures.failures()).singleElement().satisfies(failure -> {
			assertThat(failure.group()).isEqualTo("deploy_keys");
			assertThat(failure.reason()).contains("has disabled deploy keys");
			assertThat(failure.partly()).isTrue();
		});
	}

	/** Only a repository's administrators may read its keys. */
	@ParameterizedTest
	@ValueSource(ints = { 403, 404 })
	void aTokenThatMayNotReadThemEndsTheRepositorysCheck(int status)
			throws Exception {
		GITHUB.answerListWith(status);

		var entry = check(
				true,
				Desired.repository("widget")
						.withDeployKeys(List.of(key("ci", CI)))
						.withManaged(only(Drifty.GroupName.DEPLOY_KEYS))
		);

		assertThat(entry.error())
				.contains("HTTP " + status + " for deploy keys on acme/widget");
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
						.withDeployKeys(List.of(key("ci", CI)))
		);

		assertThat(entry.status()).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
	}

	private static Drifty.DeployKey key(String title, String key) {
		return Desired.deployKey(title, key);
	}

	private static Drifty.DeployKey writing(String title, String key) {
		return key(title, key).withReadOnly(false);
	}

	private static Drifty.Managed only(Drifty.GroupName group) {
		return new Drifty.Managed(Drifty.ManageMode.ONLY, List.of(group));
	}

	/** One run over this group alone. */
	private static CheckResult.Entry run(
			boolean fix,
			List<Drifty.DeployKey> keys
	) throws Exception {
		CheckResult.Entry entry = check(
				fix,
				Desired.repository("widget")
						.withDeployKeys(keys)
						.withManaged(only(Drifty.GroupName.DEPLOY_KEYS))
		);
		assertThat(entry.error()).isNull();
		return entry;
	}

	private static GitHubClient client() {
		return new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token"
		);
	}

	private static CheckResult.Entry check(
			boolean fix,
			Drifty.Repository desired
	) throws Exception {
		var client = client();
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

	/** The schema refuses such a title, so the file would not load. */
	@ParameterizedTest
	@ValueSource(strings = { " ", "a\nb" })
	void anExportNotesATitleNoConfigCanDeclare(String title) throws Exception {
		GITHUB.has(title, CI, true);
		var failures = FetchFailures.collecting();

		var state = new RepositoryStateReader(client(), failures).fetchState(
				new RepoRef("acme", "widget"),
				ManagedGroups.of(only(Drifty.GroupName.DEPLOY_KEYS)),
				false,
				Set.of(),
				false,
				OptInReads.ALL
		);

		assertThat(state.deployKeys()).isNull();
		assertThat(failures.failures()).singleElement()
				.satisfies(
						failure -> assertThat(failure.reason())
								.contains("cannot declare the title")
				);
	}

}
