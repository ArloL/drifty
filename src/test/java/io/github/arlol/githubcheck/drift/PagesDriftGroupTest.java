package io.github.arlol.githubcheck.drift;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.findAll;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.noContent;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;

import io.github.arlol.githubcheck.actual.ActualPages;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

@ExtendWith(LoopbackWireMock.class)
class PagesDriftGroupTest {

	@Test
	void anUndeclaredSiteIsReportedWithItsAddressAndLeftAlone() {
		var fix = undeclared("docs.example.com", "https://docs.example.com/");

		assertThat(fix.actionable()).isFalse();
		assertThat(fix.items()).singleElement()
				.extracting(DriftItem::message)
				.isEqualTo(
						"pages: extra (should not exist): https://docs.example.com/"
				);
		assertThat(fix.fix().execute().unfixedItems()).singleElement()
				.satisfies(
						unfixed -> assertThat(unfixed.reason())
								.contains("https://docs.example.com/")
								.contains("declare pages")
								.contains("managed")
				);
	}

	@Test
	void anUndeclaredSiteWithoutAnAddressIsNamedByItsDomain() {
		assertThat(undeclared("docs.example.com", null).items()).singleElement()
				.extracting(DriftItem::message)
				.isEqualTo("pages: extra (should not exist): docs.example.com");
		assertThat(undeclared("", null).items()).singleElement()
				.extracting(DriftItem::message)
				.isEqualTo("pages: extra (should not exist)");
	}

	/** Without a client, so a request would fail the test. */
	private static DriftFix undeclared(String cname, String address) {
		return new PagesDriftGroup(
				Desired.repository("repo").pages,
				Optional.of(
						new ActualPages(
								"workflow",
								Optional.empty(),
								true,
								cname,
								address
						)
				),
				null,
				new RepoRef("owner", "repo")
		).detect().getFirst();
	}

	@Test
	void noDriftWithoutASiteAndADeclaration() {
		var group = new PagesDriftGroup(
				Desired.repository("repo").pages,
				Optional.empty(),
				null,
				new RepoRef("owner", "repo")
		);

		assertThat(group.detect()).isEmpty();
	}

	@Test
	void detectsMissingPages() {
		var desired = Desired.repository("repo").withPages(Desired.pages());
		Optional<ActualPages> actual = Optional.empty();
		var group = new PagesDriftGroup(
				desired.pages,
				actual,
				null,
				new RepoRef("owner", "repo")
		);

		var items = group.detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();

		assertThat(items).hasSize(1);
		assertThat(items.getFirst())
				.isInstanceOf(DriftItem.SectionMissing.class);
		assertThat(items.getFirst().message()).isEqualTo("pages: missing");
	}

	@Test
	void detectsBuildTypeMismatch() {
		var desired = Desired.repository("repo").withPages(Desired.pages()); // wants
																			 // workflow
		var actual = Optional.of(
				new ActualPages(
						"legacy",
						Optional.of(new ActualPages.Source("gh-pages", "/")),
						true,
						"",
						null
				)
		);
		var group = new PagesDriftGroup(
				desired.pages,
				actual,
				null,
				new RepoRef("owner", "repo")
		);

		var items = group.detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();

		assertThat(items).hasSize(1);
		assertThat(items.getFirst())
				.isInstanceOf(DriftItem.FieldMismatch.class);
		var drift = (DriftItem.FieldMismatch) items.getFirst();
		assertThat(drift.path()).isEqualTo("pages.build_type");
		assertThat(drift.wanted()).isEqualTo("workflow");
		assertThat(drift.got()).isEqualTo("legacy");
	}

	@Test
	void detectsHttpsNotEnforced() {
		var desired = Desired.repository("repo").withPages(Desired.pages());
		var actual = Optional.of(
				new ActualPages(
						"workflow",
						Optional.empty(),
						false,
						"", // https_enforced is false → drift
						null
				)
		);
		var group = new PagesDriftGroup(
				desired.pages,
				actual,
				null,
				new RepoRef("owner", "repo")
		);

		var items = group.detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();

		assertThat(items).hasSize(1);
		assertThat(items.getFirst())
				.isInstanceOf(DriftItem.FieldMismatch.class);
		var drift = (DriftItem.FieldMismatch) items.getFirst();
		assertThat(drift.path()).isEqualTo("pages.https_enforced");
		assertThat(drift.wanted()).isEqualTo(true);
		assertThat(drift.got()).isEqualTo(false);
	}

