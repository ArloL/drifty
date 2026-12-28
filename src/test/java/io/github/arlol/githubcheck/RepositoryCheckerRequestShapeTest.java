package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import io.github.arlol.githubcheck.testsupport.GraphQlStub;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.drift.ManagedGroups;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

/**
 * What a check costs GitHub, asserted over WireMock's serve events.
 * <p>
 * Not wall clock: ~95% of a real check is someone else's network, so a timing
 * assertion would flake without saying anything. The two things that actually
 * regress are deterministic — how many requests one repository costs, and how
 * many of them wait on each other. A run of the {@code ArloL} account was 1152
 * requests and 9.5s, of which one repository's own 24-request chain was 6.6s;
 * the ordering assertion below is what would have caught that the day it
 * appeared, and what stops a new drift group from quietly re-serializing
 * {@link RepositoryChecker#fetchState}.
 * <p>
 * <strong>Depth is read off the order requests arrive in, not off the
 * clock.</strong> An earlier version bucketed arrival times into multiples of
 * the stub delay and asserted the bucket count; it passed locally and failed on
 * CI's slower macOS runner, where scheduling smeared one repository's requests
 * across ~300ms and pushed a request into the next bucket. Every stub answers
 * after {@link #DELAY_MILLIS}, so a read that waits on a listing cannot arrive
 * until that listing has answered — and the only assumption left is that the
 * requests waiting on nothing are all <em>sent</em> within one delay, which is
 * a burst of socket writes rather than anything the runner has to schedule
 * fairly.
 */
class RepositoryCheckerRequestShapeTest {

	/**
	 * Long enough that issuing every independent request comfortably fits
	 * inside it on a loaded three-core runner. The suite pays it twice — once
	 * for each level.
	 */
	private static final int DELAY_MILLIS = 700;

	/**
	 * Every request {@code fetchState} sends for a public, organization-owned
	 * repository with one protected branch, one ruleset as declared, one
	 * environment and a Pages site: the GraphQL query, the repository's own
	 * details, the environment listing with two reads below it, Actions secrets
	 * and variables, Dependabot secrets, workflow permissions, the workflows
	 * and their states (one is off, and the query already names the files),
	 * Pages, webhooks, custom property values and its teams.
	 * <p>
	 * No security flags: those with a request of their own are read only when
	 * declared, as {@code RepositorySecurityDetailsTest} pins, and the rest
	 * come with the details. The GraphQL query also answers the rulesets and
	 * their rules, the branch protections, and the collaborators — six requests
	 * and both of the repository's two-level chains, in one. Pages is here only
	 * because the details response says {@code has_pages}; a repository with no
	 * site is not asked, which is the case
	 * {@code RepositoryCheckerFetchStateTest} pins.
	 */
	private static final int ACTIVE_REPOSITORY_REQUESTS = 14;

	/**
	 * A repository the config wants archived is compared on {@code archived}
	 * alone — {@code createDriftGroups} returns that group and no other — and
	 * the account listing already carries that boolean, so {@code checkOne}
	 * sends nothing at all. It used to read every group and drop the answers
	 * (49 archived repositories of one 101-repository account spent 343 of its
	 * 1152 requests that way), then its own details and drop all but one field
	 * of that (51 more).
	 */
	private static final int ARCHIVED_REPOSITORY_REQUESTS = 0;

	/**
	 * The eight reads that may not go out until something else has answered: a
	 * branch's protection and a ruleset's rules on the listing that named them,
	 * an environment's secrets and variables on the environment listing, and on
	 * {@code GET /repos/{owner}/{repo}} the two endpoints that exist only under
	 * an organization — it is what says whether one owns it — Pages, which it
	 * is what says there is a site to ask about, and automated security fixes,
	 * which it is what says are worth asking about.
	 * <p>
	 * A new group whose read waits on another read belongs in this set, and a
	 * new group that reads an endpoint outright does not. Getting that wrong is
	 * the point: it fails here rather than quietly adding a round trip to every
	 * repository in an account.
	 */
	private static final Set<String> WAITS_ON_AN_EARLIER_READ = Set.of(
			"/repos/acme/active/branches/main/protection",
			"/repos/acme/active/rulesets/42",
			"/repos/acme/active/environments/prod/secrets",
			"/repos/acme/active/environments/prod/variables",
			"/repos/acme/active/properties/values",
			"/repos/acme/active/teams",
			"/repos/acme/active/pages",
			// Sent only where the details omit security_and_analysis, and it
			// waits on them to learn that; the fixture carries the section, so
			// nothing here is served under this path.
			"/repos/acme/active/automated-security-fixes"
	);

