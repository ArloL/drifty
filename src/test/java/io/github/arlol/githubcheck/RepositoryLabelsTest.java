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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.LabelsServer;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.PatchResponse;

/**
 * A repository's labels, checked and fixed against a GitHub that keeps them.
 */
class RepositoryLabelsTest {

	private static final LabelsServer GITHUB = new LabelsServer();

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
	void undeclaredLabelsSendNothing() throws Exception {
		GITHUB.has("bug", "ff0000", null);

		assertThat(run(true, null).status()).isEqualTo(CheckResult.Status.OK);
		assertThat(run(true, Map.of()).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
	}

	@Test
	void anUnmanagedGroupSendsNothing() throws Exception {
		var entry = check(
				true,
				Desired.repository("widget")
						.withLabels(Map.of("bug", label()))
						.withManaged(only(Drifty.GroupName.TOPICS))
		);

		assertThat(entry.status()).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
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
						.withLabels(Map.of("bug", label()))
		);

		assertThat(entry.status()).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
	}

	@Test
	void aMissingLabelIsCreatedAndTheOthersAreLeftAlone() throws Exception {
		GITHUB.has("dependencies", "0366d6", "By Dependabot");
		var declared = Map.of(
				"kind/bug",
				label("#D73A4A", "Broken"),
				"needs triage",
				label()
		);

		var checked = run(false, declared);

		assertThat(checked.diffs()).containsExactly(
				"labels.kind/bug: missing",
				"labels.needs triage: missing"
		);
		assertThat(checked.fixPreview()).containsExactly("labels");
		assertThat(run(true, declared).status())
				.isEqualTo(CheckResult.Status.OK);
		// GitHub picks what the config leaves unset.
		assertThat(GITHUB.requests()).endsWith(
				"POST {\"name\":\"kind/bug\",\"color\":\"d73a4a\",\"description\":\"Broken\"}",
				"POST {\"name\":\"needs triage\"}"
		);
		assertThat(GITHUB.labels()).containsExactly(
				"dependencies 0366d6 By Dependabot",
				"kind/bug d73a4a Broken",
				"needs triage ededed null"
		);
		assertThat(run(false, declared).diffs()).isEmpty();
	}

	@Test
	void onlyTheDriftedFieldIsSent() throws Exception {
		GITHUB.has("bug", "ff0000", "Broken");
		var declared = Map.of("bug", label("d73a4a", "Broken"));

		assertThat(run(false, declared).diffs())
				.containsExactly("labels.bug.color: want=d73a4a got=ff0000");
		assertThat(run(true, declared).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests())
				.endsWith("PATCH bug {\"color\":\"d73a4a\"}");
		assertThat(run(false, declared).diffs()).isEmpty();
	}

	@Test
	void whatTheConfigLeavesUnsetIsNotCompared() throws Exception {
		GITHUB.hasArchived("bug");

		assertThat(run(true, Map.of("bug", label())).diffs()).isEmpty();
		assertThat(GITHUB.requests()).containsExactly("GET");
	}

	@ParameterizedTest
	@ValueSource(strings = { "d73a4a", "D73A4A", "#d73a4a", "#D73A4A" })
	void aColorInAnotherSpellingIsNoDrift(String color) throws Exception {
		GITHUB.has("bug", "d73a4a", null);
		GITHUB.has("old", "D73A4A", null);

		assertThat(
				run(
						false,
						Map.of(
								"bug",
								label().withColor(color),
								"old",
								label().withColor(color)
						)
				).diffs()
		).isEmpty();
	}

	@Test
	void anEmptyDescriptionIsNoneAndRemovesTheOneThereIs() throws Exception {
		GITHUB.has("bug", "d73a4a", "Broken");
		GITHUB.has("null", "d73a4a", null);
		GITHUB.has("empty", "d73a4a", "");
		var none = label().withDescription("");
		var declared = Map.of("bug", none, "null", none, "empty", none);

		assertThat(run(false, declared).diffs())
				.containsExactly("labels.bug.description: want= got=Broken");
		assertThat(run(true, declared).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests())
				.endsWith("PATCH bug {\"description\":\"\"}");
	}

	/** Renamed, not replaced: the label stays on its issues. */
	@Test
	void aNameInAnotherCaseIsRenamed() throws Exception {
		GITHUB.has("Bug", "d73a4a", null);
		var declared = Map.of("bug", label().withColor("d73a4a"));

		assertThat(run(false, declared).diffs())
				.containsExactly("labels.bug.name: want=bug got=Bug");
		assertThat(run(true, declared).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests())
				.endsWith("PATCH Bug {\"new_name\":\"bug\"}");
		assertThat(run(false, declared).diffs()).isEmpty();
	}

	/**
	 * GitHub folds É, but keeps the dotless ı and the dotted İ apart from i.
	 */
	@Test
	void aTurkishIIsAnotherLetterAndNotAnotherCase() throws Exception {
		GITHUB.has("CAFÉ", "ededed", null);
		GITHUB.has("hazır", "ededed", null);
		GITHUB.has("HAZİR", "ededed", null);
		var declared = Map
				.of("hazir", label("d73a4a", "Ready"), "café", label());

		assertThat(run(false, declared).diffs()).containsExactly(
				"labels.café.name: want=café got=CAFÉ",
				"labels.hazir: missing"
		);
		assertThat(run(true, declared).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.labels()).containsExactly(
				"café ededed null",
				"hazır ededed null",
				"HAZİR ededed null",
				"hazir d73a4a Ready"
		);
	}