	@Test
	void detectsSourceBranchMismatch() {
		var desired = Desired.repository("repo")
				.withPages(Desired.legacyPages("main", "/docs"));
		var actual = Optional.of(
				new ActualPages(
						"legacy",
						Optional.of(new ActualPages.Source("gh-pages", "/")),
						true,
						"",
						null
				)
		);
		var group = new PagesDriftGroup(
				desired.pages,
				actual,
				null,
				new RepoRef("owner", "repo")
		);

		var items = group.detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();

		assertThat(items).hasSize(2);
	}

	@Test
	void noDriftWhenAllMatch() {
		var desired = Desired.repository("repo")
				.withPages(Desired.legacyPages("main", "/docs"));
		var actual = Optional.of(
				new ActualPages(
						"legacy",
						Optional.of(new ActualPages.Source("main", "/docs")),
						true,
						"",
						null
				)
		);
		var group = new PagesDriftGroup(
				desired.pages,
				actual,
				null,
				new RepoRef("owner", "repo")
		);

		var items = group.detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();

		assertThat(items).isEmpty();
	}

	// ─── The site's own domain, and HTTPS as a choice
	// ──────────────────────────────────────────────────────────

	private static final String PAGES = "/repos/owner/repo/pages";

	private static final String LEGACY_BUILD = "{\"build_type\":\"legacy\",\"source\":{\"branch\":\"main\",\"path\":\"/docs\"}}";

	private static final String BUILD_WITH_DOMAIN = "{\"build_type\":\"legacy\",\"source\":{\"branch\":\"main\",\"path\":\"/docs\"},\"cname\":\"docs.example.com\"}";

	private static final String SEND_DOMAIN = "{\"cname\":\"docs.example.com\"}";

	private static final String NO_CERTIFICATE = "The certificate does not exist yet";

	private static ActualPages site(String cname, Boolean httpsEnforced) {
		return new ActualPages(
				"workflow",
				Optional.empty(),
				httpsEnforced,
				cname,
				null
		);
	}

	private static String siteJson(String cname, boolean httpsEnforced) {
		return """
				{"build_type": "workflow", "cname": %s, "custom_404": false,
				 "public": true, "https_enforced": %s}
				""".formatted(
				cname == null ? "null" : '"' + cname + '"',
				httpsEnforced
		);
	}

	private static List<String> messages(
			Drifty.Pages desired,
			ActualPages actual
	) {
		return new PagesDriftGroup(
				desired,
				Optional.of(actual),
				null,
				new RepoRef("owner", "repo")
		).detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.map(DriftItem::message)
				.toList();
	}

	/** Runs the group's fixes the way a run does. */
	private static DriftFixer.FixOutcome fix(
			WireMockRuntimeInfo wm,
			Drifty.Pages desired,
			Optional<ActualPages> actual
	) {
		var group = new PagesDriftGroup(
				desired,
				actual,
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				new RepoRef("owner", "repo")
		);
		return DriftFixer.applyFixes(Map.of(group, group.detect()));
	}

	private static List<String> puts() {
		return findAll(putRequestedFor(urlEqualTo(PAGES))).stream()
				.map(LoggedRequest::getBodyAsString)
				.toList();
	}

	private static List<String> fixed(DriftFixer.FixOutcome outcome) {
		return outcome.fixed().stream().map(DriftItem::path).toList();
	}

	private static void gitHubRefuses(String body) {
		stubFor(
				put(urlEqualTo(PAGES)).withRequestBody(equalToJson(body))
						.willReturn(
								aResponse().withStatus(404)
										.withBody(
												"{\"message\": \""
														+ NO_CERTIFICATE + "\"}"
										)
						)
		);
	}

	@Test
	void anUndeclaredDomainIsNotReported() {
		assertThat(messages(Desired.pages(), site("docs.example.com", true)))
				.isEmpty();
	}

	@ParameterizedTest
	@CsvSource(
		{ "docs.example.com, docs.example.com",
				"Docs.Example.com, docs.example.com",
				"docs.example.com., docs.example.com" }
	)
	void aDomainMatchesWhateverItsCaseOrTrailingDot(
			String declared,
			String actual
	) {
		assertThat(
				messages(
						Desired.pages().withCname(declared),
						site(actual, true)
				)
		).isEmpty();
	}

