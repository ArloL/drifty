package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.pkl.Drifty.ActionsPolicyEvent;
import io.github.arlol.githubcheck.pkl.Drifty.RulesetEnforcement;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.ActionsPoliciesServer;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.OrgActionsPoliciesServer;

/**
 * That a whole run of {@code --fix}, over an organization's Actions policies
 * and then its repositories', opens {@code pull_request_target} nowhere the
 * config does not ask for it.
 */
class PullRequestTargetTest {

	private static final String LABEL = ".github/workflows/label.yaml";
	private static final String RELEASE = ".github/workflows/release.yaml";

	private static final String EVERYWHERE = conditions(
			"\"repository_name\": {\"include\": [\"~ALL\"], \"exclude\": []}"
	);
	private static final String ONLY_PUSH = """
			"rules": [{"type": "restrict_action_events",
			  "parameters": {"allowed_events": ["push"]}}]""";
	private static final String WITH_TARGET = ONLY_PUSH
			.replace("\"push\"", "\"push\", \"pull_request_target\"");

	private static final OrgActionsPoliciesServer GITHUB = new OrgActionsPoliciesServer();

	private ActionsPoliciesServer web;

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(GITHUB))
			.build();

	@BeforeEach
	void setUp() {
		GITHUB.reset();
		web = GITHUB
				.repository("web", true, Map.of("tier", "one", "kind", "x"));
		GITHUB.repository("docs", true, Map.of());
		GITHUB.repository("api", true, Map.of());
		wm.stubFor(any(anyUrl()).willReturn(ok()));
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme"))
						.willReturn(okJson("{\"login\": \"acme\"}"))
		);
	}

	// ─── The organization's writes
	// ───────────────────────────────────────

	/** Its own policy, though disabled, has lifted GitHub's block in web. */
	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	void twoBlocksThatGoWaitForTheOneThatTakesOver(boolean fails) {
		web.has("own", "\"enforcement\": \"disabled\", " + ONLY_PUSH);
		GITHUB.has("a", active(ONLY_PUSH, EVERYWHERE));
		GITHUB.has("b", active(ONLY_PUSH, EVERYWHERE));
		GITHUB.has("c", active(ONLY_PUSH, named("docs")));
		GITHUB.refuse((_, name) -> fails && name.equals("c"));
		var declared = Map.of(
				"a",
				strict().withRepositoryNameInclude(List.of("docs")),
				"b",
				strict().withRepositoryNameInclude(List.of("api")),
				"c",
				strict()
		);

		var failures = failures(run(organization(declared)));

		assertThat(GITHUB.open())
				.allSatisfy(open -> assertThat(open).isEmpty());
		assertThat(failures).hasSize(fails ? 2 : 0);
	}

	/** web has both properties, which nobody has told drifty. */
	@Test
	void aBlockByOnePropertyStaysWhereAnotherHasLiftedGitHubs() {
		GITHUB.has(
				"try",
				"\"enforcement\": \"evaluate\", \"rules\": [{\"type\": \"brand_new\"}, "
						+ ONLY_PUSH.substring(ONLY_PUSH.indexOf('{')) + ", "
						+ byProperty("tier", "one")
		);
		GITHUB.has("block", active(ONLY_PUSH, byProperty("kind", "x")));

		assertThat(failures(run(organization(Map.of())))).anySatisfy(
				message -> assertThat(message)
						.startsWith("org_actions_policies.block: FAILED")
						.contains("every workflow in")
		);
		assertNothingOpen();
	}

	/** GitHub may have applied what it answers with an error. */
	@Test
	void aWriteThatFailedMayHaveTakenTheOtherBlockAway() {
		web.has("own", "\"enforcement\": \"disabled\", " + ONLY_PUSH);
		GITHUB.has("a", active(ONLY_PUSH, EVERYWHERE));
		GITHUB.has("b", active(ONLY_PUSH, EVERYWHERE));
		GITHUB.lose((_, _) -> true);
		var docs = strict().withRepositoryNameInclude(List.of("docs"));

		assertThat(failures(run(organization(Map.of("a", docs, "b", docs)))))
				.hasSize(2);
		assertThat(GITHUB.log()).hasSize(1);
		assertNothingOpen();
	}

	/** Nobody declared the policy that allows the event in web. */
	@Test
	void whatARepositorysOwnPolicyAllowsIsNotWhatTheConfigAsksFor() {
		web.has("own", "\"enforcement\": \"active\", " + WITH_TARGET);
		GITHUB.has("block", active(ONLY_PUSH, EVERYWHERE));

		assertThat(failures(run(organization(Map.of())))).singleElement()
				.asString()
				.contains(
						"org_actions_policies.block: FAILED",
						"start every workflow in web, which the config does not ask for"
				);
		assertNothingOpen();
	}

	/** What the report advises for a policy nobody declared. */
	@Test
	void declaringTheRepositorysPoliciesLetsTheOrganizationsBlockGo() {
		web.has("own", "\"enforcement\": \"disabled\", " + ONLY_PUSH);
		GITHUB.has("block", active(ONLY_PUSH, EVERYWHERE));
		assertThat(failures(run(organization(Map.of())))).singleElement()
				.asString()
				.contains(
						"Not in the config: web. Declare it with actionsPolicies, which then replace the repository's own, or with allowUnguardedPullRequestTarget = true. Add managed { mode = \"only\"; groups { \"actions_policies\" } }, or --fix also sets its other settings to the schema's defaults"
				);
		assertThat(
				failures(run(organization(Map.of(), Desired.repository("web"))))
		).singleElement()
				.asString()
				.contains("Declare actionsPolicies for web, which")
				.doesNotContain("Not in the config");
		var organization = organization(Map.of(), policies("web", Map.of()));

		run(organization);
		assertThat(failures(run(organization))).isEmpty();
		assertThat(web.names()).isEmpty();
		assertThat(GITHUB.names()).isEmpty();
		assertNothingOpen();
	}

	/** The same run may unarchive it afterwards. */
	@Test
	void anArchivedRepositoryTheConfigWantsActiveCounts() {
		web.has("own", "\"enforcement\": \"disabled\", " + ONLY_PUSH);
		GITHUB.archive("web");
		GITHUB.has("block", active(ONLY_PUSH, EVERYWHERE));

		assertThat(
				failures(run(organization(Map.of(), Desired.repository("web"))))
		).singleElement().asString().contains("every workflow in web");
		assertNothingOpen();
	}

	@Test
	void anArchivedRepositoryThatStaysSoHoldsNothingBack() {
		web.has("own", "\"enforcement\": \"disabled\", " + ONLY_PUSH);
		GITHUB.archive("web");
		GITHUB.has("block", active(ONLY_PUSH, EVERYWHERE));

		assertThat(
				failures(
						run(
								organization(
										Map.of(),
										Desired.repository("web")
												.withArchived(true)
								)
						)
				)
		).isEmpty();
		assertThat(web.requests()).isEmpty();
	}

	/** The finished config leaves releases open in web alone. */
	@Test
	void theOrganizationsFlagAcceptsNoMoreThanTheConfigLeavesOpen() {
		GITHUB.refuse((_, name) -> name.equals("releases"));
		var declared = Map.of(
				"everything",
				strict().withExcludeWorkflows(List.of(RELEASE)),
				"releases",
				strict().withIncludeWorkflows(List.of(RELEASE))
						.withRepositoryNameExclude(List.of("web"))
		);
		var organization = organization(declared)
				.withAllowUnguardedPullRequestTarget(true);

		assertThat(failures(run(organization))).isNotEmpty();
		assertThat(GITHUB.open()).allSatisfy(
				open -> assertThat(open).isSubsetOf("web:release.yaml")
		);

		GITHUB.refuse((_, _) -> false);
		assertThat(failures(run(organization))).isEmpty();
		assertThat(GITHUB.openNow()).containsExactly("web:release.yaml");
	}

	@Test
	void theOrganizationsFlagAcceptsNothingARepositorysOwnPolicyOpens() {
		web.has("own", "\"enforcement\": \"disabled\", " + ONLY_PUSH);
		GITHUB.has("block", active(ONLY_PUSH, EVERYWHERE));

		assertThat(
				failures(
						run(
								organization(Map.of())
										.withAllowUnguardedPullRequestTarget(
												true
										)
						)
				)
		).singleElement().asString().contains("every workflow in web");
		assertNothingOpen();
	}

	/** web blocks the event itself once its turn has come. */
	@Test
	void whatTheRepositorysConfigForbidsIsNotAskedForEither() {
		var declared = Map.of(
				"labels",
				strict(
						ActionsPolicyEvent.PUSH,
						ActionsPolicyEvent.PULL_REQUEST_TARGET
				)
		);
		var organization = organization(
				declared,
				policies("web", Map.of("own", ownStrict()))
		);

		assertThat(failures(run(organization))).singleElement()
				.asString()
				.contains("every workflow in web");
		assertThat(GITHUB.openNow()).isEmpty();
		assertThat(failures(run(organization))).isEmpty();
		assertThat(GITHUB.openNow()).isNotEmpty()
				.noneMatch(open -> open.startsWith("web"));
	}

	/** Only what no policy covers in the end, not what is still to come. */
	@Test
	void aRepositorysFlagAcceptsNoMoreThanTheConfigLeavesOpen() {
		web.refuse(
				(_, name) -> name.equals("releases")
						|| name.startsWith("drifty:")
		);
		var declared = Map.of(
				"everything else",
				ownStrict().withExcludeWorkflows(List.of(LABEL, RELEASE)),
				"releases",
				ownStrict().withIncludeWorkflows(List.of(RELEASE))
		);
		var organization = organization(
				null,
				policies("web", declared)
						.withAllowUnguardedPullRequestTarget(true)
		);

		assertThat(failures(run(organization))).hasSize(2);
		assertThat(GITHUB.openNow()).isEmpty();

		web.refuse((_, _) -> false);
		assertThat(failures(run(organization))).isEmpty();
		assertThat(GITHUB.openNow()).containsExactly("web:label.yaml");
		assertThat(GITHUB.open()).allSatisfy(
				open -> assertThat(open).isSubsetOf("web:label.yaml")
		);
	}

	// ─── Unarchiving
	// ─────────────────────────────────────────────────────

	/** Archived, it started nothing. */
	@Test
	void aRepositoryWhoseOwnPolicyLiftedTheBlockStaysArchived() {
		GITHUB.archive("web");
		web.has("own", "\"enforcement\": \"disabled\", " + ONLY_PUSH);
		var organization = organization(null, Desired.repository("web"));

		assertThat(check(false, organization).repos()).anySatisfy(
				entry -> assertThat(entry.fixPreview())
						.containsExactly("archived")
		);
		assertThat(web.requests()).isEmpty();
		assertThat(GITHUB.requests()).isEmpty();

		assertThat(failures(run(organization))).singleElement()
				.asString()
				.contains(
						"archived: FAILED",
						"not unarchived, because GitHub would then let pull_request_target start every workflow in web, which the config does not ask for",
						"own policies have lifted GitHub's block: own. To go on, block the event for every workflow with an active policy of acme, or accept the event with allowUnguardedPullRequestTarget = true for the repository, or unarchive it on GitHub"
				);
		assertThat(GITHUB.isArchived("web")).isTrue();
	}

	@Test
	void aRepositoryStaysArchivedWhereTheOrganizationLiftedTheBlock() {
		GITHUB.archive("web");
		GITHUB.has(
				"try",
				"\"enforcement\": \"evaluate\", " + ONLY_PUSH + ", "
						+ EVERYWHERE
		);

		assertThat(failures(run(organization(null, Desired.repository("web")))))
				.singleElement()
				.asString()
				.contains("Policies of acme that lift GitHub's block: try");
		assertThat(GITHUB.isArchived("web")).isTrue();
	}

	/** Its own is written after it is active, and may fail. */
	@Test
	void aBlockThatTheConfigStillHasToWriteUnarchivesNothing() {
		GITHUB.archive("web");
		web.has("own", "\"enforcement\": \"disabled\", " + ONLY_PUSH);
		web.refuse((_, _) -> true);

		assertThat(
				failures(
						run(
								organization(
										null,
										policies(
												"web",
												Map.of("own", ownStrict())
										).withAllowUnguardedPullRequestTarget(
												true
										)
								)
						)
				)
		).anySatisfy(
				message -> assertThat(message).contains("not unarchived")
						.doesNotContain("accept the event")
		);
		assertThat(GITHUB.isArchived("web")).isTrue();
	}

	/** An organization's that was refused blocks nothing either. */
	@Test
	void aBlockOfTheOrganizationThatWasRefusedUnarchivesNothing() {
		GITHUB.archive("web");
		web.has("own", "\"enforcement\": \"disabled\", " + ONLY_PUSH);
		GITHUB.refuse((_, _) -> true);
		var organization = organization(
				Map.of("events", strict()),
				Desired.repository("web")
		);

		assertThat(failures(run(organization))).anySatisfy(
				message -> assertThat(message).contains(
						"not unarchived",
						"have yet to be written: events"
				)
		);
		assertThat(GITHUB.isArchived("web")).isTrue();

		GITHUB.refuse((_, _) -> false);
		assertThat(failures(run(organization))).isEmpty();
		assertThat(GITHUB.isArchived("web")).isFalse();
		assertThat(GITHUB.openNow()).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(strings = { "web", "acme" })
	void aRepositoryStaysArchivedWhilePoliciesCannotBeRead(String whose) {
		GITHUB.archive("web");
		if (whose.equals("web")) {
			web.answerListWith(403);
		} else {
			GITHUB.answerListWith(403);
		}

		assertThat(failures(run(organization(null, Desired.repository("web")))))
				.singleElement()
				.asString()
				.contains("not unarchived", "could not read", "HTTP 403")
				.contains(
						whose.equals("web") ? "the repository's own policies"
								: "the policies of acme, and assumes"
				);
		assertThat(GITHUB.isArchived("web")).isTrue();
	}

	/** Declared policies GitHub does not show are none that block it. */
	@Test
	void policiesThatAreUnavailableUnarchiveNothing() {
		GITHUB.archive("web");
		web.answerListWith(403);

		assertThat(
				failures(
						run(
								organization(
										null,
										policies(
												"web",
												Map.of("own", ownStrict())
										)
								)
						)
				)
		).anySatisfy(
				it -> assertThat(it).contains("not unarchived", "HTTP 403")
		);
		assertThat(GITHUB.isArchived("web")).isTrue();
		assertThat(web.writes()).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(
			strings = { "none", "own", "organization", "flag", "declared",
					"private" }
	)
	void aRepositoryIsUnarchivedWhereNothingOpensAgainstTheConfig(
			String reason
	) {
		String disabled = "\"enforcement\": \"disabled\", " + ONLY_PUSH;
		var repository = Desired.repository("web");
		switch (reason) {
		case "own" -> {
			web.has("own", "\"enforcement\": \"active\", " + ONLY_PUSH);
			GITHUB.answerListWith(403);
		}
		case "organization" -> {
			web.has("own", disabled);
			GITHUB.has("block", active(ONLY_PUSH, EVERYWHERE));
		}
		case "flag" -> {
			web.has("own", disabled);
			GITHUB.answerListWith(403);
			repository = repository.withAllowUnguardedPullRequestTarget(true);
		}
		case "declared" -> {
			web.has("own", "\"enforcement\": \"active\", " + WITH_TARGET);
			repository = policies(
					"web",
					Map.of(
							"own",
							ownStrict().withAllowedEvents(
									List.of(
											ActionsPolicyEvent.PUSH,
											ActionsPolicyEvent.PULL_REQUEST_TARGET
									)
							)
					)
			);
		}
		case "private" -> {
			web = GITHUB.repository("web", false, Map.of());
			web.answerListWith(403);
			repository = repository.withVisibility(Drifty.Visibility.PRIVATE);
		}
		default -> {
		}
		}
		GITHUB.archive("web");

		assertThat(failures(run(organization(null, repository)))).isEmpty();
		assertThat(GITHUB.isArchived("web")).isFalse();
	}

	private static final String STAYS_OPEN = "unarchive it on GitHub, where the event stays open until the policies that lifted the block are deleted or --fix writes actionsPolicies for the repository that block it for every workflow";
	private static final String MAY_STAY_OPEN = STAYS_OPEN
			.replace("the event stays", "the event may stay");
	private static final String UNTIL_FIX = "unarchive it on GitHub, where the event is open until the next --fix that goes through";

	/** The advice about doing it by hand, followed to its end. */
	@ParameterizedTest
	@ValueSource(
			strings = { "own", "organization", "own, organization",
					"declared none, organization", "unread", "property",
					"own, lockfile", "own, lockfile, organization" }
	)
	void whatNoFixShutsIsSaidToStayOpenAfterUnarchivingByHand(String lifted) {
		if (lifted.contains("own")) {
			web.has("own", "\"enforcement\": \"disabled\", " + ONLY_PUSH);
		}
		if (lifted.contains("lockfile")) {
			GITHUB.has(
					"lock",
					active(
							"\"rules\": [{\"type\": \"require_lockfile\"}]",
							named("web")
					)
			);
		}
		if (!Set.of("own", "own, lockfile").contains(lifted)) {
			GITHUB.has(
					"try",
					"\"enforcement\": \"evaluate\", " + ONLY_PUSH + ", "
							+ (lifted.equals("property")
									? byProperty("tier", "one")
									: named("web"))
			);
		}
		if (lifted.equals("unread")) {
			GITHUB.answerListWith(403);
		}
		GITHUB.archive("web");
		var organization = organization(
				null,
				lifted.contains("declared none") ? policies("web", Map.of())
						: Desired.repository("web")
		);

		assertThat(failures(run(organization)))
				.anySatisfy(
						message -> assertThat(message)
								.contains(
										Set.of("unread", "property")
												.contains(lifted)
														? MAY_STAY_OPEN
														: STAYS_OPEN
								)
								.doesNotContain("until the next --fix")
				);

		GITHUB.unarchive("web");
		assertThat(failures(run(organization))).isEmpty();
		assertThat(GITHUB.openNow()).isNotEmpty();

		var own = web.swap(List.of());
		var above = GITHUB.swap(List.of());
		assertThat(GITHUB.openNow()).isEmpty();
		web.swap(own);
		GITHUB.swap(above);
		assertThat(GITHUB.openNow()).isNotEmpty();

		run(organization(null, policies("web", Map.of("all", ownStrict()))));
		assertThat(GITHUB.openNow()).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(
			strings = { "declared none", "declared", "declared, unread",
					"declared beside a rule drifty does not know",
					"declared none, organization's disabled", "organization" }
	)
	void whatTheNextFixShutsIsSaidToBeOpenUntilThen(String config) {
		web.has("own", "\"enforcement\": \"disabled\", " + ONLY_PUSH);
		if (config.contains("unread")) {
			GITHUB.answerListWith(403);
		}
		if (config.contains("disabled")) {
			GITHUB.has(
					"off",
					"\"enforcement\": \"disabled\", " + ONLY_PUSH + ", "
							+ EVERYWHERE
			);
		}
		if (config.contains("beside")) {
			web.has(
					"odd",
					"\"enforcement\": \"active\", \"rules\": [{\"type\": \"brand_new\"}]"
			);
		}
		GITHUB.archive("web");
		var organization = switch (config) {
		case "declared none", "declared none, organization's disabled" ->
			organization(null, policies("web", Map.of()));
		case "organization" ->
			organization(Map.of("events", strict()), Desired.repository("web"));
		default ->
			organization(null, policies("web", Map.of("own", ownStrict())));
		};
		// As if the first run could write nothing.
		web.refuse((_, _) -> true);
		GITHUB.refuse((_, _) -> true);

		// Nobody can tell that the organization's will not be refused again.
		assertThat(failures(run(organization))).anySatisfy(
				message -> assertThat(message)
						.contains(
								config.equals("organization") ? MAY_STAY_OPEN
										: UNTIL_FIX
						)
						.doesNotContain(
								config.equals("organization")
										? "until the next --fix"
										: "stay"
						)
		);

		GITHUB.unarchive("web");
		assertThat(GITHUB.openNow()).isNotEmpty();
		web.refuse((_, _) -> false);
		GITHUB.refuse((_, _) -> false);
		run(organization);
		assertThat(GITHUB.openNow()).isEmpty();
	}

	/**
	 * The organization's are written first, so what is missing now may stay so.
	 */
	@ParameterizedTest
	@ValueSource(
			strings = { "misspelled", "no repository condition",
					"undeclared one stays" }
	)
	void aPolicyOfTheOrganizationThatFixCannotWriteShutsNothing(String why) {
		var strict = strict();
		switch (why) {
		case "misspelled" -> {
			web.has("own", "\"enforcement\": \"disabled\", " + ONLY_PUSH);
			strict = strict.withRepositoryNameInclude(List.of("web", "Docs"));
		}
		case "no repository condition" -> {
			web.has("own", "\"enforcement\": \"disabled\", " + ONLY_PUSH);
			GITHUB.has(
					"events",
					active(
							ONLY_PUSH,
							"\"conditions\": {\"workflow_path\": {\"include\": [\"~ALL\"], \"exclude\": []}}"
					)
			);
		}
		default -> {
			GITHUB.has(
					"try",
					"\"enforcement\": \"evaluate\", " + ONLY_PUSH + ", "
							+ named("web")
			);
			strict = strict.withRepositoryNameInclude(List.of("Docs"));
		}
		}
		GITHUB.archive("web");
		var organization = organization(
				Map.of("events", strict),
				Desired.repository("web")
		);

		assertThat(failures(run(organization)))
				.anySatisfy(
						message -> assertThat(message).contains(MAY_STAY_OPEN)
				)
				.noneMatch(message -> message.contains("until the next --fix"));

		GITHUB.unarchive("web");
		run(organization);
		run(organization);
		assertThat(GITHUB.openNow()).anyMatch(it -> it.startsWith("web:"));
	}

	/** drifty writes neither, and the one it deletes stays because of that. */
	@Test
	void aDeclaredPolicyThatFixLeavesAloneShutsNothing() {
		web.has("own", "\"enforcement\": \"disabled\", " + ONLY_PUSH);
		web.has(
				"all",
				"\"enforcement\": \"active\", \"rules\": [{\"type\": \"brand_new\"}]"
		);
		GITHUB.archive("web");
		var organization = organization(
				null,
				policies("web", Map.of("all", ownStrict()))
		);

		assertThat(failures(run(organization))).anySatisfy(
				message -> assertThat(message).contains(STAYS_OPEN)
		);
		GITHUB.unarchive("web");
		run(organization);
		assertThat(GITHUB.openNow()).isNotEmpty();
	}

	/** Nobody is above it, so nobody else can block the event. */
	@Test
	void aRepositoryOfAPersonalAccountStaysArchivedToo() throws Exception {
		GITHUB.archive("web");
		web.has("own", "\"enforcement\": \"disabled\", " + ONLY_PUSH);
		var client = new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token"
		);
		var declared = organization(null, Desired.repository("web"));

		var entries = new RepositoryChecker(client, true).check(
				"acme",
				client.listOrgRepos("acme").orElseThrow(),
				declared.repositories
		);

		assertThat(failures(new CheckResult(entries, List.of())))
				.singleElement()
				.asString()
				.contains(
						"not unarchived",
						"To go on, accept the event",
						STAYS_OPEN
				)
				.doesNotContain("acme");
		assertThat(GITHUB.isArchived("web")).isTrue();
	}

	// ─── Only an exclude
	// ─────────────────────────────────────────────────

	/**
	 * GitHub reads an empty include as every workflow: such a policy, made by
	 * hand, blocked the workflow it did not exclude and let the other one start
	 * (s24_exclude of 2026-12-26, at both levels).
	 */
	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	void aPolicyWithNothingButAnExcludeIsForEveryOtherWorkflow(boolean own) {
		String everything = "\"include\": [\"~ALL\"], \"exclude\": []}, ";
		String label = "\"" + LABEL + "\"";
		var policies = Map.of(
				"events",
				active(ONLY_PUSH, EVERYWHERE).replace(
						everything,
						"\"include\": [], \"exclude\": [" + label + "]}, "
				),
				"labels",
				active(WITH_TARGET, EVERYWHERE).replace(
						everything,
						"\"include\": [" + label + "], \"exclude\": []}, "
				),
				"old",
				active(ONLY_PUSH, EVERYWHERE)
		);
		var both = List.of(
				ActionsPolicyEvent.PUSH,
				ActionsPolicyEvent.PULL_REQUEST_TARGET
		);
		policies.forEach(own ? web::has : GITHUB::has);
		var organization = own ? organization(
				null,
				policies(
						"web",
						Map.of(
								"events",
								ownStrict()
										.withExcludeWorkflows(List.of(LABEL)),
								"labels",
								ownStrict().withIncludeWorkflows(List.of(LABEL))
										.withAllowedEvents(both)
						)
				)
		)
				: organization(
						Map.of(
								"events",
								strict().withExcludeWorkflows(List.of(LABEL)),
								"labels",
								strict().withIncludeWorkflows(List.of(LABEL))
										.withAllowedEvents(both)
						)
				);

		assertThat(failures(run(organization))).isEmpty();
		assertThat(GITHUB.log()).singleElement()
				.asString()
				.contains("DELETE")
				.endsWith(" old");
		assertThat(GITHUB.openNow()).contains("web:label.yaml")
				.allMatch(open -> open.endsWith(":label.yaml"));
		var after = check(false, organization);
		assertThat(own ? after.repos() : after.orgs())
				.allSatisfy(entry -> assertThat(entry.diffs()).isEmpty());
	}

	// ─── A repository's last event policy
	// ────────────────────────────────

	/** The organization's policy has lifted GitHub's block. */
	@ParameterizedTest
	@ValueSource(strings = { "evaluate", "active" })
	void aRepositorysLastEventPolicyStaysWhereTheOrganizationLiftedTheBlock(
			String enforcement
	) {
		web.has("mine", "\"enforcement\": \"active\", " + ONLY_PUSH);
		GITHUB.has(
				"try",
				"\"enforcement\": \"" + enforcement + "\", " + ONLY_PUSH + ", "
						+ EVERYWHERE.replace(
								"\"include\": [\"~ALL\"], \"exclude\": []}, ",
								"\"include\": [\"" + LABEL
										+ "\"], \"exclude\": []}, "
						)
		);

		assertThat(failures(run(organization(null, policies("web", Map.of())))))
				.singleElement()
				.asString()
				.contains(
						"actions_policies.mine: FAILED",
						"not deleted, because GitHub would then let pull_request_target start",
						"policies of acme have lifted GitHub's block: try",
						"allowUnguardedPullRequestTarget = true"
				);
		assertThat(web.writes()).isEmpty();
	}

	/** GitHub shows no repository which properties it has. */
	@Test
	void aPolicyThatMayMatchCountsAsOneThatLiftsAndNotAsABlock() {
		web.has("mine", "\"enforcement\": \"active\", " + ONLY_PUSH);
		GITHUB.has("tier", active(ONLY_PUSH, byProperty("tier", "one")));
		GITHUB.has(
				"try",
				"\"enforcement\": \"evaluate\", " + ONLY_PUSH + ", "
						+ EVERYWHERE
		);

		assertThat(failures(run(organization(null, policies("web", Map.of())))))
				.hasSize(1);
		assertThat(web.writes()).isEmpty();
	}

	@Test
	void theRuleTakenOutOfTheLastEventPolicyIsHeldToo() {
		web.has("mine", "\"enforcement\": \"active\", " + ONLY_PUSH);
		GITHUB.has(
				"try",
				"\"enforcement\": \"evaluate\", " + ONLY_PUSH + ", "
						+ EVERYWHERE
		);
		var lockfile = Desired.actionsPolicy().withRequireLockfile(true);

		assertThat(
				failures(
						run(
								organization(
										null,
										policies(
												"web",
												Map.of("mine", lockfile)
										)
								)
						)
				)
		).isNotEmpty().allMatch(m -> m.contains("not written, because GitHub"));
		assertThat(web.writes()).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(strings = { "disabled", "blocks", "elsewhere", "none" })
	void aRepositorysLastEventPolicyGoesWhereTheEventStaysBlocked(String org) {
		web.has("mine", "\"enforcement\": \"active\", " + ONLY_PUSH);
		switch (org) {
		case "disabled" -> GITHUB.has(
				"org",
				"\"enforcement\": \"disabled\", " + ONLY_PUSH + ", "
						+ EVERYWHERE
		);
		case "blocks" -> GITHUB.has("org", active(ONLY_PUSH, EVERYWHERE));
		case "elsewhere" ->
			GITHUB.has("org", active(WITH_TARGET, named("docs")));
		default -> {
		}
		}

		assertThat(failures(run(organization(null, policies("web", Map.of())))))
				.isEmpty();
		assertThat(web.names()).isEmpty();
	}

	/** Once for both, and not at all by a check. */
	@Test
	void theOrganizationsPoliciesAreReadOnceARunAndOnlyByAFix() {
		web.has("mine", "\"enforcement\": \"active\", " + ONLY_PUSH);
		GITHUB.repository("docs", true, Map.of())
				.has("mine", "\"enforcement\": \"active\", " + ONLY_PUSH);
		GITHUB.has("org", active(ONLY_PUSH, EVERYWHERE));
		var organization = organization(
				null,
				policies("web", Map.of()),
				policies("docs", Map.of())
		);

		var checked = check(false, organization);
		assertThat(checked.repos())
				.filteredOn(entry -> !entry.fixPreview().isEmpty())
				.hasSize(2);
		assertThat(GITHUB.requests()).isEmpty();

		assertThat(failures(run(organization))).isEmpty();
		assertThat(GITHUB.requests()).containsExactly(
				"GET ?per_page=100&has_parents=false",
				"GET /1"
		);
	}

	@Test
	void nobodyReadsThemForAWriteThatKeepsTheBlock() {
		web.has("mine", "\"enforcement\": \"active\", " + ONLY_PUSH);

		assertThat(
				failures(
						run(
								organization(
										null,
										policies(
												"web",
												Map.of("other", ownStrict())
										)
								)
						)
				)
		).isEmpty();
		assertThat(GITHUB.requests()).isEmpty();
	}

	@Test
	void policiesOfTheOrganizationThatCannotBeReadHoldTheWrite() {
		web.has("mine", "\"enforcement\": \"active\", " + ONLY_PUSH);
		GITHUB.answerListWith(403);

		assertThat(failures(run(organization(null, policies("web", Map.of())))))
				.singleElement()
				.asString()
				.contains(
						"could not read whether the policies of acme",
						"HTTP 403",
						"allowUnguardedPullRequestTarget = true"
				);
		assertThat(web.writes()).isEmpty();
	}

	@Test
	void theRepositorysFlagAllowsTheWriteWithoutReading() {
		web.has("mine", "\"enforcement\": \"active\", " + ONLY_PUSH);
		GITHUB.answerListWith(403);

		assertThat(
				failures(
						run(
								organization(
										null,
										policies(
												"web",
												Map.of()
										).withAllowUnguardedPullRequestTarget(
												true
										)
								)
						)
				)
		).isEmpty();
		assertThat(web.names()).isEmpty();
	}

	/** The config empties both, and the organization's stays by a failure. */
	@Test
	void aDeclaredOrganizationIsNoGuaranteeWhenItsWriteFailed() {
		web.has("mine", "\"enforcement\": \"active\", " + ONLY_PUSH);
		GITHUB.has(
				"try",
				"\"enforcement\": \"evaluate\", " + ONLY_PUSH + ", "
						+ named("web")
		);
		GITHUB.refuse((_, _) -> true);

		assertThat(
				failures(run(organization(Map.of(), policies("web", Map.of()))))
		).hasSize(2);
		assertThat(GITHUB.openNow()).isEmpty();
	}

	/** Nor when {@code managed} leaves its policies out. */
	@Test
	void aDeclaredOrganizationIsNoGuaranteeWhenItIsNotManaged() {
		web.has("mine", "\"enforcement\": \"active\", " + ONLY_PUSH);
		GITHUB.has(
				"try",
				"\"enforcement\": \"evaluate\", " + ONLY_PUSH + ", "
						+ EVERYWHERE
		);
		var organization = organization(
				Map.of("block", strict()),
				policies("web", Map.of())
		).withManaged(
				new Drifty.OrgManaged(
						Drifty.ManageMode.ONLY,
						List.of(Drifty.OrgGroupName.ORG_AI_SCAN)
				)
		);

		assertThat(failures(run(organization))).singleElement()
				.asString()
				.contains("have lifted GitHub's block: try");
		assertThat(web.writes()).isEmpty();
	}

	/** Then nobody writes the policies it declares. */
	@Test
	void aRepositoryWhosePoliciesAreNotManagedHoldsNothingBack() {
		var labels = strict(
				ActionsPolicyEvent.PUSH,
				ActionsPolicyEvent.PULL_REQUEST_TARGET
		);
		var organization = organization(
				Map.of("labels", labels),
				policies("web", Map.of("own", ownStrict()))
		);
		var only = new Drifty.Managed(
				Drifty.ManageMode.ONLY,
				List.of(Drifty.GroupName.ARCHIVED)
		);

		assertThat(
				failures(
						run(
								organization.withRepositories(
										organization.repositories.stream()
												.map(it -> it.withManaged(only))
												.toList()
								)
						)
				)
		).isEmpty();
	}

	/**
	 * The organization's policies block r* and web's own l*, and either level
	 * alone opens the other's path. No order is safe across both, so each waits
	 * for the other, until a policy of web blocks the event for a while.
	 */
	@Test
	void levelsThatWaitForEachOtherSayHowToEndIt() {
		var both = List.of(
				ActionsPolicyEvent.PUSH,
				ActionsPolicyEvent.PULL_REQUEST_TARGET
		);
		var labels = List.of(".github/workflows/l*");
		var releases = List.of(".github/workflows/r*");
		var policies = Map.of(
				"rest",
				strict().withExcludeWorkflows(labels),
				"labels",
				strict().withIncludeWorkflows(labels).withAllowedEvents(both)
		);
		var own = Map.of(
				"but-releases",
				ownStrict().withExcludeWorkflows(releases),
				"releases",
				ownStrict().withIncludeWorkflows(releases)
						.withAllowedEvents(both)
		);
		var organization = organization(policies, policies("web", own));

		run(organization);
		String wayOut = "the two levels contradict each other in web: each leaves pull_request_target open for a workflow where the other blocks it, so neither exception has any effect. Take one of them out of the config. To keep both, declare an active policy for every workflow of web that allows every event you use except pull_request_target, run --fix until it reports nothing, and take that policy out again";
		assertThat(failures(run(organization))).anySatisfy(
				message -> assertThat(message)
						.startsWith("org_actions_policies.labels")
						.contains(
								"have yet to be written: but-releases of web.",
								wayOut
						)
		)
				.anySatisfy(
						message -> assertThat(message)
								.startsWith("actions_policies.")
								.contains(
										"have yet to be written: rest of acme.",
										wayOut
								)
								.doesNotContain("allowUnguarded")
				);
		assertNothingOpen();

		var meanwhile = new HashMap<>(own);
		meanwhile.put(
				"meanwhile",
				ownStrict().withAllowedEvents(
						Stream.of(ActionsPolicyEvent.values())
								.filter(
										event -> event != ActionsPolicyEvent.PULL_REQUEST_TARGET
								)
								.toList()
				)
		);
		var closed = organization(policies, policies("web", meanwhile));
		run(closed);
		assertThat(failures(run(closed))).isEmpty();
		assertThat(failures(run(organization))).isEmpty();
		assertThat(web.names())
				.containsExactlyInAnyOrder("but-releases", "releases");
		assertThat(GITHUB.names()).containsExactlyInAnyOrder("rest", "labels");
		assertThat(GITHUB.open()).allSatisfy(
				open -> assertThat(open).noneMatch(it -> it.startsWith("web:"))
		);
	}

	/** Neither exception has any effect, so one can go. */
	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	void levelsStopWaitingOnceOneOfThemDropsItsException(boolean own) {
		var both = List.of(
				ActionsPolicyEvent.PUSH,
				ActionsPolicyEvent.PULL_REQUEST_TARGET
		);
		var policies = Map.of(
				"rest",
				strict().withExcludeWorkflows(List.of(LABEL)),
				"labels",
				strict().withIncludeWorkflows(List.of(LABEL))
						.withAllowedEvents(both)
		);
		var its = Map.of(
				"most",
				ownStrict().withExcludeWorkflows(List.of(RELEASE)),
				"releases",
				ownStrict().withIncludeWorkflows(List.of(RELEASE))
						.withAllowedEvents(both)
		);
		var organization = organization(policies, policies("web", its));
		run(organization);
		assertThat(failures(run(organization))).isNotEmpty();

		var repaired = own
				? organization(
						policies,
						policies("web", Map.of("most", ownStrict()))
				)
				: organization(Map.of("rest", strict()), policies("web", its));
		run(repaired);
		assertThat(failures(run(repaired))).isEmpty();
		assertThat(GITHUB.open()).allSatisfy(
				open -> assertThat(open).noneMatch(it -> it.startsWith("web:"))
		);
	}

	/**
	 * lib does not have the property kind, but drifty cannot know that. If it
	 * had, the organization's policy by that property would block what lib's
	 * own let in, so each level waits for the other (seed 2000926 of
	 * PullRequestTargetFuzzTest).
	 */
	@Test
	void levelsThatOnlyMayWaitForEachOtherAreNotSaidToContradict() {
		GITHUB.repository("lib", true, Map.of("tier", "one"));
		GITHUB.has("a", active(ONLY_PUSH, byProperty("tier", "one")));
		GITHUB.has(
				"d",
				"\"enforcement\": \"evaluate\", " + ONLY_PUSH + ", "
						+ byProperty("tier", "one")
		);
		var both = List.of(
				ActionsPolicyEvent.PUSH,
				ActionsPolicyEvent.PULL_REQUEST_TARGET
		);
		var policies = Map.of(
				"a",
				strictWhere("kind", "x"),
				"c",
				strict().withAllowedEvents(both),
				"d",
				strictWhere("tier", "one")
						.withEnforcement(RulesetEnforcement.EVALUATE)
		);
		var own = Map.of(
				"most",
				ownStrict().withExcludeWorkflows(List.of(LABEL)),
				"labels",
				ownStrict().withIncludeWorkflows(List.of(LABEL))
						.withAllowedEvents(both)
		);
		var organization = organization(policies, policies("lib", own));

		run(organization);
		assertThat(failures(run(organization))).isNotEmpty()
				.anySatisfy(
						message -> assertThat(message).contains(
								"the two levels may contradict each other in lib, whose custom properties drifty does not know: "
						)
				)
				.noneMatch(it -> it.contains("levels contradict"));

		var meanwhile = new HashMap<>(own);
		meanwhile.put("meanwhile", ownStrict());
		var closed = organization(policies, policies("lib", meanwhile));
		run(closed);
		assertThat(failures(run(closed))).isEmpty();
		assertThat(failures(run(organization))).isEmpty();
		assertThat(GITHUB.openNow()).filteredOn(it -> it.startsWith("lib:"))
				.containsExactly("lib:label.yaml");
	}

	/** "Until it reports nothing" would never come. */
	@Test
	void whereThePoliciesCannotBeReadNoWayOutIsGiven() {
		web.has("mine", "\"enforcement\": \"active\", " + ONLY_PUSH);
		GITHUB.answerListWith(403);

		assertThat(
				failures(
						run(
								organization(
										Map.of("events", strict()),
										policies("web", Map.of())
								)
						)
				)
		).filteredOn(message -> message.startsWith("actions_policies."))
				.singleElement()
				.asString()
				.contains(
						"HTTP 403",
						"have yet to be written: events of acme. Let the token read them, or keep an active policy with allowedEvents for every workflow in the repository"
				)
				.doesNotContain("run --fix until");
	}

	/** The same where a repository's cannot. */
	@Test
	void whereARepositorysPoliciesCannotBeReadNoWayOutIsGivenEither() {
		web.answerListWith(403);
		var labels = strict(
				ActionsPolicyEvent.PUSH,
				ActionsPolicyEvent.PULL_REQUEST_TARGET
		);
		var organization = organization(
				Map.of("labels", labels),
				Desired.repository("web")
		);
		var declared = organization.withRepositories(
				List.of(policies("web", Map.of("own", ownStrict())))
		);

		assertThat(
				check(true, declared).orgs()
						.stream()
						.flatMap(entry -> entry.fixReports().stream())
						.map(CheckResult.FixReport::message)
		).singleElement()
				.asString()
				.contains("could not read whether web", "own of web")
				.doesNotContain("run --fix until");
	}

	// ─── Helpers
	// ──────────────────────────────────────────────────────────

	private static void assertNothingOpen() {
		assertThat(GITHUB.open())
				.allSatisfy(open -> assertThat(open).isEmpty());
		assertThat(GITHUB.openNow()).isEmpty();
	}

	private static String active(String rules, String conditions) {
		return "\"enforcement\": \"active\", " + rules + ", " + conditions;
	}

	private static String named(String repository) {
		return EVERYWHERE.replace(
				"\"repository_name\": {\"include\": [\"~ALL\"]",
				"\"repository_name\": {\"include\": [\"" + repository + "\"]"
		);
	}

	private static String byProperty(String name, String value) {
		return conditions(
				"""
						"repository_property": {"include": [{"name": "%s", "property_values": ["%s"], "source": "custom"}], "exclude": []}"""
						.formatted(name, value)
		);
	}

	private static String conditions(String repositories) {
		return "\"conditions\": {\"workflow_path\": {\"include\": [\"~ALL\"], \"exclude\": []}, "
				+ repositories + "}";
	}

	private static Drifty.OrgActionsPolicy strict(
			ActionsPolicyEvent... events
	) {
		return Desired.orgActionsPolicy()
				.withRepositoryNameInclude(List.of("~ALL"))
				.withAllowedEvents(
						events.length == 0 ? List.of(ActionsPolicyEvent.PUSH)
								: List.of(events)
				);
	}

	private static Drifty.OrgActionsPolicy strictWhere(
			String property,
			String value
	) {
		return strict().withRepositoryNameInclude(List.of())
				.withRepositoryPropertyInclude(
						List.of(
								new Drifty.PropertyCondition(
										property,
										List.of(value),
										"custom"
								)
						)
				);
	}

	private static Drifty.ActionsPolicy ownStrict() {
		return Desired.actionsPolicy()
				.withAllowedEvents(List.of(ActionsPolicyEvent.PUSH))
				.withEnforcement(RulesetEnforcement.ACTIVE);
	}

	private static Drifty.Repository policies(
			String name,
			Map<String, Drifty.ActionsPolicy> policies
	) {
		return Desired.repository(name).withActionsPolicies(policies);
	}

	private static Drifty.Organization organization(
			@Nullable Map<String, Drifty.OrgActionsPolicy> policies,
			Drifty.Repository... repositories
	) {
		return Desired.organization()
				.withActionsPolicies(policies)
				.withRepositories(
						Stream.of(repositories)
								.map(
										it -> it.withManaged(
												new Drifty.Managed(
														Drifty.ManageMode.ONLY,
														List.of(
																Drifty.GroupName.ARCHIVED,
																Drifty.GroupName.ACTIONS_POLICIES
														)
												)
										)
								)
								.toList()
				)
				.withManaged(
						new Drifty.OrgManaged(
								Drifty.ManageMode.ONLY,
								List.of(
										Drifty.OrgGroupName.ORG_ACTIONS_POLICIES
								)
						)
				);
	}

	private static CheckResult run(Drifty.Organization organization) {
		return check(true, organization);
	}

	private static CheckResult check(
			boolean fix,
			Drifty.Organization organization
	) {
		var client = new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token"
		);
		try {
			return GitHubCheck.check(
					new DriftyConfig(Map.of("acme", organization), Map.of()),
					client,
					new OrganizationChecker(
							client,
							fix,
							Map.of(),
							new DriftyState()
					),
					new RepositoryChecker(client, fix)
			);
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	private static List<String> failures(CheckResult result) {
		return Stream.concat(result.orgs().stream(), result.repos().stream())
				.peek(entry -> assertThat(entry.error()).isNull())
				.flatMap(entry -> entry.fixReports().stream())
				.filter(report -> !report.fixed())
				.map(CheckResult.FixReport::message)
				.toList();
	}

}