	private static final Pattern REPOSITORY_PATH = Pattern
			.compile("/repos/acme/([^/]+)");

	/** How the GraphQL query names the repository it is asking about. */
	private static final Pattern GRAPHQL_REPOSITORY = Pattern
			.compile("name: \\\\\"([^\\\\\"]+)\\\\\"");

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(
					// Well above the requests one check sends here, so the
					// only thing that can serialize them is drifty.
					LoopbackWireMock.options().containerThreads(100)
			)
			.build();

	/**
	 * One check, three properties. They share a fetch because each one costs
	 * two stub delays, and nothing about them needs a fresh account.
	 */
	@Test
	void aCheckSendsEachRepositoryOneLevelOfWaitingAndNoMore()
			throws Exception {
		GitHubClient client = new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"t"
		);
		stubAccount();

		new RepositoryChecker(client, false).check(
				"acme",
				client.listOrgRepos("acme").orElseThrow(),
				List.of(
						Desired.repository("active")
								.withRulesets(
										Map.of("main-rules", Desired.ruleset())
								),
						Desired.repository("frozen").withArchived(true)
				)
		);

		// "frozen" is absent rather than present with a zero: nothing was
		// sent under it, so there is no serve event to count.
		assertThat(requestsPerRepository())
				.as("what each repository's shape costs")
				.containsExactlyInAnyOrderEntriesOf(
						Map.of("active", ACTIVE_REPOSITORY_REQUESTS)
				);

		assertThat(firstWaitingRead()).as(
				"every read that waits on nothing goes out before any read that waits"
		).isGreaterThanOrEqualTo(independentReads());