	@Test
	void reportsAnotherDomainAMissingOneAndOneThatShouldNotBeThere() {
		var desired = Desired.pages().withCname("docs.example.com");

		assertThat(messages(desired, site("old.example.com", true)))
				.containsExactly(
						"pages.cname: want=docs.example.com got=old.example.com"
				);
		assertThat(messages(desired, site("", true)))
				.containsExactly("pages.cname: want=docs.example.com got=");
		assertThat(
				messages(
						Desired.pages().withCname(""),
						site("docs.example.com", true)
				)
		).containsExactly("pages.cname: want= got=docs.example.com");
		assertThat(messages(Desired.pages().withCname(""), site("", true)))
				.isEmpty();
	}

	@Test
	void httpsIsAChoice() {
		var off = Desired.pages().withHttpsEnforced(false);

		assertThat(messages(off, site("", false))).isEmpty();
		assertThat(messages(off, site("docs.example.com", true)))
				.containsExactly("pages.https_enforced: want=false got=true");
	}

	/** GitHub answers 404 to every such request, so none is sent. */
	@ParameterizedTest
	@CsvSource({ "'', ", "'', ''", "docs.example.com, ''" })
	void httpsCannotBeOffWithoutADomain(
			String actual,
			String declared,
			WireMockRuntimeInfo wm
	) {
		stubFor(put(urlEqualTo(PAGES)).willReturn(noContent()));
		stubFor(
				get(urlEqualTo(PAGES)).willReturn(okJson(siteJson(null, true)))
		);
		var desired = Desired.pages()
				.withHttpsEnforced(false)
				.withCname(declared);
		var got = site(actual, true);

		assertThat(messages(desired, got)).last()
				.asString()
				.startsWith("pages.https_enforced: want=false unavailable: ");
		var outcome = fix(wm, desired, Optional.of(got));

		assertThat(outcome.unfixed()).singleElement()
				.satisfies(
						unfixed -> assertThat(unfixed.reason())
								.contains("a domain of its own")
				);
		assertThat(puts()).noneMatch(put -> put.contains("https_enforced"));
	}

	/**
	 * GitHub switches HTTPS off for a new domain by itself, and refuses the
	 * request that would say so again.
	 */
	@Test
	void httpsIsNotSentOnceTheDomainHasSettledIt(WireMockRuntimeInfo wm) {
		stubFor(put(urlEqualTo(PAGES)).willReturn(noContent()));
		gitHubRefuses("{\"https_enforced\": false}");
		stubFor(
				get(urlEqualTo(PAGES))
						.willReturn(okJson(siteJson("docs.example.com", false)))
		);

		var outcome = fix(
				wm,
				Desired.pages()
						.withCname("docs.example.com")
						.withHttpsEnforced(false),
				Optional.of(site("", true))
		);

		assertThat(fixed(outcome))
				.containsExactly("pages.cname", "pages.https_enforced");
		assertThat(puts()).containsExactly(SEND_DOMAIN);
	}

	@Test
	void httpsGitHubDoesNotReportIsNotCompared() {
		assertThat(messages(Desired.pages(), site("", null))).isEmpty();
	}

	/**
	 * GitHub reads a null {@code cname} as "remove the domain", so a request
	 * for anything else must not carry the field at all.
	 */
	@Test
	void fixingSomethingElseSendsNoDomain(WireMockRuntimeInfo wm) {
		stubFor(put(urlEqualTo(PAGES)).willReturn(noContent()));
		stubFor(
				get(urlEqualTo(PAGES))
						.willReturn(okJson(siteJson("docs.example.com", true)))
		);

		var outcome = fix(
				wm,
				Desired.legacyPages("main", "/docs"),
				Optional.of(site("", false))
		);

		assertThat(outcome.unfixed()).isEmpty();
		assertThat(puts())
				.containsExactly(LEGACY_BUILD, "{\"https_enforced\":true}");
	}

	@Test
	void writesTheDeclaredDomain(WireMockRuntimeInfo wm) {
		stubFor(put(urlEqualTo(PAGES)).willReturn(noContent()));
		stubFor(
				get(urlEqualTo(PAGES))
						.willReturn(okJson(siteJson("docs.example.com", true)))
		);

		var outcome = fix(
				wm,
				Desired.pages().withCname("Docs.Example.com."),
				Optional.of(site("", true))
		);

		assertThat(fixed(outcome)).containsExactly("pages.cname");
		assertThat(puts()).containsExactly("{\"cname\":\"docs.example.com\"}");
	}