	@ParameterizedTest
	@ValueSource(
			strings = { "kind/bug", "good first issue", "area: a+b", "100%",
					"c#?", ":bug:", "\uD83D\uDC1B é" }
	)
	void aNameNeedsNoCareInTheConfig(String name) throws Exception {
		GITHUB.has(name, "ff0000", null);

		assertThat(
				run(true, Map.of(name, label().withColor("d73a4a"))).status()
		).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.labels()).containsExactly(name + " d73a4a null");
	}

	@Test
	void aLabelIsArchivedAndPutBackInUse() throws Exception {
		GITHUB.has("old", "ededed", null);
		GITHUB.hasArchived("wanted");
		var declared = Map.of(
				"old",
				label().withArchived(true),
				"wanted",
				label().withArchived(false)
		);

		assertThat(run(false, declared).diffs()).containsExactly(
				"labels.old.archived: want=true got=false",
				"labels.wanted.archived: want=false got=true"
		);
		assertThat(run(true, declared).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.labels()).containsExactly(
				"old ededed null archived",
				"wanted ededed null"
		);
	}

	/** GitHub's create does not know the field. */
	@Test
	void aNewLabelIsArchivedAfterItIsCreated() throws Exception {
		var declared = Map
				.of("old", label("ededed", "Unused").withArchived(true));

		assertThat(run(true, declared).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).containsExactly(
				"GET",
				"POST {\"name\":\"old\",\"color\":\"ededed\",\"description\":\"Unused\"}",
				"PATCH old {\"archived\":true}"
		);
		assertThat(run(false, declared).diffs()).isEmpty();
	}

	@Test
	void aLabelThatIsCreatedButNotArchivedSaysSo() throws Exception {
		GITHUB.refuse((method, _) -> "PATCH".equals(method));

		assertThat(
				failures(run(true, Map.of("old", label().withArchived(true))))
		).singleElement()
				.asString()
				.startsWith("labels.old: FAILED")
				.contains(
						"created, but",
						"archived: want=true got=false",
						"GitHub refuses this one"
				);
		assertThat(GITHUB.labels()).containsExactly("old ededed null");
	}

	@Test
	void aRefusedFieldDoesNotKeepTheOthersFromBeingFixed() throws Exception {
		GITHUB.has("bug", "ff0000", "Old");
		GITHUB.refuse((_, body) -> body.has("description"));

		assertThat(
				failures(run(true, Map.of("bug", label("d73a4a", "Broken"))))
		).singleElement()
				.asString()
				.startsWith("labels.bug.description: FAILED")
				.contains("HTTP 422 updating label bug on acme/widget");
		assertThat(GITHUB.labels()).containsExactly("bug d73a4a Old");
	}

	@Test
	void aRefusedNewLabelIsFailedAndTheNextOneIsStillCreated()
			throws Exception {
		GITHUB.refuse((_, body) -> body.path("name").asText().equals("a"));

		assertThat(failures(run(true, Map.of("a", label(), "b", label()))))
				.singleElement()
				.asString()
				.startsWith("labels.a: FAILED")
				.contains("HTTP 422 creating label a on acme/widget");
		assertThat(GITHUB.labels()).containsExactly("b ededed null");
	}

	@Test
	void aColorGitHubKeepsDifferentlyIsNotReportedAsFixed() throws Exception {
		GITHUB.has("bug", "ff0000", null);
		GITHUB.keep(body -> body.put("color", "ff0000"));

		assertThat(
				failures(run(true, Map.of("bug", label().withColor("d73a4a"))))
		).containsExactly(
				"labels.bug.color: FAILED (GitHub accepted the change but did not apply it: it still reports ff0000)"
		);
	}

	@Test
	void labelsThatCannotBeReadEndTheRepositorysCheck() throws Exception {
		GITHUB.answerListWith(403);

		var entry = check(
				true,
				Desired.repository("widget")
						.withLabels(Map.of("bug", label()))
						.withManaged(only(Drifty.GroupName.LABELS))
		);

		assertThat(entry.error())
				.contains("HTTP 403 for labels on acme/widget");
		assertThat(GITHUB.requests()).containsExactly("GET");
	}

	private static Drifty.Label label() {
		return Desired.label();
	}

	private static Drifty.Label label(String color, String description) {
		return label().withColor(color).withDescription(description);
	}

	private static Drifty.Managed only(Drifty.GroupName group) {
		return new Drifty.Managed(Drifty.ManageMode.ONLY, List.of(group));
	}

	/** One run over this group alone. */
	private static CheckResult.Entry run(
			boolean fix,
			Map<String, Drifty.Label> labels
	) throws Exception {
		CheckResult.Entry entry = check(
				fix,
				Desired.repository("widget")
						.withLabels(labels)
						.withManaged(only(Drifty.GroupName.LABELS))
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

	/** GitHub refuses "cafe" beside "café", and answers 404 for its address. */
	@Test
	void aNameWithOtherAccentsIsRenamed() throws Exception {
		GITHUB.has("café", "ededed", null);
		var declared = Map.of("cafe", label());

		assertThat(run(false, declared).diffs())
				.containsExactly("labels.cafe.name: want=cafe got=café");
		assertThat(run(true, declared).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests())
				.endsWith("PATCH café {\"new_name\":\"cafe\"}");
		assertThat(run(false, declared).diffs()).isEmpty();
	}

}