		// Guards the guard: a checker that sent these one at a time would
		// satisfy the ordering above trivially, every "level" holding one
		// request. What says the fan-out is real is that they overlapped.
		assertThat(maxInFlight("active"))
				.as("one repository's independent reads overlap")
				.isGreaterThanOrEqualTo(7);
	}

	/**
	 * What an export pays, which reads what a check asks for only when the
	 * config declares it: the policy, the retention, the autolinks, the labels,
	 * the deploy keys, the Actions policies, the Codespaces secrets, the
	 * secrets and variables of Copilot's agent, the OIDC subject claim, the two
	 * limits of the Actions cache, Copilot's code review, Code Quality and
	 * three security settings with everything else, the allow-list behind the
	 * policy, each Actions policy behind their list, and the approval for
	 * outsiders' pull requests, their limit and its exemptions behind the
	 * details that say the repository is public. Who may open issues and the
	 * Sponsor button come with the GraphQL query and cost none. Custom roles
	 * cost none here either, as the repository has no collaborators.
	 */
	@Test
	void anExportReadsWhatIsOptInWithoutAThirdLevel() throws Exception {
		stubAccount();

		new RepositoryStateReader(
				new GitHubClient(wm.getRuntimeInfo().getHttpBaseUrl(), "t"),
				FetchFailures.STRICT
		).fetchState(
				new RepoRef("acme", "active"),
				ManagedGroups.all(Drifty.GroupName.class),
				false,
				Set.of(),
				false,
				OptInReads.ALL
		);

		assertThat(requestsPerRepository()).containsExactly(
				Map.entry("active", ACTIVE_REPOSITORY_REQUESTS + 24)
		);
		String policy = "/repos/acme/active/actions/permissions";
		// Nine reads of the check wait on nothing, and these eighteen join
		// them.
		assertThat(arrivalOrder().subList(0, 27))
				.contains(
						policy,
						policy + "/artifact-and-log-retention",
						"/repos/acme/active/autolinks",
						"/repos/acme/active/actions/policies",
						"/repos/acme/active/labels",
						"/repos/acme/active/keys",
						"/repos/acme/active/codespaces/secrets",
						"/repos/acme/active/agents/secrets",
						"/repos/acme/active/agents/variables",
						"/repos/acme/active/actions/oidc/customization/sub",
						"/repos/acme/active/actions/cache/retention-limit",
						"/repos/acme/active/actions/cache/storage-limit",
						"/repos/acme/active/copilot/code-review/settings",
						"/repos/acme/active/code-quality/setup",
						"/repos/acme/active/code-scanning/ai-scan",
						"/repos/acme/active/immutable-releases",
						"/repos/acme/active/private-vulnerability-reporting",
						"/repos/acme/active/code-scanning/default-setup"
				)
				.doesNotContain(
						policy + "/selected-actions",
						policy + "/fork-pr-contributor-approval",
						"/repos/acme/active/actions/policies/1",
						"/repos/acme/active/interaction-limits/pulls/creation-cap",
						"/repos/acme/active/interaction-limits/pulls/bypass-list"
				);
		// Two levels: the last request leaves before a third could start.
		List<LoggedRequest> sent = events();
		assertThat(
				sent.getLast().getLoggedDate().getTime()
						- sent.getFirst().getLoggedDate().getTime()
		).isLessThan(2L * DELAY_MILLIS);
	}

	/**
	 * A private repository is asked for its sharing, its fork workflows and
	 * Dependabot's runner instead of the approval, and all three wait on the
	 * details for the visibility.
	 */
	@Test
	void anExportReadsAPrivateRepositorysActionsWithoutAThirdLevel()
			throws Exception {
		stubAccount();
		wm.stubFor(
				get(urlPathMatching("/repos/acme/active")).willReturn(
						delayed(
								details().replace(
										"\"visibility\": \"public\"",
										"\"visibility\": \"private\""
								)
						)
				)
		);

		new RepositoryStateReader(
				new GitHubClient(wm.getRuntimeInfo().getHttpBaseUrl(), "t"),
				FetchFailures.STRICT
		).fetchState(
				new RepoRef("acme", "active"),
				ManagedGroups.of(
						new Drifty.Managed(
								Drifty.ManageMode.ONLY,
								List.of(
										Drifty.GroupName.ACTIONS_ACCESS_LEVEL,
										Drifty.GroupName.DEPENDABOT_RUNNER,
										Drifty.GroupName.FORK_PULL_REQUEST_APPROVAL,
										Drifty.GroupName.PRIVATE_FORK_PULL_REQUEST_WORKFLOWS
								)
						)
				),
				false,
				Set.of(),
				false,
				OptInReads.ALL
		);

		String policy = "/repos/acme/active/actions/permissions";
		assertThat(arrivalOrder()).startsWith("/repos/acme/active")
				.containsExactlyInAnyOrder(
						"/repos/acme/active",
						"/repos/acme/active/dependabot/runner-settings",
						policy + "/access",
						policy + "/fork-pr-workflows-private-repos"
				);
		assertThat(maxInFlight("active")).isEqualTo(3);
	}

	/**
	 * What a repository costs whose lists the query cuts off: one request each
	 * for the ruleset, the collaborators and the declared branch the cut hides,
	 * all three sent together once the query has answered.
	 */
	@Test
	void readingWhatTheQueryCutOffCostsOneLevel() throws Exception {
		GitHubClient client = new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"t"
		);
		stubAccount();
		stubCutOffLists();

		var entry = new RepositoryChecker(client, false).check(
				"acme",
				client.listOrgRepos("acme").orElseThrow(),
				List.of(
						Desired.repository("active")
								.withBranchProtections(
										Map.of(
												"release/9",
												Desired.branchProtection()
										)
								)
				)
		)
				.stream()
				.filter(checked -> checked.name().equals("active"))
				.findFirst()
				.orElseThrow();

		assertThat(entry.error()).isNull();
		assertThat(requestsPerRepository())
				.containsEntry("active", ACTIVE_REPOSITORY_REQUESTS + 3);
		long query = 0;
		var followUps = new ArrayList<Long>();
		for (LoggedRequest request : events()) {
			long received = request.getLoggedDate().getTime();
			if (request.getUrl().endsWith("/rulesets/42")
					|| request.getUrl().contains("/collaborators")
					|| request.getBodyAsString()
							.contains("ref(qualifiedName")) {
				followUps.add(received);
			} else if (request.getUrl().equals("/graphql")) {
				query = received;
			}
		}
		// Waiting on each other would put a whole delay between them.
		assertThat(followUps).hasSize(3);
		assertThat(followUps.getFirst()).isGreaterThan(query);
		assertThat(followUps.getLast() - followUps.getFirst())
				.isLessThan(DELAY_MILLIS);
	}

	/**
	 * GraphQL leaves out rules without a word, so each ruleset {@code --fix}
	 * would delete or change is asked for over REST, and one that matches is
	 * not. All are sent together once the query has answered.
	 */
	@Test
	void eachRulesetAFixWouldWriteCostsOneRequestAtTheSecondLevel()
			throws Exception {
		GitHubClient client = new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"t"
		);
		stubAccount();
		String ruleset = """
				{"databaseId": %d, "name": "%s", "target": "BRANCH",
				 "enforcement": "ACTIVE",
				 "source": {"__typename": "Repository"},
				 "bypassActors": {"nodes": []}, "rules": {"nodes": []}}
				""";
		wm.stubFor(
				post(urlPathEqualTo("/graphql")).willReturn(
						delayed(
								GraphQlStub.sections(
										ruleset.formatted(42, "extra") + ","
												+ ruleset.formatted(
														43,
														"differs"
												) + ","
												+ ruleset.formatted(
														44,
														"matches"
												),
										null,
										null,
										false
								)
						)
				)
		);
		wm.stubFor(
				get(urlPathMatching("/repos/acme/active/rulesets/4[234]"))
						.willReturn(delayed("""
								{"id": 42, "name": "any", "target": "branch",
								 "enforcement": "active", "bypass_actors": [],
								 "source_type": "Repository", "rules": []}
								"""))
		);

		new RepositoryChecker(client, false).check(
				"acme",
				client.listOrgRepos("acme").orElseThrow(),
				List.of(
						Desired.repository("active")
								.withManaged(
										new Drifty.Managed(
												Drifty.ManageMode.ONLY,
												List.of(
														Drifty.GroupName.RULESETS
												)
										)
								)
								.withRulesets(
										Map.of(
												"differs",
												Desired.ruleset()
														.withDeletion(true),
												"matches",
												Desired.ruleset()
										)
								)
				)
		);

		assertThat(arrivalOrder())
				.filteredOn(path -> path.contains("/rulesets/"))
				.containsExactlyInAnyOrder(
						"/repos/acme/active/rulesets/42",
						"/repos/acme/active/rulesets/43"
				);
		List<Long> sent = events().stream()
				.filter(request -> request.getUrl().contains("/rulesets/"))
				.map(request -> request.getLoggedDate().getTime())
				.toList();
		assertThat(sent.getLast() - sent.getFirst()).isLessThan(DELAY_MILLIS);
	}

	private static void stubCutOffLists() {
		String cut = "\"pageInfo\": {\"hasNextPage\": true}";
		wm.stubFor(
				post(urlPathEqualTo("/graphql")).willReturn(
						delayed(
								GraphQlStub.withRuleFlags(
										"""
												{"data": {
												  "rs": {"rulesets": {"nodes": [{
												      "databaseId": 42, "name": "main-rules",
												      "target": "BRANCH", "enforcement": "ACTIVE",
												      "source": {"__typename": "Repository"},
												      "bypassActors": {CUT, "nodes": []},
												      "rules": {"nodes": []}
												  }]}},
												  "bp": {"branchProtectionRules": {"nodes": [{
												      "pattern": "release/*",
												      "matchingRefs": {CUT, "nodes": [{"name": "release/1"}]}
												  }]}},
												  "br": {
												      "defaultBranchRef": {"name": "main", "refUpdateRule": null},
												      "refs": {"nodes": [
												          {"name": "main", "refUpdateRule": null},
												          {"name": "release/1", "refUpdateRule": {"pattern": "release/*"}}
												      ]}
												  },
												  "co": {"collaborators": {CUT, "edges": []}},
												  "va": {"hasVulnerabilityAlertsEnabled": false},
												  "wf": {"object": null}
												}}
												"""
												.replace("CUT", cut)
								)
						)
				)
		);
		wm.stubFor(
				post(urlPathEqualTo("/graphql")).atPriority(1)
						.withRequestBody(containing("ref(qualifiedName"))
						.willReturn(
								delayed(
										"{\"data\": {\"repository\": {\"b0\": {\"branchProtectionRule\": {\"pattern\": \"release/*\"}}}}}"
								)
						)
		);
		wm.stubFor(
				get(
						urlPathEqualTo("/repos/acme/active/rulesets/42")
				).willReturn(delayed("""
						{"id": 42, "name": "main-rules", "target": "branch",
						 "enforcement": "active", "source_type": "Repository",
						 "bypass_actors": [], "rules": []}
						"""))
		);
		wm.stubFor(
				get(urlPathEqualTo("/repos/acme/active/collaborators"))
						.willReturn(delayed("[]"))
		);
	}

	// ─── Reading the serve events
	// ──────────────────────────────────────

	/**
	 * How many requests arrived before the first one that had to wait for an
	 * earlier read. With the fan-out intact this is every independent request;
	 * re-serialize {@code fetchState} and it collapses to a handful.
	 */
	private static int firstWaitingRead() {
		List<String> order = arrivalOrder();
		int first = order.size();
		for (int i = 0; i < order.size(); i++) {
			if (WAITS_ON_AN_EARLIER_READ.contains(order.get(i))) {
				first = i;
				break;
			}
		}
		return first;
	}

	/** The requests of both repositories that wait on nothing. */
	private static int independentReads() {
		return ACTIVE_REPOSITORY_REQUESTS + ARCHIVED_REPOSITORY_REQUESTS
				- WAITS_ON_AN_EARLIER_READ.size();
	}

	/** Every repository request's path, in the order GitHub received it. */
	private static List<String> arrivalOrder() {
		return events().stream().map(LoggedRequest::getUrl).map(url -> {
			int query = url.indexOf('?');
			return query < 0 ? url : url.substring(0, query);
		}).toList();
	}

	private static Map<String, Integer> requestsPerRepository() {
		Map<String, Integer> counts = new LinkedHashMap<>();
		events().forEach(request -> {
			String repository = repositoryOf(request);
			if (repository != null) {
				counts.merge(repository, 1, Integer::sum);
			}
		});
		return counts;
	}

	/**
	 * Which repository a request was sent for. The GraphQL query names it in
	 * its body rather than its URL, and it counts against the repository like
	 * any other request it replaced.
	 */
	private static String repositoryOf(LoggedRequest request) {
		Matcher path = REPOSITORY_PATH.matcher(request.getUrl());
		if (path.lookingAt()) {
			return path.group(1);
		}
		Matcher named = GRAPHQL_REPOSITORY.matcher(request.getBodyAsString());
		return named.find() ? named.group(1) : null;
	}

	/**
	 * The most of one repository's requests that were in flight at the same
	 * moment. WireMock logs a request when it arrives and holds it for
	 * {@link #DELAY_MILLIS}, so requests logged inside one delay of each other
	 * overlapped.
	 */
	private static int maxInFlight(String repository) {
		List<Long> received = new ArrayList<>();
		events().forEach(request -> {
			if (repository.equals(repositoryOf(request))) {
				received.add(request.getLoggedDate().getTime());
			}
		});
		return received.stream()
				.mapToInt(
						start -> (int) received.stream()
								.filter(
										other -> other >= start
												&& other < start + DELAY_MILLIS
								)
								.count()
				)
				.max()
				.orElseThrow();
	}

	/**
	 * Every repository request, oldest first. The account listing is not one of
	 * them — it belongs to no repository and is what the checker starts from.
	 */
	private static List<LoggedRequest> events() {
		return wm.getAllServeEvents()
				.stream()
				.map(ServeEvent::getRequest)
				.filter(request -> repositoryOf(request) != null)
				.sorted(Comparator.comparing(LoggedRequest::getLoggedDate))
				.collect(Collectors.toList());
	}

	// ─── The account
	// ─────────────────────────────────────────────────────

	/**
	 * One organization with two repositories: an active public one, which reads
	 * every group, and an archived one the config also wants archived, which
	 * reads none.
	 */
	private static void stubAccount() {
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme/repos")).willReturn(
						delayed(
								"""
										[
										  {"name": "active", "archived": false, "visibility": "public"},
										  {"name": "frozen", "archived": true, "visibility": "public"}
										]
										"""
						)
				)
		);
		wm.stubFor(
				get(urlPathMatching("/repos/acme/[^/]+"))
						.willReturn(delayed(details()))
		);
		stubSecurityFlags();
		stubListings();
		stubFlatReads();
	}

	private static void stubSecurityFlags() {
		wm.stubFor(
				get(
						urlPathMatching(
								"/repos/acme/[^/]+/automated-security-fixes"
						)
				).willReturn(delayed("{\"enabled\": false}"))
		);
		wm.stubFor(
				get(
						urlPathMatching("/repos/acme/[^/]+/immutable-releases")
				).willReturn(
						delayed(
								"{\"enabled\": false, \"enforced_by_owner\": false}"
						)
				)
		);
		wm.stubFor(
				get(
						urlPathMatching(
								"/repos/acme/[^/]+/private-vulnerability-reporting"
						)
				).willReturn(delayed("{\"enabled\": false}"))
		);
		wm.stubFor(
				get(
						urlPathMatching(
								"/repos/acme/[^/]+/code-scanning/default-setup"
						)
				).willReturn(delayed("{\"state\": \"not-configured\"}"))
		);
	}

	/**
	 * The one query for four groups, and the listing whose reads still wait on
	 * it.
	 */
	private static void stubListings() {
		wm.stubFor(
				post(urlPathEqualTo("/graphql")).willReturn(
						delayed(
								GraphQlStub.withRuleFlags(
										"""
												{"data": {
												  "rs": {"rulesets": {"nodes": [{
												      "databaseId": 42, "name": "main-rules",
												      "target": "BRANCH", "enforcement": "ACTIVE",
												      "source": {"__typename": "Repository"},
												      "bypassActors": {"nodes": []},
												      "rules": {"nodes": []}
												  }]}},
												  "bp": {"branchProtectionRules": {"nodes": [{
												      "pattern": "main",
												      "matchingRefs": {"nodes": [{"name": "main"}]},
												      "requiresStatusChecks": false,
												      "requiresApprovingReviews": false,
												      "restrictsPushes": false
												  }]}},
												  "co": {"collaborators": {"edges": []}},
												  "va": {"hasVulnerabilityAlertsEnabled": false},
												  "wf": {"object": {"entries": [{"name": "nightly.yaml"}]}},
												  "ic": {"id": "R_1", "issueCreationPolicy": "ALL"},
												  "sp": {"id": "R_1", "hasSponsorshipsEnabled": false}
												}}
												"""
								)
						)
				)
		);
		wm.stubFor(
				get(
						urlPathMatching("/repos/acme/[^/]+/environments")
				).willReturn(
						delayed("{\"environments\": [{\"name\": \"prod\"}]}")
				)
		);
		wm.stubFor(
				get(
						urlPathMatching(
								"/repos/acme/[^/]+/environments/prod/secrets"
						)
				).willReturn(delayed("{\"secrets\": []}"))
		);
		wm.stubFor(
				get(
						urlPathMatching(
								"/repos/acme/[^/]+/environments/prod/variables"
						)
				).willReturn(delayed("{\"variables\": []}"))
		);
	}

	private static void stubFlatReads() {
		wm.stubFor(
				get(
						urlPathMatching(
								"/repos/acme/[^/]+/actions/oidc/customization/sub"
						)
				).willReturn(delayed("""
						{"use_default": true, "use_immutable_subject": false}
						"""))
		);
		wm.stubFor(
				get(
						urlPathMatching(
								"/repos/acme/[^/]+/actions/cache/retention-limit"
						)
				).willReturn(delayed("{\"max_cache_retention_days\": 7}"))
		);
		wm.stubFor(
				get(
						urlPathMatching(
								"/repos/acme/[^/]+/actions/cache/storage-limit"
						)
				).willReturn(delayed("{\"max_cache_size_gb\": 10}"))
		);
		wm.stubFor(
				get(
						urlPathMatching(
								"/repos/acme/[^/]+/interaction-limits/pulls/creation-cap"
						)
				).willReturn(delayed("""
						{"enabled": false, "max_open_pull_requests": 1,
						 "include_drafts": false}
						"""))
		);
		wm.stubFor(
				get(
						urlPathMatching(
								"/repos/acme/[^/]+/interaction-limits/pulls/bypass-list"
						)
				).willReturn(delayed("[]"))
		);
		wm.stubFor(
				get(urlPathMatching("/repos/acme/[^/]+/keys"))
						.willReturn(delayed("[]"))
		);
		wm.stubFor(
				get(
						urlPathMatching(
								"/repos/acme/[^/]+/copilot/code-review/settings"
						)
				).willReturn(
						delayed(
								"""
										{"review_effort": {"configured": null, "effective": "balanced"},
										 "available_review_efforts": ["adaptive", "lite", "balanced", "max"],
										 "severity_filter": "no_filter", "custom_instructions_enabled": true,
										 "mcp_enabled": true, "cross_repo_context_enabled": true}
										"""
						)
				)
		);
		wm.stubFor(
				get(urlPathMatching("/repos/acme/[^/]+/code-scanning/ai-scan"))
						.willReturn(delayed("{\"pr_scan\": \"disabled\"}"))
		);
		wm.stubFor(
				get(urlPathMatching("/repos/acme/[^/]+/code-quality/setup"))
						.willReturn(
								delayed(
										"""
												{"state": "not-configured", "languages": ["go"],
												 "updated_at": null, "schedule": null, "runner_type": "standard",
												 "runner_label": null, "ai_findings_option": "disabled"}
												"""
								)
						)
		);
		wm.stubFor(
				get(urlPathMatching("/repos/acme/[^/]+/labels"))
						.willReturn(delayed("[]"))
		);
		wm.stubFor(
				get(urlPathMatching("/repos/acme/[^/]+/actions/policies"))
						.willReturn(
								delayed(
										"""
												{"total_count": 2, "policies": [
												  {"id": 1, "name": "a", "source_type": "Repository", "enforcement": "active"},
												  {"id": 2, "name": "b", "source_type": "Repository", "enforcement": "active"}]}
												"""
								)
						)
		);
		wm.stubFor(
				get(urlPathMatching("/repos/acme/[^/]+/actions/policies/[12]"))
						.willReturn(
								delayed(
										"""
												{"id": 1, "name": "a", "source_type": "Repository", "enforcement": "active", "rules": []}
												"""
								)
						)
		);
		wm.stubFor(
				get(urlPathMatching("/repos/acme/[^/]+/autolinks"))
						.willReturn(delayed("[]"))
		);
		wm.stubFor(
				get(urlPathMatching("/repos/acme/[^/]+/actions/permissions"))
						.willReturn(
								delayed(
										"""
												{"enabled": true, "allowed_actions": "selected", "sha_pinning_required": true}
												"""
								)
						)
		);
		wm.stubFor(
				get(
						urlPathMatching(
								"/repos/acme/[^/]+/actions/permissions/selected-actions"
						)
				).willReturn(
						delayed(
								"""
										{"github_owned_allowed": true, "verified_allowed": false, "patterns_allowed": []}
										"""
						)
				)
		);
		wm.stubFor(
				get(
						urlPathMatching(
								"/repos/acme/[^/]+/actions/permissions/fork-pr-contributor-approval"
						)
				).willReturn(delayed("""
						{"approval_policy": "first_time_contributors"}
						"""))
		);
		wm.stubFor(
				get(
						urlPathMatching(
								"/repos/acme/[^/]+/actions/permissions/access"
						)
				).willReturn(delayed("""
						{"access_level": "none"}
						"""))
		);
		wm.stubFor(
				get(
						urlPathMatching(
								"/repos/acme/[^/]+/actions/permissions/fork-pr-workflows-private-repos"
						)
				).willReturn(delayed("""
						{"run_workflows_from_fork_pull_requests": false,
						 "send_write_tokens_to_workflows": false,
						 "send_secrets_and_variables": false,
						 "require_approval_for_fork_pr_workflows": false}
						"""))
		);
		wm.stubFor(
				get(
						urlPathMatching(
								"/repos/acme/[^/]+/actions/permissions/artifact-and-log-retention"
						)
				).willReturn(delayed("""
						{"days": 90, "maximum_allowed_days": 90}
						"""))
		);
		wm.stubFor(
				get(urlPathMatching("/repos/acme/[^/]+/actions/secrets"))
						.willReturn(delayed("{\"secrets\": []}"))
		);
		wm.stubFor(
				get(
						urlPathMatching(
								"/repos/acme/[^/]+/dependabot/runner-settings"
						)
				).willReturn(
						delayed(
								"""
										{"runner_type": "standard", "runner_labels": [], "runner_group": null}
										"""
						)
				)
		);
		wm.stubFor(
				get(urlPathMatching("/repos/acme/[^/]+/agents/secrets"))
						.willReturn(delayed("{\"secrets\": []}"))
		);
		wm.stubFor(
				get(urlPathMatching("/repos/acme/[^/]+/agents/variables"))
						.willReturn(delayed("{\"variables\": []}"))
		);
		wm.stubFor(
				get(urlPathMatching("/repos/acme/[^/]+/codespaces/secrets"))
						.willReturn(delayed("{\"secrets\": []}"))
		);
		wm.stubFor(
				get(urlPathMatching("/repos/acme/[^/]+/dependabot/secrets"))
						.willReturn(delayed("{\"secrets\": []}"))
		);
		wm.stubFor(
				get(urlPathMatching("/repos/acme/[^/]+/actions/variables"))
						.willReturn(delayed("{\"variables\": []}"))
		);
		wm.stubFor(
				get(
						urlPathMatching(
								"/repos/acme/[^/]+/actions/permissions/workflow"
						)
				).willReturn(
						delayed(
								"{\"default_workflow_permissions\": \"read\","
										+ " \"can_approve_pull_request_reviews\": false}"
						)
				)
		);
		wm.stubFor(
				get(
						urlPathMatching("/repos/acme/[^/]+/actions/workflows")
				).willReturn(delayed("""
						{"workflows": [{"id": 1, "state": "disabled_inactivity",
						  "path": ".github/workflows/nightly.yaml"}]}
						"""))
		);
		wm.stubFor(
				get(urlPathMatching("/repos/acme/[^/]+/hooks"))
						.willReturn(delayed("[]"))
		);
		wm.stubFor(
				get(urlPathMatching("/repos/acme/[^/]+/pages"))
						.willReturn(delayedStatus(404))
		);
		wm.stubFor(
				get(urlPathMatching("/repos/acme/[^/]+/properties/values"))
						.willReturn(delayed("[]"))
		);
		wm.stubFor(
				get(urlPathMatching("/repos/acme/[^/]+/teams"))
						.willReturn(delayed("[]"))
		);
	}

	private static ResponseDefinitionBuilder delayed(String body) {
		return okJson(body).withFixedDelay(DELAY_MILLIS);
	}

	private static ResponseDefinitionBuilder delayedStatus(int status) {
		return aResponse().withStatus(status).withFixedDelay(DELAY_MILLIS);
	}

	/**
	 * Organization-owned, which is what makes {@code /teams} and
	 * {@code /properties/values} worth sending — the two reads that wait on
	 * this response rather than on a listing.
	 */
	private static String details() {
		return """
				{
					"id": 1,
					"name": "repo",
					"owner": {"login": "acme", "type": "Organization"},
					"private": false,
					"fork": false,
					"archived": false,
					"disabled": false,
					"is_template": false,
					"visibility": "public",
					"default_branch": "main",
					"has_issues": true,
					"has_projects": true,
					"has_wiki": true,
					"has_discussions": false,
					"has_pages": true,
					"allow_forking": true,
					"web_commit_signoff_required": false,
					"allow_squash_merge": true,
					"allow_merge_commit": true,
					"allow_rebase_merge": true,
					"allow_auto_merge": false,
					"delete_branch_on_merge": false,
					"allow_update_branch": false,
					"security_and_analysis": {
						"dependabot_security_updates": {"status": "disabled"}
					}
				}
				""";
	}

}