	@Test
	void anEmptyDomainIsSentAsNull(WireMockRuntimeInfo wm) {
		stubFor(put(urlEqualTo(PAGES)).willReturn(noContent()));
		stubFor(
				get(urlEqualTo(PAGES)).willReturn(okJson(siteJson(null, true)))
		);

		var outcome = fix(
				wm,
				Desired.pages().withCname(""),
				Optional.of(site("docs.example.com", true))
		);

		assertThat(fixed(outcome)).containsExactly("pages.cname");
		assertThat(puts()).containsExactly("{\"cname\":null}");
	}

	@Test
	void turnsHttpsOff(WireMockRuntimeInfo wm) {
		stubFor(put(urlEqualTo(PAGES)).willReturn(noContent()));
		stubFor(
				get(urlEqualTo(PAGES))
						.willReturn(okJson(siteJson("docs.example.com", false)))
		);

		var outcome = fix(
				wm,
				Desired.pages().withHttpsEnforced(false),
				Optional.of(site("docs.example.com", true))
		);

		assertThat(fixed(outcome)).containsExactly("pages.https_enforced");
		assertThat(puts()).containsExactly("{\"https_enforced\":false}");
	}

	@Test
	void aRefusedHttpsLeavesTheRestOfTheChangeInPlace(WireMockRuntimeInfo wm) {
		stubFor(put(urlEqualTo(PAGES)).willReturn(noContent()));
		gitHubRefuses("{\"https_enforced\": true}");
		stubFor(
				get(urlEqualTo(PAGES))
						.willReturn(okJson(siteJson("docs.example.com", false)))
		);

		var outcome = fix(
				wm,
				Desired.legacyPages("main", "/docs")
						.withCname("docs.example.com"),
				Optional.of(site("", false))
		);

		assertThat(fixed(outcome))
				.containsExactly("pages.build_type", "pages.cname");
		assertThat(outcome.unfixed()).singleElement().satisfies(unfixed -> {
			assertThat(unfixed.item().path()).isEqualTo("pages.https_enforced");
			assertThat(unfixed.reason()).contains(NO_CERTIFICATE);
		});
	}

	@Test
	void aWriteGitHubAcceptsAndIgnoresIsNotFixed(WireMockRuntimeInfo wm) {
		stubFor(put(urlEqualTo(PAGES)).willReturn(noContent()));
		stubFor(
				get(urlEqualTo(PAGES)).willReturn(okJson(siteJson(null, true)))
		);

		var outcome = fix(
				wm,
				Desired.pages()
						.withCname("docs.example.com")
						.withHttpsEnforced(false),
				Optional.of(site("old.example.com", true))
		);

		assertThat(outcome.fixed()).isEmpty();
		assertThat(outcome.unfixed()).hasSize(2)
				.allSatisfy(
						unfixed -> assertThat(unfixed.reason())
								.contains("did not apply it")
				);
	}

	/**
	 * HTTPS was on, so nothing said it would change; the new domain has no
	 * certificate, and GitHub switched it off.
	 */
	@Test
	void aDomainThatCostsTheSiteItsHttpsSaysSo(WireMockRuntimeInfo wm) {
		stubFor(put(urlEqualTo(PAGES)).willReturn(noContent()));
		gitHubRefuses("{\"https_enforced\": true}");
		stubFor(
				get(urlEqualTo(PAGES))
						.willReturn(okJson(siteJson("docs.example.com", false)))
		);

		var outcome = fix(
				wm,
				Desired.pages().withCname("docs.example.com"),
				Optional.of(site("", true))
		);

		assertThat(outcome.unfixed()).singleElement().satisfies(unfixed -> {
			assertThat(unfixed.item().path()).isEqualTo("pages.cname");
			assertThat(unfixed.reason()).startsWith("the domain is set, but")
					.contains(NO_CERTIFICATE);
		});
	}

	@Test
	void aNewSiteGetsItsDomainAndHttpsInTheSameRun(WireMockRuntimeInfo wm) {
		stubFor(
				post(urlEqualTo(PAGES)).willReturn(
						aResponse().withStatus(201)
								.withBody(siteJson(null, true))
				)
		);
		stubFor(put(urlEqualTo(PAGES)).willReturn(noContent()));
		stubFor(
				get(urlEqualTo(PAGES)).inScenario("site")
						.whenScenarioStateIs("Started")
						.willReturn(okJson(siteJson("docs.example.com", true)))
						.willSetStateTo("domain set")
		);
		stubFor(
				get(urlEqualTo(PAGES)).inScenario("site")
						.whenScenarioStateIs("domain set")
						.willReturn(okJson(siteJson("docs.example.com", false)))
		);

		var outcome = fix(
				wm,
				Desired.pages()
						.withCname("docs.example.com")
						.withHttpsEnforced(false),
				Optional.empty()
		);

		assertThat(fixed(outcome)).containsExactly("pages");
		assertThat(puts()).containsExactly(
				"{\"cname\":\"docs.example.com\"}",
				"{\"https_enforced\":false}"
		);
	}

	@Test
	void aNewSiteWhoseAnswerDoesNotNameHttpsIsToldTheChoice(
			WireMockRuntimeInfo wm
	) {
		stubFor(
				post(urlEqualTo(PAGES))
						.willReturn(aResponse().withStatus(201).withBody("""
								{"custom_404": false, "public": true,
								 "cname": "docs.example.com"}
								"""))
		);
		stubFor(put(urlEqualTo(PAGES)).willReturn(noContent()));
		stubFor(
				get(urlEqualTo(PAGES))
						.willReturn(okJson(siteJson("docs.example.com", false)))
		);

		var outcome = fix(
				wm,
				Desired.pages().withHttpsEnforced(false),
				Optional.empty()
		);

		assertThat(outcome.unfixed()).isEmpty();
		assertThat(puts()).containsExactly("{\"https_enforced\":false}");
	}

	@Test
	void aNewSiteReportsBothRefusalsAndThatItExists(WireMockRuntimeInfo wm) {
		stubFor(
				post(urlEqualTo(PAGES)).willReturn(
						aResponse().withStatus(201)
								.withBody(siteJson(null, false))
				)
		);
		stubFor(
				put(urlEqualTo(PAGES)).willReturn(
						aResponse().withStatus(400).withBody("domain is taken")
				)
		);
		gitHubRefuses("{\"https_enforced\": true}");

		var outcome = fix(
				wm,
				Desired.pages().withCname("docs.example.com"),
				Optional.empty()
		);

		assertThat(outcome.unfixed()).singleElement()
				.satisfies(
						unfixed -> assertThat(unfixed.reason())
								.startsWith("the site is created, but")
								.contains("domain is taken")
								.contains(NO_CERTIFICATE)
				);
	}

	/** A request without it takes the domain away, declared or not. */
	@ParameterizedTest
	@CsvSource(
		{ "legacy, gh-pages, docs.example.com",
				"workflow, main, docs.example.com", "legacy, gh-pages, " }
	)
	void movingTheSourceKeepsTheDomain(
			String buildType,
			String branch,
			String declared,
			WireMockRuntimeInfo wm
	) {
		stubFor(put(urlEqualTo(PAGES)).willReturn(noContent()));
		stubFor(
				get(urlEqualTo(PAGES))
						.willReturn(okJson(siteJson("docs.example.com", true)))
		);

		var outcome = fix(
				wm,
				Desired.legacyPages("main", "/docs").withCname(declared),
				Optional.of(site(buildType, branch, "docs.example.com"))
		);

		assertThat(outcome.unfixed()).isEmpty();
		assertThat(puts()).containsExactly(BUILD_WITH_DOMAIN);
	}

	/** A refused new domain must not cost the site the old one. */
	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	void movingTheSourceKeepsTheOldDomainUntilTheNewOneIsIn(
			boolean refused,
			WireMockRuntimeInfo wm
	) {
		stubFor(put(urlEqualTo(PAGES)).willReturn(noContent()));
		stubFor(
				get(urlEqualTo(PAGES)).inScenario("site")
						.willReturn(okJson(siteJson("old.example.com", true)))
		);
		if (refused) {
			gitHubRefuses(SEND_DOMAIN);
		} else {
			stubFor(
					put(urlEqualTo(PAGES)).inScenario("site")
							.withRequestBody(equalToJson(SEND_DOMAIN))
							.willSetStateTo("moved")
							.willReturn(noContent())
			);
			stubFor(
					get(urlEqualTo(PAGES)).inScenario("site")
							.whenScenarioStateIs("moved")
							.willReturn(
									okJson(siteJson("docs.example.com", true))
							)
			);
		}

		var outcome = fix(
				wm,
				Desired.legacyPages("main", "/docs")
						.withCname("docs.example.com"),
				Optional.of(site("legacy", "gh-pages", "old.example.com"))
		);

		assertThat(puts()).containsExactly(
				BUILD_WITH_DOMAIN
						.replace("docs.example.com", "old.example.com"),
				SEND_DOMAIN
		);
		assertThat(outcome.unfixed()).hasSize(refused ? 1 : 0);
	}

	@Test
	void switchingToAWorkflowMovesNoSource(WireMockRuntimeInfo wm) {
		stubFor(put(urlEqualTo(PAGES)).willReturn(noContent()));

		var outcome = fix(
				wm,
				Desired.pages().withCname("docs.example.com"),
				Optional.of(site("legacy", "main", "docs.example.com"))
		);

		assertThat(outcome.unfixed()).isEmpty();
		assertThat(puts()).containsExactly("{\"build_type\":\"workflow\"}");
	}

	@Test
	void aMovedSourceThatLosesItsDomainSaysSo(WireMockRuntimeInfo wm) {
		stubFor(put(urlEqualTo(PAGES)).willReturn(noContent()));
		stubFor(
				get(urlEqualTo(PAGES)).willReturn(okJson(siteJson(null, true)))
		);

		var outcome = fix(
				wm,
				Desired.legacyPages("main", "/docs")
						.withCname("docs.example.com"),
				Optional.of(site("legacy", "main", "docs.example.com"))
		);

		assertThat(outcome.unfixed()).singleElement().satisfies(unfixed -> {
			assertThat(unfixed.item().path()).isEqualTo("pages.source.path");
			assertThat(unfixed.reason()).startsWith("the build is changed, but")
					.contains("its domain docs.example.com may be gone");
		});
	}

	@Test
	void aMovedSourceWhoseDomainCostsTheHttpsSaysSo(WireMockRuntimeInfo wm) {
		stubFor(put(urlEqualTo(PAGES)).willReturn(noContent()));
		gitHubRefuses("{\"https_enforced\": true}");
		stubFor(
				get(urlEqualTo(PAGES))
						.willReturn(okJson(siteJson("docs.example.com", false)))
		);

		var outcome = fix(
				wm,
				Desired.legacyPages("main", "/docs")
						.withCname("docs.example.com"),
				Optional.of(site("legacy", "main", "docs.example.com"))
		);

		assertThat(outcome.unfixed()).singleElement()
				.satisfies(
						unfixed -> assertThat(unfixed.reason())
								.startsWith("the build is changed, but")
								.contains(NO_CERTIFICATE)
				);
	}

	/**
	 * Whatever the answer says about HTTPS: the next run compares it, and
	 * creating a plain site does not fail over it.
	 */
	@ParameterizedTest
	@ValueSource(
			strings = { "", ", \"https_enforced\": false",
					", \"https_enforced\": true" }
	)
	void aNewPlainSiteNeedsNoSecondRequest(
			String https,
			WireMockRuntimeInfo wm
	) {
		stubFor(
				post(urlEqualTo(PAGES)).willReturn(
						aResponse().withStatus(201)
								.withBody(
										"{\"custom_404\": false, \"public\": true"
												+ https + "}"
								)
				)
		);

		for (String cname : new String[] { null, "" }) {
			var outcome = fix(
					wm,
					Desired.pages().withCname(cname),
					Optional.empty()
			);

			assertThat(fixed(outcome)).containsExactly("pages");
			assertThat(outcome.unfixed()).isEmpty();
		}
		assertThat(puts()).isEmpty();
	}

	/** The source it is created from may already hold a CNAME file. */
	@Test
	void aNewSiteLosesADomainTheConfigSaysItHasNot(WireMockRuntimeInfo wm) {
		stubFor(
				post(urlEqualTo(PAGES)).willReturn(
						aResponse().withStatus(201)
								.withBody(siteJson("old.example.com", true))
				)
		);
		stubFor(put(urlEqualTo(PAGES)).willReturn(noContent()));
		stubFor(
				get(urlEqualTo(PAGES)).willReturn(okJson(siteJson(null, true)))
		);

		var outcome = fix(wm, Desired.pages().withCname(""), Optional.empty());

		assertThat(outcome.unfixed()).isEmpty();
		assertThat(puts()).containsExactly("{\"cname\":null}");
	}

	private static ActualPages site(
			String buildType,
			String branch,
			String cname
	) {
		return new ActualPages(
				buildType,
				Optional.of(new ActualPages.Source(branch, "/")),
				true,
				cname,
				null
		);
	}

}
