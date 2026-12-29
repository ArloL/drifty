package io.github.arlol.githubcheck.client;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.channels.UnresolvedAddressException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import com.fasterxml.jackson.databind.JsonNode;

import org.jspecify.annotations.Nullable;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import net.jcip.annotations.Immutable;

@Immutable
public class GitHubClient {

	private static final String PATH_VULNERABILITY_ALERTS = "/vulnerability-alerts";
	private static final String PATH_AUTOMATED_SECURITY_FIXES = "/automated-security-fixes";
	private static final String PATH_SIGNATURES = "/required_signatures";
	private static final String PATH_IMMUTABLE_RELEASES = "/immutable-releases";
	private static final String PATH_ORG_IMMUTABLE_RELEASES = "/settings"
			+ PATH_IMMUTABLE_RELEASES;
	private static final String PATH_PRIVATE_VULNERABILITY_REPORTING = "/private-vulnerability-reporting";
	private static final String PATH_ACTIONS_PERMISSIONS = "/actions/permissions";
	private static final String PATH_SELECTED_ACTIONS = "/selected-actions";
	private static final String PATH_FORK_APPROVAL = "/fork-pr-contributor-approval";
	private static final String PATH_RETENTION = "/artifact-and-log-retention";
	private static final String PATH_ACCESS = "/access";
	private static final String PATH_PRIVATE_FORK_WORKFLOWS = "/fork-pr-workflows-private-repos";
	private static final String PATH_SELF_HOSTED_RUNNERS = "/self-hosted-runners";
	private static final String PATH_OIDC_SUBJECT_CLAIM = "/actions/oidc/customization/sub";
	private static final String PATH_OIDC_CUSTOM_PROPERTIES = "/actions/oidc/customization/properties/repo";
	private static final String PATH_ISSUE_TYPES = "/issue-types";
	private static final String PATH_HOSTED_RUNNERS = "/actions/hosted-runners";
	private static final String PATH_BUDGETS = "/settings/billing/budgets";
	private static final String PATH_ISSUE_FIELDS = "/issue-fields";
	private static final String PATH_ORGANIZATION_ROLES = "/organization-roles";
	private static final String PATH_ACTIONS_POLICIES = "/actions/policies";
	private static final String PATH_CACHE_RETENTION = "/actions/cache/retention-limit";
	private static final String PATH_CACHE_STORAGE = "/actions/cache/storage-limit";
	private static final String PATH_COPILOT_CODE_REVIEW = "/copilot/code-review/settings";
	private static final String PATH_CODE_QUALITY = "/code-quality/setup";
	private static final String PATH_CREATION_CAP = "/interaction-limits/pulls/creation-cap";
	private static final String PATH_BYPASS_LIST = "/interaction-limits/pulls/bypass-list";
	private static final String PATH_DEPENDABOT_RUNNER = "/dependabot/runner-settings";
	private static final String PATH_DEPENDABOT_REPOSITORY_ACCESS = "/dependabot/repository-access";
	private static final String PATH_COPILOT_REVIEW_POLICY = "/copilot/policies/code-review";
	private static final String PATH_COPILOT_REVIEW_SETTINGS = "/copilot/code-review/settings";
	private static final String PATH_COPILOT_CLOUD_AGENT = "/copilot/coding-agent/permissions";
	private static final String PATH_COPILOT_CONTENT_EXCLUSION = "/copilot/content_exclusion";
	private static final String PATH_AI_SCAN = "/code-scanning/ai-scan";
	private static final String PATH_CODE_SCANNING_DEFAULT_SETUP = "/code-scanning/default-setup";

	/**
	 * What GitHub documents as the most concurrent requests one account may
	 * have. Measured higher — 120 simultaneous requests were all answered and
	 * 150 drew refusals — but the documented number is what drifty asks for and
	 * the most {@code GitHubCheck} accepts being told to use.
	 */
	public static final int CONCURRENCY_CEILING = 100;

	/**
	 * GitHub answers over one HTTP/2 connection, and its
	 * SETTINGS_MAX_CONCURRENT_STREAMS is 100. The JDK client does not queue
	 * past that — {@code reserveStream0} throws {@code IOException: too many
	 * concurrent streams} — so the bound has to be ours. It sits here rather
	 * than around the per-repository threads because every caller's requests
	 * share the one connection.
	 * <p>
	 * 100 is therefore the ceiling, and drifty asks for all of it. It spent a
	 * while at 90 — room under the limit for anything else using the same token
	 * — and that margin costs 12%: interleaved three times on a 101-repository
	 * account, 90 permits averaged 2.23s and 100 averaged 1.97s with nothing
	 * refused. A token drifty shares is the case that wants the margin back,
	 * and {@code --max-concurrent-requests} is how it is asked for.
	 * <p>
	 * The number only started to matter once
	 * {@code RepositoryChecker.fetchState} stopped issuing one repository's
	 * requests in series: at 50 permits and a 24-request chain the semaphore
	 * was never the limit, and raising it alone bought 9.5s → 7.9s and nothing
	 * more.
	 */
	public static final int MAX_CONCURRENT_REQUESTS = CONCURRENCY_CEILING;

	/**
	 * How many times one request is re-sent after a rate limit rejected it. A
	 * secondary limit says nothing about the request itself, so handing the
	 * rejection to the caller reports a group as unreadable that was never
	 * read. Three attempts covers the ~60s windows GitHub documents without
	 * turning a token that is genuinely out of budget into a run with no end.
	 */
	private static final int RATE_LIMIT_ATTEMPTS = 3;

	/**
	 * What to wait when GitHub says it is a rate limit but not for how long.
	 * Its own guidance for a secondary limit with no {@code Retry-After} is at
	 * least a minute.
	 */
	private static final Duration UNTIMED_RATE_LIMIT_PAUSE = Duration
			.ofSeconds(60);

	/**
	 * How close two pauses have to be to count as the same one for reporting.
	 * Every thread holding a permit hits the same reset within milliseconds of
	 * the others, and one line per permit says no more than one.
	 */
	private static final long PAUSE_REPORTED_WITHIN_MILLIS = 5_000;

	/**
	 * How long a request has to be held back by the pacer before the run says
	 * so. Near the edge of the window a thread waits milliseconds for the point
	 * ahead of it to age out, which is not news; a wait of this order means the
	 * secondary limit, not the network, is what the run is spending its time
	 * on.
	 */
	private static final long PACING_REPORTED_OVER_MILLIS = 1_000;

	/** The {@code page} query parameter of a {@code Link} header URL. */
	private static final Pattern PAGE_PARAM = Pattern
			.compile("([?&]page=)(\\d+)");

	/** The {@code per_page} query parameter of a listing request URL. */
	private static final Pattern PER_PAGE_PARAM = Pattern
			.compile("[?&]per_page=(\\d+)");

	private static final String HEADER_CONTENT_TYPE = "Content-Type";
	private static final String MEDIA_TYPE_JSON = "application/json";
	private static final String MEDIA_TYPE_GITHUB = "application/vnd.github+json";
	private static final String HEADER_IF_NONE_MATCH = "If-None-Match";

	// ─── Client
	// ──────────────────────────────────────────────────────────────

	private final String baseUrl;
	private final String token;
	private final HttpClient http;
	private final ObjectMapper mapper;
	private final ObjectMapper writing;
	private final Semaphore inFlight;
	/**
	 * A final reference, but not an immutable object: {@link #get} writes to it
	 * on every request. {@code DriftyState} is what backs it, and its own
	 * fields are a {@code ConcurrentHashMap} for the same reason
	 * {@link #inFlight} and {@link #reportedPauseEnd} are mutable — every
	 * thread the checkers run shares it.
	 */
	private final ResponseCache cache;
	/**
	 * What keeps the run inside the secondary limits. Mutable for the reason
	 * {@link #inFlight} is: the schedule it hands out is shared by every thread
	 * the checkers run, and a gate one of them raises has to hold the rest.
	 */
	private final RequestPacer pacer;
	/** {@link #UNTIMED_RATE_LIMIT_PAUSE}, except in tests. */
	private final Duration untimedPause;
	/**
	 * When the pause this client last reported ends — see
	 * {@link #PAUSE_REPORTED_WITHIN_MILLIS}. Mutable, unlike everything else
	 * here, for the same reason {@link #inFlight} is: what it counts is shared
	 * by every thread the checkers run.
	 */
	private final AtomicLong reportedPauseEnd = new AtomicLong();

	/** Whether the run has already said that it is pacing itself. */
	private final AtomicBoolean reportedPacing = new AtomicBoolean();

	public GitHubClient(String token) {
		this("https://api.github.com", token);
	}

	public GitHubClient(String token, ResponseCache cache) {
		this(token, cache, MAX_CONCURRENT_REQUESTS);
	}

	public GitHubClient(
			String token,
			ResponseCache cache,
			int maxConcurrentRequests
	) {
		this("https://api.github.com", token, maxConcurrentRequests, cache);
	}

	public GitHubClient(String baseUrl, String token) {
		this(baseUrl, token, ResponseCache.NONE);
	}

	public GitHubClient(String baseUrl, String token, ResponseCache cache) {
		this(baseUrl, token, MAX_CONCURRENT_REQUESTS, cache);
	}

	GitHubClient(String baseUrl, String token, int maxConcurrentRequests) {
		this(baseUrl, token, maxConcurrentRequests, ResponseCache.NONE);
	}

	GitHubClient(
			String baseUrl,
			String token,
			int maxConcurrentRequests,
			ResponseCache cache
	) {
		this(baseUrl, token, maxConcurrentRequests, cache, new RequestPacer());
	}

	GitHubClient(
			String baseUrl,
			String token,
			int maxConcurrentRequests,
			ResponseCache cache,
			RequestPacer pacer
	) {
		this(
				baseUrl,
				token,
				maxConcurrentRequests,
				cache,
				pacer,
				UNTIMED_RATE_LIMIT_PAUSE
		);
	}

	GitHubClient(
			String baseUrl,
			String token,
			int maxConcurrentRequests,
			ResponseCache cache,
			RequestPacer pacer,
			Duration untimedPause
	) {
		this.baseUrl = baseUrl;
		this.token = token;
		this.inFlight = new Semaphore(maxConcurrentRequests);
		this.cache = cache;
		this.pacer = pacer;
		this.untimedPause = untimedPause;
		this.http = HttpClient.newBuilder()
				.version(HttpClient.Version.HTTP_2)
				.connectTimeout(Duration.ofSeconds(10))
				.build();
		this.mapper = WireMapper.reading();
		this.writing = WireMapper.writing();
	}

	// ─── Public API
	// ──────────────────────────────────────────────────────────

	/**
	 * Opens the connection the whole run shares, before there is a request to
	 * send on it.
	 * <p>
	 * A check starts a hundred requests at once and every one of them waits out
	 * DNS, TCP and TLS on the connection they share: traced on a 101-repository
	 * account the first wave answered in 413ms against the 237ms the rest of
	 * the run saw. Sending anything at all first moves that handshake off the
	 * critical path as far as whatever the caller does next will cover —
	 * measured at ~20ms against a config that evaluates in 30ms, and worth more
	 * against a larger one.
	 * <p>
	 * Unauthenticated and discarded: {@code HEAD /} costs the token nothing and
	 * the connection is pooled by host, not by credentials. Nothing waits for
	 * it and a failure is not reported — the connection a run needs is opened
	 * by its first real request either way, and that request is where an
	 * unreachable host has always been reported.
	 */
	public void warmUp() {
		Thread.ofVirtual().name("drifty-connect").start(() -> {
			try {
				http.send(
						HttpRequest.newBuilder(URI.create(baseUrl + "/"))
								.method(
										"HEAD",
										HttpRequest.BodyPublishers.noBody()
								)
								.build(),
						HttpResponse.BodyHandlers.discarding()
				);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			} catch (IOException e) {
				// See above: the first real request reports it.
			}
		});
	}

	/**
	 * One repository's rulesets, branch protections, collaborators and
	 * vulnerability-alerts flag, in one request.
	 * <p>
	 * Over REST those are six: a ruleset listing and a request per ruleset, a
	 * branch listing and a request per protected branch, the collaborators and
	 * the alerts flag. Traced on a 101-repository account, 268 of a check's 742
	 * requests and both of a repository's two-level chains. GraphQL answers all
	 * of it in one round trip of its own — ~0.56s against the ~0.25s a REST
	 * read costs, which is the trade that pays.
	 * <p>
	 * One query per repository, never one for several: nothing a repository is
	 * read for needs another repository, and a batch would be the first thing
	 * that did.
	 * <p>
	 * GitHub refuses the whole query over a field its schema does not have. If
	 * that is one of {@code settings}, the rest is asked for again without it,
	 * so that only its group fails.
	 */
	public GraphQlRepositoryResponse graphqlRepository(
			String owner,
			String repo,
			Set<GraphQlSetting> settings
	) {
		JsonNode body = graphql(
				GraphQlQuery.repository(owner, repo, settings),
				owner,
				repo
		);
		var unknown = GraphQlQuery.unknownSettings(body, settings);
		if (!unknown.isEmpty()) {
			body = graphql(
					GraphQlQuery.repository(
							owner,
							repo,
							without(settings, unknown.keySet())
					),
					owner,
					repo
			);
		}
		return GraphQlQuery.read(body, settings, unknown);
	}

	/**
	 * Those settings alone, for a check with no use for the rest. If GitHub
	 * does not know one of them, it has refused them all.
	 */
	public GraphQlRepositoryResponse graphqlSettings(
			String owner,
			String repo,
			Set<GraphQlSetting> settings
	) {
		JsonNode body = graphql(
				GraphQlQuery.settings(owner, repo, settings),
				owner,
				repo
		);
		var unknown = GraphQlQuery.unknownSettings(body, settings);
		if (unknown.isEmpty()) {
			return GraphQlQuery.read(body, settings, unknown);
		}
		String reason = String.join("; ", unknown.values());
		return GraphQlQuery.read(
				body,
				settings,
				settings.stream()
						.collect(
								Collectors.toMap(
										setting -> setting,
										setting -> unknown
												.getOrDefault(setting, reason)
								)
						)
		);
	}

	private static Set<GraphQlSetting> without(
			Set<GraphQlSetting> settings,
			Set<GraphQlSetting> unknown
	) {
		return settings.stream()
				.filter(setting -> !unknown.contains(setting))
				.collect(Collectors.toSet());
	}

	/**
	 * @return the policy GitHub then has, by its name
	 */
	public String updateIssueCreationPolicy(
			RepoRef ref,
			String repositoryId,
			IssueCreationPolicy policy
	) {
		return updateRepository(
				ref,
				repositoryId,
				GraphQlSetting.ISSUE_CREATION_POLICY,
				policy.name()
		).asText();
	}

	/**
	 * @return whether the repository then shows a Sponsor button
	 */
	public boolean updateSponsorships(
			RepoRef ref,
			String repositoryId,
			boolean enabled
	) {
		return updateRepository(
				ref,
				repositoryId,
				GraphQlSetting.SPONSORSHIPS,
				enabled
		).asBoolean();
	}

	/**
	 * The mutation {@code updateRepository} with this one field, which leaves
	 * every other as it is. GitHub refuses a mutation with a 200 and
	 * {@code errors}, which is a failure here whatever data comes with it.
	 *
	 * @return the field as GitHub then has it
	 */
	private JsonNode updateRepository(
			RepoRef ref,
			String repositoryId,
			GraphQlSetting setting,
			Object value
	) {
		HttpRequest request = requestBuilder(baseUrl + "/graphql")
				.header(HEADER_CONTENT_TYPE, MEDIA_TYPE_JSON)
				.POST(
						HttpRequest.BodyPublishers.ofString(
								writeValue(
										GraphQlQuery.update(
												repositoryId,
												setting,
												value
										)
								)
						)
				)
				.build();
		HttpResponse<String> resp = sendRequest(
				request,
				RequestPacer.WRITE_POINTS
		);
		String failure = "updating " + setting.field() + " of " + ref.owner()
				+ "/" + ref.name() + ": ";
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " " + failure + resp.body()
			);
		}
		try {
			return GraphQlQuery.updated(readTree(resp), setting);
		} catch (GitHubApiException e) {
			throw new GitHubApiException(
					"GraphQL error " + failure + e.getMessage(),
					e
			);
		}
	}

	/**
	 * The same query cut down to what {@code .github/workflows} holds, for a
	 * check that has no use for the rest.
	 */
	public Set<String> getWorkflowFiles(String owner, String repo) {
		return GraphQlQuery.read(
				graphql(GraphQlQuery.workflowFiles(owner, repo), owner, repo),
				Set.of(),
				Map.of()
		).workflowFiles();
	}

	/**
	 * Which classic protection rule applies to each of {@code branches}, and
	 * which of them do not exist.
	 */
	public GraphQlBranchRules graphqlBranchRules(
			String owner,
			String repo,
			List<String> branches
	) {
		return GraphQlQuery.readBranchRules(
				graphql(
						GraphQlQuery.branchRules(owner, repo, branches),
						owner,
						repo
				),
				branches
		);
	}

	private JsonNode graphql(String query, String owner, String repo) {
		HttpResponse<String> resp = post(
				baseUrl + "/graphql",
				writeValue(Map.of("query", query))
		);
		if (resp.statusCode() != 200) {
			throw readFailure(resp, "querying " + owner + "/" + repo);
		}
		return readTree(resp);
	}

	/**
	 * The organization's repositories, or empty when GitHub does not know the
	 * organization. The empty result is what makes the org report MISSING
	 * rather than error.
	 */
	public Optional<List<RepositorySummaryResponse>> listOrgRepos(String org) {
		String url = baseUrl + "/orgs/" + encodePathSegment(org)
				+ "/repos?per_page=100&type=all";
		HttpResponse<String> resp = get(url);
		if (resp.statusCode() == 404) {
			return Optional.empty();
		}
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " listing repos for " + org
							+ ": " + resp.body()
			);
		}
		return Optional.of(summaries(resp));
	}

	/**
	 * A personal account's repositories. {@code /users/{login}/repos} returns
	 * only public ones, so this reads {@code /user/repos}, which covers public,
	 * private and archived — for the authenticated user, which is the only
	 * personal account a token can manage.
	 */
	public List<RepositorySummaryResponse> listUserRepos(String login) {
		return listUserReposPaged(login).all();
	}

	/**
	 * The same listing, asked for on a virtual thread so the caller can be
	 * reading repositories while it arrives.
	 * <p>
	 * The config names every repository a check reads, so the listing is not
	 * what says which ones to start — it answers what GitHub has that the
	 * config does not declare, and what it declares that GitHub does not have.
	 * Waiting for it was 596ms of a traced 3.09s fetch with fewer than ten
	 * requests in flight.
	 * <p>
	 * The thread runs to completion whether or not anyone joins it, and a
	 * listing that failed throws out of the supplier rather than out of this.
	 */
	public Supplier<List<RepositorySummaryResponse>> listUserReposAsync(
			String login
	) {
		var listing = new FutureTask<>(() -> listUserRepos(login));
		Thread.ofVirtual().name("drifty-listing").start(listing);
		return () -> await(listing);
	}

	/**
	 * The same listing, with its first page handed back before the pages after
	 * it have arrived — see {@link PagedRepositories}.
	 */
	private PagedRepositories listUserReposPaged(String login) {
		HttpResponse<String> resp = get(
				baseUrl + "/user/repos?per_page=100&type=owner"
		);
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " listing repos for " + login
							+ ": " + resp.body()
			);
		}
		return paged(resp);
	}

	/**
	 * The first page's repositories, with every page after it already in
	 * flight.
	 * <p>
	 * The thread runs to completion whether or not anyone joins it, so the
	 * pages it asks for are spent either way; every caller does join, through
	 * {@link PagedRepositories#all()} or the checker. Its requests are bounded
	 * by the same semaphore as everything else.
	 */
	private PagedRepositories paged(HttpResponse<String> firstResp) {
		var rest = new FutureTask<>(
				() -> remainingItems(
						firstResp,
						null,
						RepositorySummaryResponse.class
				)
		);
		Thread.ofVirtual().name("drifty-listing-pages").start(rest);
		return new PagedRepositories(
				convertAll(firstResp, null, RepositorySummaryResponse.class),
				() -> await(rest)
		);
	}

	/**
	 * A repository listing whose first page is in hand while the rest of it is
	 * still arriving.
	 * <p>
	 * Every page after the first already goes out at once, but the first one
	 * has to answer before any of them can be asked for, and the whole listing
	 * used to answer before any repository was looked at: for a 101-repository
	 * account that was the first 1.24s of a 4.45s check with the request
	 * semaphore idle. A caller that has no use for the split calls
	 * {@link #all()} and sees what it always saw.
	 *
	 * @param firstPage the repositories page one named
	 * @param rest      every repository after them, joined when asked for
	 */
	private record PagedRepositories(
			List<RepositorySummaryResponse> firstPage,
			Supplier<List<RepositorySummaryResponse>> rest
	) {

		private PagedRepositories {
			firstPage = List.copyOf(firstPage);
		}

		private List<RepositorySummaryResponse> all() {
			var all = new ArrayList<>(firstPage);
			all.addAll(rest.get());
			return List.copyOf(all);
		}

	}

	private List<RepositorySummaryResponse> summaries(
			HttpResponse<String> resp
	) {
		return collectPaginatedArrayItems(
				resp,
				null,
				RepositorySummaryResponse.class
		);
	}

	public RepositoryDetailsResponse getRepo(String owner, String repo) {
		HttpResponse<String> resp = get(repoUrl(owner, repo));
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " fetching repo " + owner
							+ "/" + repo + ": " + resp.body()
			);
		}
		return readValue(resp, RepositoryDetailsResponse.class);
	}

	public Optional<ImmutableReleasesResponse> getImmutableReleases(
			String owner,
			String repo
	) {
		HttpResponse<String> resp = get(
				repoUrl(owner, repo) + PATH_IMMUTABLE_RELEASES
		);
		if (resp.statusCode() == 200) {
			return Optional
					.of(readValue(resp, ImmutableReleasesResponse.class));
		}
		if (resp.statusCode() == 404) {
			return Optional.empty();
		}
		throw readFailure(resp, "GET immutable-releases on " + repo);
	}

	public List<BranchResponse> getBranches(String owner, String repo) {
		return getBranches(owner, repo, false);
	}

	public List<BranchResponse> getBranches(
			String owner,
			String repo,
			boolean isProtected
	) {
		HttpResponse<String> resp = get(
				repoUrl(owner, repo) + "/branches?per_page=100&protected="
						+ isProtected
		);
		if (resp.statusCode() != 200) {
			throw readFailure(resp, "GET branches on " + repo);
		}
		return collectPaginatedArrayItems(resp, null, BranchResponse.class);
	}

	public List<Secret> getActionSecrets(String owner, String repo) {
		return secrets(actionSecretsUrl(owner, repo), "action secrets", repo);
	}

	public Secret getActionSecret(String owner, String repo, String name) {
		return secret(
				actionSecretsUrl(owner, repo) + "/" + encodePathSegment(name),
				"action secret " + name + " on " + repo
		);
	}

	public List<Secret> getSecrets(RepoRef ref, SecretStore store) {
		return secrets(
				secretsUrl(ref, store),
				store.label() + " secrets",
				ref.name()
		);
	}

	public Secret getSecret(RepoRef ref, SecretStore store, String name) {
		return secret(
				secretsUrl(ref, store) + "/" + encodePathSegment(name),
				store.label() + " secret " + name + " on " + ref.name()
		);
	}

	private String actionSecretsUrl(String owner, String repo) {
		return repoUrl(owner, repo) + "/actions/secrets";
	}

	private String secretsUrl(RepoRef ref, SecretStore store) {
		return repoUrl(ref.owner(), ref.name()) + secretsPath(store);
	}

	private List<Secret> secrets(String url, String what, String repo) {
		HttpResponse<String> resp = get(url + "?per_page=100");
		if (resp.statusCode() != 200) {
			throw readFailure(resp, "for " + what + " on " + repo);
		}
		return collectPaginatedArrayItems(resp, "secrets", Secret.class);
	}

	private Secret secret(String url, String what) {
		HttpResponse<String> resp = get(url);
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " GET " + what + ": "
							+ resp.body()
			);
		}
		return readValue(resp, Secret.class);
	}

	// ─── Webhooks
	// ──────────────────────────────────────────────────────────

	public List<WebhookResponse> getRepoWebhooks(String owner, String repo) {
		return webhooks(
				repoUrl(owner, repo) + "/hooks",
				"webhooks on " + owner + "/" + repo
		);
	}

	public List<WebhookResponse> getOrgWebhooks(String org) {
		return webhooks(orgUrl(org) + "/hooks", "webhooks on " + org);
	}

	private List<WebhookResponse> webhooks(String url, String what) {
		HttpResponse<String> resp = get(url + "?per_page=100");
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " for " + what + ": "
							+ resp.body()
			);
		}
		return collectPaginatedArrayItems(resp, null, WebhookResponse.class);
	}

	public WebhookResponse createRepoWebhook(
			String owner,
			String repo,
			WebhookRequest hook
	) {
		return createWebhook(
				repoUrl(owner, repo) + "/hooks",
				hook,
				"webhook on " + owner + "/" + repo
		);
	}

	public WebhookResponse createOrgWebhook(String org, WebhookRequest hook) {
		return createWebhook(orgUrl(org) + "/hooks", hook, "webhook on " + org);
	}

	private WebhookResponse createWebhook(
			String url,
			WebhookRequest hook,
			String what
	) {
		HttpResponse<String> resp = post(url, writeValue(hook));
		if (resp.statusCode() != 201) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " creating " + what + ": "
							+ withoutSecret(resp.body(), hook)
			);
		}
		return readValue(resp, WebhookResponse.class);
	}

	public WebhookResponse updateRepoWebhook(
			String owner,
			String repo,
			long hookId,
			WebhookRequest hook
	) {
		return updateWebhook(
				repoUrl(owner, repo) + "/hooks/" + hookId,
				hook,
				"webhook " + hookId + " on " + owner + "/" + repo
		);
	}

	public WebhookResponse updateOrgWebhook(
			String org,
			long hookId,
			WebhookRequest hook
	) {
		return updateWebhook(
				orgUrl(org) + "/hooks/" + hookId,
				hook,
				"webhook " + hookId + " on " + org
		);
	}

	private WebhookResponse updateWebhook(
			String url,
			WebhookRequest hook,
			String what
	) {
		HttpResponse<String> resp = patch(url, writeValue(hook));
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " updating " + what + ": "
							+ withoutSecret(resp.body(), hook)
			);
		}
		return readValue(resp, WebhookResponse.class);
	}

	public WebhookResponse updateRepoWebhookSettings(
			String owner,
			String repo,
			long hookId,
			WebhookSettingsRequest settings
	) {
		return readValue(
				patchWebhook(
						repoUrl(owner, repo) + "/hooks/" + hookId,
						settings,
						"webhook " + hookId + " on " + owner + "/" + repo
				),
				WebhookResponse.class
		);
	}

	public WebhookResponse updateOrgWebhookSettings(
			String org,
			long hookId,
			WebhookSettingsRequest settings
	) {
		return readValue(
				patchWebhook(
						orgUrl(org) + "/hooks/" + hookId,
						settings,
						"webhook " + hookId + " on " + org
				),
				WebhookResponse.class
		);
	}

	public void updateRepoWebhookConfig(
			String owner,
			String repo,
			long hookId,
			WebhookConfigRequest config
	) {
		patchWebhook(
				repoUrl(owner, repo) + "/hooks/" + hookId + "/config",
				config,
				"webhook " + hookId + " on " + owner + "/" + repo
		);
	}

	public void updateOrgWebhookConfig(
			String org,
			long hookId,
			WebhookConfigRequest config
	) {
		patchWebhook(
				orgUrl(org) + "/hooks/" + hookId + "/config",
				config,
				"webhook " + hookId + " on " + org
		);
	}

	/** Neither request has a secret GitHub could repeat. */
	private HttpResponse<String> patchWebhook(
			String url,
			Object request,
			String what
	) {
		HttpResponse<String> resp = patch(url, writeValue(request));
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " updating " + what + ": "
							+ resp.body()
			);
		}
		return resp;
	}

	public WebhookResponse getRepoWebhook(
			String owner,
			String repo,
			long hookId
	) {
		return webhook(
				repoUrl(owner, repo) + "/hooks/" + hookId,
				"webhook " + hookId + " on " + owner + "/" + repo
		);
	}

	public WebhookResponse getOrgWebhook(String org, long hookId) {
		return webhook(
				orgUrl(org) + "/hooks/" + hookId,
				"webhook " + hookId + " on " + org
		);
	}

	private WebhookResponse webhook(String url, String what) {
		HttpResponse<String> resp = get(url);
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " for " + what + ": "
							+ resp.body()
			);
		}
		return readValue(resp, WebhookResponse.class);
	}

	/** The one secret GitHub takes unsealed, should it repeat the request. */
	private static String withoutSecret(String body, WebhookRequest hook) {
		String secret = hook.config().secret();
		if (secret == null || secret.isEmpty()) {
			return body;
		}
		String quoted = TextNode.valueOf(secret).toString();
		return body.replace(quoted.substring(1, quoted.length() - 1), "***")
				.replace(secret, "***");
	}

	public void deleteRepoWebhook(String owner, String repo, long hookId) {
		deleteWebhook(
				repoUrl(owner, repo) + "/hooks/" + hookId,
				"webhook " + hookId + " on " + owner + "/" + repo
		);
	}

	public void deleteOrgWebhook(String org, long hookId) {
		deleteWebhook(
				orgUrl(org) + "/hooks/" + hookId,
				"webhook " + hookId + " on " + org
		);
	}

	private void deleteWebhook(String url, String what) {
		HttpResponse<String> resp = delete(url);
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " deleting " + what + ": "
							+ resp.body()
			);
		}
	}

	// ─── Autolinks
	// ──────────────────────────────────────────────────────────

	/**
	 * GitHub answers a token without administration rights with 404. It
	 * documents no paging here, so none is asked for, and a next page it names
	 * all the same is read.
	 */
	public List<AutolinkResponse> getAutolinks(RepoRef ref) {
		HttpResponse<String> resp = get(autolinksUrl(ref));
		if (resp.statusCode() != 200) {
			throw readFailure(resp, "for autolinks on " + ref);
		}
		return collectPaginatedArrayItems(resp, null, AutolinkResponse.class);
	}

	public AutolinkResponse createAutolink(
			RepoRef ref,
			AutolinkRequest autolink
	) {
		HttpResponse<String> resp = post(
				autolinksUrl(ref),
				writeValue(autolink)
		);
		if (resp.statusCode() != 201) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " creating autolink "
							+ autolink.keyPrefix() + " on " + ref.owner() + "/"
							+ ref.name() + ": " + resp.body()
			);
		}
		return readValue(resp, AutolinkResponse.class);
	}

	public void deleteAutolink(RepoRef ref, long id) {
		HttpResponse<String> resp = delete(autolinksUrl(ref) + "/" + id);
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " deleting autolink " + id
							+ " on " + ref.owner() + "/" + ref.name() + ": "
							+ resp.body()
			);
		}
	}

	private String autolinksUrl(RepoRef ref) {
		return repoUrl(ref.owner(), ref.name()) + "/autolinks";
	}

	// ─── Actions policies
	// ──────────────────────────────────────────────────────────

	/**
	 * The repository's own policies, without the owner's that apply to it. Each
	 * comes without its rules and conditions: see {@link #getActionsPolicy}.
	 */
	public List<ActionsPolicyResponse> listActionsPolicies(RepoRef ref) {
		HttpResponse<String> resp = get(
				actionsPoliciesUrl(ref) + "?per_page=100&has_parents=false"
		);
		if (resp.statusCode() != 200) {
			throw readFailure(resp, "for Actions policies on " + ref);
		}
		return collectPaginatedArrayItems(
				resp,
				"policies",
				ActionsPolicyResponse.class
		);
	}

	public ActionsPolicyResponse getActionsPolicy(RepoRef ref, long id) {
		return actionsPolicy(
				get(actionsPoliciesUrl(ref) + "/" + id),
				200,
				"reading Actions policy " + id,
				ref
		);
	}

	public ActionsPolicyResponse createActionsPolicy(
			RepoRef ref,
			ActionsPolicyRequest policy
	) {
		return actionsPolicy(
				post(actionsPoliciesUrl(ref), writeValue(policy)),
				201,
				"creating Actions policy " + policy.name(),
				ref
		);
	}

	public ActionsPolicyResponse updateActionsPolicy(
			RepoRef ref,
			long id,
			ActionsPolicyRequest policy
	) {
		return actionsPolicy(
				put(actionsPoliciesUrl(ref) + "/" + id, writeValue(policy)),
				200,
				"updating Actions policy " + id,
				ref
		);
	}

	public void deleteActionsPolicy(RepoRef ref, long id) {
		HttpResponse<String> resp = delete(actionsPoliciesUrl(ref) + "/" + id);
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " deleting Actions policy "
							+ id + " on " + ref.owner() + "/" + ref.name()
							+ ": " + resp.body()
			);
		}
	}

	private ActionsPolicyResponse actionsPolicy(
			HttpResponse<String> resp,
			int expected,
			String what,
			RepoRef ref
	) {
		if (resp.statusCode() != expected) {
			throw failure(resp, what + " on " + ref);
		}
		return readValue(resp, ActionsPolicyResponse.class);
	}

	private String actionsPoliciesUrl(RepoRef ref) {
		return repoUrl(ref.owner(), ref.name()) + PATH_ACTIONS_POLICIES;
	}

	/** As {@link #listActionsPolicies}, without the enterprise's. */
	public List<ActionsPolicyResponse> listOrgActionsPolicies(String org) {
		HttpResponse<String> resp = get(
				orgUrl(org) + PATH_ACTIONS_POLICIES
						+ "?per_page=100&has_parents=false"
		);
		if (resp.statusCode() != 200) {
			throw readFailure(resp, org, PATH_ACTIONS_POLICIES);
		}
		return collectPaginatedArrayItems(
				resp,
				"policies",
				ActionsPolicyResponse.class
		);
	}

	public ActionsPolicyResponse getOrgActionsPolicy(String org, long id) {
		String path = PATH_ACTIONS_POLICIES + "/" + id;
		HttpResponse<String> resp = get(orgUrl(org) + path);
		if (resp.statusCode() != 200) {
			throw readFailure(resp, org, path);
		}
		return readValue(resp, ActionsPolicyResponse.class);
	}

	public ActionsPolicyResponse createOrgActionsPolicy(
			String org,
			ActionsPolicyRequest policy
	) {
		HttpResponse<String> resp = post(
				orgUrl(org) + PATH_ACTIONS_POLICIES,
				writeValue(policy)
		);
		if (resp.statusCode() != 201) {
			throw writeFailure(resp, org, PATH_ACTIONS_POLICIES);
		}
		return readValue(resp, ActionsPolicyResponse.class);
	}

	public ActionsPolicyResponse updateOrgActionsPolicy(
			String org,
			long id,
			ActionsPolicyRequest policy
	) {
		String path = PATH_ACTIONS_POLICIES + "/" + id;
		HttpResponse<String> resp = put(orgUrl(org) + path, writeValue(policy));
		if (resp.statusCode() != 200) {
			throw writeFailure(resp, org, path);
		}
		return readValue(resp, ActionsPolicyResponse.class);
	}

	public void deleteOrgActionsPolicy(String org, long id) {
		String path = PATH_ACTIONS_POLICIES + "/" + id;
		HttpResponse<String> resp = delete(orgUrl(org) + path);
		if (resp.statusCode() != 204) {
			throw writeFailure(resp, org, path);
		}
	}

	// ─── Labels
	// ──────────────────────────────────────────────────────────

	public List<LabelResponse> getLabels(RepoRef ref) {
		HttpResponse<String> resp = get(labelsUrl(ref) + "?per_page=100");
		if (resp.statusCode() != 200) {
			throw readFailure(resp, "for labels on " + ref);
		}
		return collectPaginatedArrayItems(resp, null, LabelResponse.class);
	}

	public LabelResponse createLabel(RepoRef ref, LabelCreateRequest label) {
		HttpResponse<String> resp = post(labelsUrl(ref), writeValue(label));
		if (resp.statusCode() != 201) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " creating label "
							+ label.name() + " on " + ref.owner() + "/"
							+ ref.name() + ": " + resp.body()
			);
		}
		return readValue(resp, LabelResponse.class);
	}

	/** Finds the label whatever the case of {@code name}, as GitHub does. */
	public LabelResponse updateLabel(
			RepoRef ref,
			String name,
			LabelUpdateRequest update
	) {
		HttpResponse<String> resp = patch(
				labelsUrl(ref) + "/" + encodePathSegment(name),
				writeValue(update)
		);
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " updating label " + name
							+ " on " + ref.owner() + "/" + ref.name() + ": "
							+ resp.body()
			);
		}
		return readValue(resp, LabelResponse.class);
	}

	private String labelsUrl(RepoRef ref) {
		return repoUrl(ref.owner(), ref.name()) + "/labels";
	}

	/**
	 * For every name in a path: a config and GitHub hold ones no path takes as
	 * they are, such as the environment {@code eu/live 1}. GitHub finds an
	 * environment with a slash only by {@code %2F}, and takes that for a branch
	 * too. URLEncoder writes form data, where a space is a plus, which GitHub
	 * does not read as one.
	 */
	private static String encodePathSegment(String segment) {
		return URLEncoder.encode(segment, StandardCharsets.UTF_8)
				.replace("+", "%20");
	}

	// ─── Deploy keys
	// ──────────────────────────────────────────────────────────

	/** GitHub answers a token without administration rights with 404. */
	public List<DeployKeyResponse> getDeployKeys(RepoRef ref) {
		HttpResponse<String> resp = get(deployKeysUrl(ref) + "?per_page=100");
		if (resp.statusCode() != 200) {
			throw readFailure(resp, "for deploy keys on " + ref);
		}
		return collectPaginatedArrayItems(resp, null, DeployKeyResponse.class);
	}

	public DeployKeyResponse createDeployKey(
			RepoRef ref,
			DeployKeyRequest key
	) {
		HttpResponse<String> resp = post(deployKeysUrl(ref), writeValue(key));
		if (resp.statusCode() != 201) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " creating deploy key "
							+ key.title() + " on " + ref.owner() + "/"
							+ ref.name() + ": " + resp.body()
			);
		}
		return readValue(resp, DeployKeyResponse.class);
	}

	public void deleteDeployKey(RepoRef ref, long id) {
		HttpResponse<String> resp = delete(deployKeysUrl(ref) + "/" + id);
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " deleting deploy key " + id
							+ " on " + ref.owner() + "/" + ref.name() + ": "
							+ resp.body()
			);
		}
	}

	private String deployKeysUrl(RepoRef ref) {
		return repoUrl(ref.owner(), ref.name()) + "/keys";
	}

	// ─── Actions repository selection and runner groups
	// ──────────────────────────────────────────────────────────

	/** The repositories Actions is enabled in under {@code selected}. */
	public List<SelectedRepositoriesResponse.Repository> getOrgActionsPermissionsRepositories(
			String org
	) {
		return selectedRepositories(
				orgUrl(org) + "/actions/permissions/repositories",
				"Actions-enabled repositories of " + org
		);
	}

	public void setOrgActionsPermissionsRepositories(
			String org,
			List<Long> repositoryIds
	) {
		HttpResponse<String> resp = put(
				orgUrl(org) + "/actions/permissions/repositories",
				writeValue(new SelectedRepositoryIdsRequest(repositoryIds))
		);
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " setting Actions-enabled repositories of " + org
							+ ": " + resp.body()
			);
		}
	}

	private String runnerGroupsUrl(String org) {
		return orgUrl(org) + "/actions/runner-groups";
	}

	public List<RunnerGroupResponse> listRunnerGroups(String org) {
		HttpResponse<String> resp = get(runnerGroupsUrl(org) + "?per_page=100");
		if (resp.statusCode() != 200) {
			throw readFailure(resp, org, "/actions/runner-groups");
		}
		return collectPaginatedArrayItems(
				resp,
				"runner_groups",
				RunnerGroupResponse.class
		);
	}

	public List<SelectedRepositoriesResponse.Repository> getRunnerGroupRepositories(
			String org,
			long groupId
	) {
		return selectedRepositories(
				runnerGroupsUrl(org) + "/" + groupId + "/repositories",
				"repositories of runner group " + groupId + " on " + org
		);
	}

	private List<SelectedRepositoriesResponse.Repository> selectedRepositories(
			String url,
			String what
	) {
		HttpResponse<String> resp = get(url + "?per_page=100");
		if (resp.statusCode() != 200) {
			throw readFailure(resp, "for " + what);
		}
		return repositories(resp);
	}

	private List<SelectedRepositoriesResponse.Repository> repositories(
			HttpResponse<String> resp
	) {
		return collectPaginatedArrayItems(
				resp,
				"repositories",
				SelectedRepositoriesResponse.Repository.class
		);
	}

	public RunnerGroupResponse createRunnerGroup(
			String org,
			RunnerGroupRequest group
	) {
		HttpResponse<String> resp = post(
				runnerGroupsUrl(org),
				writeValue(group)
		);
		if (resp.statusCode() != 201) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " creating runner group "
							+ group.name() + " on " + org + ": " + resp.body()
			);
		}
		return readValue(resp, RunnerGroupResponse.class);
	}

	public void updateRunnerGroup(
			String org,
			long groupId,
			RunnerGroupRequest group
	) {
		HttpResponse<String> resp = patch(
				runnerGroupsUrl(org) + "/" + groupId,
				writeValue(group)
		);
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " updating runner group "
							+ groupId + " on " + org + ": " + resp.body()
			);
		}
	}

	public void setRunnerGroupRepositories(
			String org,
			long groupId,
			List<Long> repositoryIds
	) {
		HttpResponse<String> resp = put(
				runnerGroupsUrl(org) + "/" + groupId + "/repositories",
				writeValue(new SelectedRepositoryIdsRequest(repositoryIds))
		);
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " setting repositories of runner group " + groupId
							+ " on " + org + ": " + resp.body()
			);
		}
	}

	public void deleteRunnerGroup(String org, long groupId) {
		HttpResponse<String> resp = delete(
				runnerGroupsUrl(org) + "/" + groupId
		);
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " deleting runner group "
							+ groupId + " on " + org + ": " + resp.body()
			);
		}
	}

	public List<HostedRunnerResponse> listHostedRunners(String org) {
		HttpResponse<String> resp = get(
				orgUrl(org) + PATH_HOSTED_RUNNERS + "?per_page=100"
		);
		if (resp.statusCode() != 200) {
			throw readFailure(resp, org, PATH_HOSTED_RUNNERS);
		}
		return collectPaginatedArrayItems(
				resp,
				"runners",
				HostedRunnerResponse.class
		);
	}

	/** The larger runners in a runner group, by name. */
	public List<String> listHostedRunnerNames(String org, long groupId) {
		String path = "/" + groupId + "/hosted-runners";
		HttpResponse<String> resp = get(
				runnerGroupsUrl(org) + path + "?per_page=100"
		);
		// So for the other requests about larger runners on the Free plan (seen
		// on 2026-12-26), where there can be none.
		if (resp.statusCode() == 404 && errorMessage(resp.body())
				.contains("not supported for this organization")) {
			return List.of();
		}
		if (resp.statusCode() != 200) {
			throw readFailure(resp, org, "/actions/runner-groups" + path);
		}
		return runnerNames(resp);
	}

	/** The self-hosted runners in a runner group, by name. */
	public List<String> listSelfHostedRunnerNames(String org, long groupId) {
		String path = "/" + groupId + "/runners";
		HttpResponse<String> resp = get(
				runnerGroupsUrl(org) + path + "?per_page=100"
		);
		if (resp.statusCode() != 200) {
			throw readFailure(resp, org, "/actions/runner-groups" + path);
		}
		return runnerNames(resp);
	}

	private List<String> runnerNames(HttpResponse<String> resp) {
		return collectPaginatedArrayItems(
				resp,
				"runners",
				HostedRunnerResponse.Named.class
		).stream().map(HostedRunnerResponse.Named::name).toList();
	}

	/**
	 * @return the runner, or empty if GitHub took the request and is still at
	 *         work. Its description names no 202, but the Terraform provider
	 *         expects one.
	 */
	public Optional<HostedRunnerResponse> createHostedRunner(
			String org,
			HostedRunnerCreateRequest runner
	) {
		HttpResponse<String> resp = post(
				orgUrl(org) + PATH_HOSTED_RUNNERS,
				writeValue(runner)
		);
		if (resp.statusCode() == 202) {
			return Optional.empty();
		}
		if (resp.statusCode() != 201) {
			throw writeFailure(resp, org, PATH_HOSTED_RUNNERS);
		}
		return Optional.of(readValue(resp, HostedRunnerResponse.class));
	}

	/** @return as for {@link #createHostedRunner} */
	public Optional<HostedRunnerResponse> updateHostedRunner(
			String org,
			long id,
			HostedRunnerUpdateRequest runner
	) {
		String path = PATH_HOSTED_RUNNERS + "/" + id;
		HttpResponse<String> resp = patch(
				orgUrl(org) + path,
				writeValue(runner)
		);
		if (resp.statusCode() == 202) {
			return Optional.empty();
		}
		if (resp.statusCode() != 200) {
			throw writeFailure(resp, org, path);
		}
		return Optional.of(readValue(resp, HostedRunnerResponse.class));
	}

	// ─── Collaborators, teams and members
	// ──────────────────────────────────────────────────────────

	/**
	 * Adds or updates a collaborator.
	 *
	 * @return whether GitHub sent an invitation, so that nothing applies yet
	 */
	public boolean addCollaborator(
			String owner,
			String repo,
			String login,
			String permission
	) {
		HttpResponse<String> resp = put(
				repoUrl(owner, repo) + "/collaborators/"
						+ encodePathSegment(login),
				writeValue(new PermissionRequest(permission))
		);
		if (resp.statusCode() != 201 && resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " adding collaborator "
							+ login + " to " + owner + "/" + repo + ": "
							+ resp.body()
			);
		}
		return resp.statusCode() == 201;
	}

	/**
	 * The names of the organization's custom repository roles. No record holds
	 * the answer: GitHub describes this endpoint for Enterprise Cloud only, so
	 * the contract has nothing to hold one against.
	 */
	public List<String> getCustomRepositoryRoles(String org) {
		HttpResponse<String> resp = get(
				orgUrl(org) + "/custom-repository-roles"
		);
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " for custom repository roles of " + org + ": "
							+ resp.body()
			);
		}
		JsonNode roles = readTree(resp).path("custom_roles");
		if (!roles.isArray()) {
			throw unreadable(resp, "custom_roles: it is no list");
		}
		var names = new ArrayList<String>();
		roles.forEach(role -> names.add(role.path("name").asText()));
		return names;
	}

	/**
	 * The role a team has on a repository, a custom one by its name. Null where
	 * it has none or GitHub does not name it. The answer is the whole
	 * repository, of which nothing else is read.
	 */
	public @Nullable String getTeamRepositoryRole(String slug, RepoRef ref) {
		HttpResponse<String> resp = get(
				orgUrl(ref.owner()) + "/teams/" + encodePathSegment(slug)
						+ "/repos/" + encodePathSegment(ref.owner()) + "/"
						+ encodePathSegment(ref.name()),
				"application/vnd.github.v3.repository+json"
		);
		if (resp.statusCode() == 404) {
			return null;
		}
		if (resp.statusCode() != 200) {
			throw readFailure(
					resp,
					"for the role of team " + slug + " on " + ref
			);
		}
		return readTree(resp).path("role_name").asText(null);
	}

	/** The highest role somebody has on the repository, from every source. */
	public CollaboratorPermissionResponse getCollaboratorPermission(
			String owner,
			String repo,
			String login
	) {
		HttpResponse<String> resp = get(
				repoUrl(owner, repo) + "/collaborators/"
						+ encodePathSegment(login) + "/permission"
		);
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " for the role of " + login
							+ " on " + owner + "/" + repo + ": " + resp.body()
			);
		}
		return readValue(resp, CollaboratorPermissionResponse.class);
	}

	/** Every direct collaborator, for a repository with more than a hundred. */
	public List<CollaboratorResponse> getCollaborators(
			String owner,
			String repo
	) {
		HttpResponse<String> resp = get(
				repoUrl(owner, repo)
						+ "/collaborators?affiliation=direct&per_page=100"
		);
		if (resp.statusCode() != 200) {
			throw readFailure(
					resp,
					"for collaborators of " + owner + "/" + repo
			);
		}
		var pages = new ArrayList<>(List.of(resp));
		pages.addAll(remainingPages(resp, null));
		List<CollaboratorResponse> all = new ArrayList<>();
		for (HttpResponse<String> page : pages) {
			for (CollaboratorResponse one : convertAll(
					page,
					null,
					CollaboratorResponse.class
			)) {
				// Not required by the record: the answer of GraphQL, which it
				// holds too, names a role only where the booleans cannot.
				if (one.roleName() == null) {
					throw unreadable(page, "role_name: it is missing");
				}
				all.add(one);
			}
		}
		return List.copyOf(all);
	}

	public List<RepoTeamResponse> getRepoTeams(String owner, String repo) {
		HttpResponse<String> resp = get(
				repoUrl(owner, repo) + "/teams?per_page=100"
		);
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " for teams of " + owner + "/"
							+ repo + ": " + resp.body()
			);
		}
		return collectPaginatedArrayItems(resp, null, RepoTeamResponse.class);
	}

	public void setTeamRepositoryPermission(
			String org,
			String slug,
			String owner,
			String repo,
			String permission
	) {
		HttpResponse<String> resp = put(
				orgUrl(org) + "/teams/" + encodePathSegment(slug) + "/repos/"
						+ encodePathSegment(owner) + "/"
						+ encodePathSegment(repo),
				writeValue(new PermissionRequest(permission))
		);
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " granting team " + slug
							+ " access to " + owner + "/" + repo + ": "
							+ resp.body()
			);
		}
	}

	public List<TeamResponse> listOrgTeams(String org) {
		HttpResponse<String> resp = get(orgUrl(org) + "/teams?per_page=100");
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " listing teams of " + org
							+ ": " + resp.body()
			);
		}
		return collectPaginatedArrayItems(resp, null, TeamResponse.class);
	}

	/** The team's own members, and apart from them its child teams'. */
	public TeamMembers getTeamMembers(String org, String slug) {
		var query = new GraphQlTeamQuery(org, slug);
		String failure = " for members of team " + slug + " in " + org + ": ";
		while (query.unfinished()) {
			HttpResponse<String> resp = post(
					baseUrl + "/graphql",
					writeValue(query.body())
			);
			if (resp.statusCode() != 200) {
				throw new GitHubApiException(
						"HTTP " + resp.statusCode() + failure + resp.body()
				);
			}
			try {
				query.read(readTree(resp));
			} catch (UnreadableAnswerException e) {
				throw new UnreadableAnswerException(
						"GraphQL error" + failure + e.getMessage(),
						e
				);
			} catch (GitHubApiException e) {
				throw new GitHubApiException(
						"GraphQL error" + failure + e.getMessage(),
						e
				);
			}
		}
		return query.members();
	}

	public TeamResponse createTeam(String org, TeamCreateRequest team) {
		HttpResponse<String> resp = post(
				orgUrl(org) + "/teams",
				writeValue(team)
		);
		if (resp.statusCode() != 201) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " creating team "
							+ team.name() + " in " + org + ": " + resp.body()
			);
		}
		return readValue(resp, TeamResponse.class);
	}

	public void updateTeam(String org, String slug, TeamRequest team) {
		HttpResponse<String> resp = patch(
				orgUrl(org) + "/teams/" + encodePathSegment(slug),
				writeValue(team)
		);
		if (resp.statusCode() != 200 && resp.statusCode() != 201) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " updating team " + slug
							+ " in " + org + ": " + resp.body()
			);
		}
	}

	public void removeTeamMembership(String org, String slug, String login) {
		HttpResponse<String> resp = delete(
				orgUrl(org) + "/teams/" + encodePathSegment(slug)
						+ "/memberships/" + encodePathSegment(login)
		);
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " removing " + login
							+ " from team " + slug + " of " + org + ": "
							+ resp.body()
			);
		}
	}

	public void setTeamMembership(
			String org,
			String slug,
			String login,
			String role
	) {
		HttpResponse<String> resp = put(
				orgUrl(org) + "/teams/" + encodePathSegment(slug)
						+ "/memberships/" + encodePathSegment(login),
				writeValue(new RoleRequest(role))
		);
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " setting membership of "
							+ login + " in team " + slug + " of " + org + ": "
							+ resp.body()
			);
		}
	}

	/**
	 * The organization's members with one role: {@code admin} or
	 * {@code member}.
	 */
	public List<SimpleUser> listOrgMembers(String org, String role) {
		HttpResponse<String> resp = get(
				orgUrl(org) + "/members?role=" + role + "&per_page=100"
		);
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " listing members of " + org
							+ ": " + resp.body()
			);
		}
		return collectPaginatedArrayItems(resp, null, SimpleUser.class);
	}

	/** Sets a member's role, or invites a user who is not yet a member. */
	public void setOrgMembership(String org, String login, String role) {
		HttpResponse<String> resp = put(
				orgUrl(org) + "/memberships/" + encodePathSegment(login),
				writeValue(new RoleRequest(role))
		);
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " setting membership of "
							+ login + " in " + org + ": " + resp.body()
			);
		}
	}

	// ─── Code security configurations
	// ──────────────────────────────────────────────────────────

	private String codeSecurityUrl(String org) {
		return orgUrl(org) + "/code-security/configurations";
	}

	public List<CodeSecurityConfigurationResponse> getCodeSecurityConfigurations(
			String org
	) {
		HttpResponse<String> resp = get(codeSecurityUrl(org) + "?per_page=100");
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " for code security configurations of " + org
							+ ": " + resp.body()
			);
		}
		return collectPaginatedArrayItems(
				resp,
				null,
				CodeSecurityConfigurationResponse.class
		);
	}

	public List<CodeSecurityDefaultResponse> getCodeSecurityDefaults(
			String org
	) {
		HttpResponse<String> resp = get(codeSecurityUrl(org) + "/defaults");
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " for code security defaults of " + org + ": "
							+ resp.body()
			);
		}
		return collectPaginatedArrayItems(
				resp,
				null,
				CodeSecurityDefaultResponse.class
		);
	}

	public List<CodeSecurityRepositoryResponse> getCodeSecurityConfigurationRepositories(
			String org,
			long configurationId
	) {
		HttpResponse<String> resp = get(
				codeSecurityUrl(org) + "/" + configurationId
						+ "/repositories?per_page=100"
		);
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " for repositories of code security configuration "
							+ configurationId + " on " + org + ": "
							+ resp.body()
			);
		}
		return collectPaginatedArrayItems(
				resp,
				null,
				CodeSecurityRepositoryResponse.class
		);
	}

	public CodeSecurityConfigurationResponse createCodeSecurityConfiguration(
			String org,
			CodeSecurityConfigurationRequest configuration
	) {
		HttpResponse<String> resp = post(
				codeSecurityUrl(org),
				writeValue(configuration)
		);
		if (resp.statusCode() != 201) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " creating code security configuration on " + org
							+ ": " + resp.body()
			);
		}
		return readValue(resp, CodeSecurityConfigurationResponse.class);
	}

	public void updateCodeSecurityConfiguration(
			String org,
			long configurationId,
			CodeSecurityConfigurationRequest configuration
	) {
		HttpResponse<String> resp = patch(
				codeSecurityUrl(org) + "/" + configurationId,
				writeValue(configuration)
		);
		if (resp.statusCode() != 200 && resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " updating code security configuration "
							+ configurationId + " on " + org + ": "
							+ resp.body()
			);
		}
	}

	public void setCodeSecurityDefaults(
			String org,
			long configurationId,
			String defaultForNewRepos
	) {
		HttpResponse<String> resp = put(
				codeSecurityUrl(org) + "/" + configurationId + "/defaults",
				writeValue(new CodeSecurityDefaultsRequest(defaultForNewRepos))
		);
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " setting defaults of code security configuration "
							+ configurationId + " on " + org + ": "
							+ resp.body()
			);
		}
	}

	public void attachCodeSecurityConfiguration(
			String org,
			long configurationId,
			List<Long> repositoryIds
	) {
		HttpResponse<String> resp = post(
				codeSecurityUrl(org) + "/" + configurationId + "/attach",
				writeValue(
						new CodeSecurityAttachRequest("selected", repositoryIds)
				)
		);
		if (resp.statusCode() != 202) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " attaching code security configuration "
							+ configurationId + " on " + org + ": "
							+ resp.body()
			);
		}
	}

	// ─── Push protection patterns
	// ──────────────────────────────────────────────────────────

	private String patternConfigurationsUrl(String org) {
		return orgUrl(org) + "/secret-scanning/pattern-configurations";
	}

	/**
	 * On the Free plan GitHub answers 404 with "Feature not available in this
	 * organization." (tried on 2026-12-26). Any other 404 counts as unavailable
	 * too: the organization exists, so the endpoint is what it lacks.
	 */
	public PatternConfigurationsResponse getPatternConfigurations(String org) {
		HttpResponse<String> resp = get(patternConfigurationsUrl(org));
		if (resp.statusCode() == 404) {
			String message = errorMessage(resp.body());
			throw new FeatureUnavailableException(
					message.startsWith("Feature not available") ? message
							: "GitHub answers 404, so the organization lacks Secret Protection or the token the right to see this: "
									+ message
			);
		}
		if (resp.statusCode() != 200) {
			throw readFailure(
					resp,
					org,
					"/secret-scanning/pattern-configurations"
			);
		}
		return readValue(resp, PatternConfigurationsResponse.class);
	}

	public void updatePatternConfigurations(
			String org,
			PatternConfigurationsRequest request
	) {
		HttpResponse<String> resp = patch(
				patternConfigurationsUrl(org),
				writeValue(request)
		);
		if (resp.statusCode() == 409) {
			throw new GitHubApiException(
					"nothing was written, because somebody has changed the patterns since drifty read them; run drifty again (HTTP 409: "
							+ errorMessage(resp.body()) + ")"
			);
		}
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " updating push protection patterns of " + org
							+ ": " + resp.body()
			);
		}
	}

	// ─── Custom properties
	// ──────────────────────────────────────────────────────────

	public List<CustomPropertyResponse> getOrgCustomProperties(String org) {
		HttpResponse<String> resp = get(orgUrl(org) + "/properties/schema");
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " for custom properties of "
							+ org + ": " + resp.body()
			);
		}
		return collectPaginatedArrayItems(
				resp,
				null,
				CustomPropertyResponse.class
		);
	}

	public void putOrgCustomProperty(
			String org,
			String name,
			CustomPropertyRequest property
	) {
		HttpResponse<String> resp = put(
				orgUrl(org) + "/properties/schema/" + encodePathSegment(name),
				writeValue(property)
		);
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " writing custom property "
							+ name + " on " + org + ": " + resp.body()
			);
		}
	}

	public List<CustomPropertyValueResponse> getRepoCustomPropertyValues(
			String owner,
			String repo
	) {
		HttpResponse<String> resp = get(
				repoUrl(owner, repo) + "/properties/values"
		);
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " for custom property values of " + owner + "/"
							+ repo + ": " + resp.body()
			);
		}
		return collectPaginatedArrayItems(
				resp,
				null,
				CustomPropertyValueResponse.class
		);
	}

	public void updateRepoCustomPropertyValues(
			String owner,
			String repo,
			CustomPropertyValuesRequest values
	) {
		HttpResponse<String> resp = patch(
				repoUrl(owner, repo) + "/properties/values",
				writeValue(values)
		);
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " writing custom property values on " + owner
							+ "/" + repo + ": " + resp.body()
			);
		}
	}

	// ─── Actions variables
	// ──────────────────────────────────────────────────────────

	public List<VariableResponse> getActionVariables(
			String owner,
			String repo
	) {
		return variables(
				repoUrl(owner, repo) + "/actions/variables",
				"action variables on " + owner + "/" + repo
		);
	}

	public List<VariableResponse> getAgentsVariables(RepoRef ref) {
		return variables(agentsVariablesUrl(ref), "Agents variables on " + ref);
	}

	public void createAgentsVariable(RepoRef ref, VariableRequest variable) {
		createVariable(
				agentsVariablesUrl(ref),
				variable,
				"Agents variable " + variable.name() + " on " + ref
		);
	}

	public void updateAgentsVariable(RepoRef ref, VariableRequest variable) {
		updateVariable(
				agentsVariablesUrl(ref) + "/"
						+ encodePathSegment(variable.name()),
				variable,
				"Agents variable " + variable.name() + " on " + ref
		);
	}

	private String agentsVariablesUrl(RepoRef ref) {
		return repoUrl(ref.owner(), ref.name()) + "/agents/variables";
	}

	public List<VariableResponse> getEnvironmentVariables(
			String owner,
			String repo,
			String envName
	) {
		return variables(
				environmentUrl(owner, repo, envName) + "/variables",
				"variables of " + envName + " on " + owner + "/" + repo
		);
	}

	private List<VariableResponse> variables(String url, String what) {
		HttpResponse<String> resp = get(url + "?per_page=100");
		if (resp.statusCode() != 200) {
			throw readFailure(resp, "for " + what);
		}
		return collectPaginatedArrayItems(
				resp,
				"variables",
				VariableResponse.class
		);
	}

	public void createActionVariable(
			String owner,
			String repo,
			VariableRequest variable
	) {
		createVariable(
				repoUrl(owner, repo) + "/actions/variables",
				variable,
				"action variable " + variable.name() + " on " + owner + "/"
						+ repo
		);
	}

	public void updateActionVariable(
			String owner,
			String repo,
			VariableRequest variable
	) {
		updateVariable(
				repoUrl(owner, repo) + "/actions/variables/"
						+ encodePathSegment(variable.name()),
				variable,
				"action variable " + variable.name() + " on " + owner + "/"
						+ repo
		);
	}

	public void createEnvironmentVariable(
			String owner,
			String repo,
			String envName,
			VariableRequest variable
	) {
		createVariable(
				environmentUrl(owner, repo, envName) + "/variables",
				variable,
				"variable " + variable.name() + " of " + envName + " on "
						+ owner + "/" + repo
		);
	}

	public void updateEnvironmentVariable(
			String owner,
			String repo,
			String envName,
			VariableRequest variable
	) {
		updateVariable(
				environmentUrl(owner, repo, envName) + "/variables/"
						+ encodePathSegment(variable.name()),
				variable,
				"variable " + variable.name() + " of " + envName + " on "
						+ owner + "/" + repo
		);
	}

	private void createVariable(
			String url,
			VariableRequest variable,
			String what
	) {
		HttpResponse<String> resp = post(url, writeValue(variable));
		if (resp.statusCode() != 201) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " creating " + what + ": "
							+ resp.body()
			);
		}
	}

	private void updateVariable(
			String url,
			VariableRequest variable,
			String what
	) {
		HttpResponse<String> resp = patch(url, writeValue(variable));
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " updating " + what + ": "
							+ resp.body()
			);
		}
	}

	public List<OrgVariableResponse> getOrgVariables(
			String org,
			SecretStore store
	) {
		String path = variablesPath(store);
		HttpResponse<String> resp = get(orgUrl(org) + path + "?per_page=100");
		if (resp.statusCode() != 200) {
			throw readFailure(resp, org, path);
		}
		return collectPaginatedArrayItems(
				resp,
				"variables",
				OrgVariableResponse.class
		);
	}

	/** The repositories a {@code selected} variable is shared with. */
	public List<SelectedRepositoriesResponse.Repository> getOrgVariableRepositories(
			String org,
			SecretStore store,
			String name
	) {
		return getOrgRepositories(
				org,
				variablesPath(store) + "/" + encodePathSegment(name)
						+ "/repositories"
		);
	}

	public void createOrgVariable(
			String org,
			SecretStore store,
			OrgVariableRequest variable
	) {
		HttpResponse<String> resp = post(
				orgUrl(org) + variablesPath(store),
				writeValue(variable)
		);
		if (resp.statusCode() != 201) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " creating org "
							+ store.label() + " variable " + variable.name()
							+ " on " + org + ": " + resp.body()
			);
		}
	}

	public void updateOrgVariable(
			String org,
			SecretStore store,
			OrgVariableRequest variable
	) {
		HttpResponse<String> resp = patch(
				orgUrl(org) + variablesPath(store) + "/"
						+ encodePathSegment(variable.name()),
				writeValue(variable)
		);
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " updating org "
							+ store.label() + " variable " + variable.name()
							+ " on " + org + ": " + resp.body()
			);
		}
	}

	private static String variablesPath(SecretStore store) {
		return "/" + store.path() + "/variables";
	}

	public List<EnvironmentDetailsResponse> getEnvironments(
			String owner,
			String repo
	) {
		String url = repoUrl(owner, repo) + "/environments?per_page=100";
		HttpResponse<String> resp = get(url);
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " for environments on " + repo
							+ ": " + resp.body()
			);
		}
		return collectPaginatedArrayItems(
				resp,
				"environments",
				EnvironmentDetailsResponse.class
		);
	}

	public EnvironmentDetailsResponse createOrUpdateEnvironment(
			String owner,
			String repo,
			String envName,
			EnvironmentUpdateRequest payload
	) {
		String body = writeValue(payload);
		HttpResponse<String> resp = put(
				environmentUrl(owner, repo, envName),
				body
		);
		if (resp.statusCode() != 200 && resp.statusCode() != 201) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " creating/updating environment " + envName
							+ " on " + owner + "/" + repo + ": " + resp.body()
			);
		}
		return readValue(resp, EnvironmentDetailsResponse.class);
	}

	public void updateEnvironment(
			String owner,
			String repo,
			String envName,
			EnvironmentUpdateRequest payload
	) {
		String body = writeValue(payload);
		HttpResponse<String> resp = put(
				environmentUrl(owner, repo, envName),
				body
		);
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " updating environment "
							+ envName + " on " + owner + "/" + repo + ": "
							+ resp.body()
			);
		}
	}

	public void deleteEnvironment(String owner, String repo, String envName) {
		HttpResponse<String> resp = delete(
				environmentUrl(owner, repo, envName)
		);
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " deleting environment "
							+ envName + " on " + owner + "/" + repo + ": "
							+ resp.body()
			);
		}
	}

	/**
	 * The custom deployment branch policies of an environment. GitHub answers
	 * 404 unless the environment has {@code custom_branch_policies} on, so the
	 * caller only asks for environments that do.
	 */
	public List<DeploymentBranchPolicyResponse> getDeploymentBranchPolicies(
			String owner,
			String repo,
			String envName
	) {
		HttpResponse<String> resp = get(
				environmentUrl(owner, repo, envName)
						+ "/deployment-branch-policies?per_page=100"
		);
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " for deployment branch policies of " + envName
							+ " on " + owner + "/" + repo + ": " + resp.body()
			);
		}
		return collectPaginatedArrayItems(
				resp,
				"branch_policies",
				DeploymentBranchPolicyResponse.class
		);
	}

	public DeploymentBranchPolicyResponse createDeploymentBranchPolicy(
			String owner,
			String repo,
			String envName,
			DeploymentBranchPolicyRequest payload
	) {
		HttpResponse<String> resp = post(
				environmentUrl(owner, repo, envName)
						+ "/deployment-branch-policies",
				writeValue(payload)
		);
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " creating deployment branch policy "
							+ payload.name() + " for " + envName + " on "
							+ owner + "/" + repo + ": " + resp.body()
			);
		}
		return readValue(resp, DeploymentBranchPolicyResponse.class);
	}

	/** @return whether GitHub had the policy, rather than answering 404 */
	public boolean deleteDeploymentBranchPolicy(
			String owner,
			String repo,
			String envName,
			long policyId
	) {
		HttpResponse<String> resp = delete(
				environmentUrl(owner, repo, envName)
						+ "/deployment-branch-policies/" + policyId
		);
		if (resp.statusCode() != 204 && resp.statusCode() != 404) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " deleting deployment branch policy " + policyId
							+ " for " + envName + " on " + owner + "/" + repo
							+ ": " + resp.body()
			);
		}
		return resp.statusCode() == 204;
	}

	/** The numeric id behind a login, for endpoints that want ids. */
	public long getUserId(String login) {
		HttpResponse<String> resp = get(
				baseUrl + "/users/" + encodePathSegment(login)
		);
		if (resp.statusCode() == 404) {
			throw new GitHubApiException("no user " + login);
		}
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " GET user " + login + ": "
							+ resp.body()
			);
		}
		return readValue(resp, SimpleUser.class).id();
	}

	/** A team by slug, or empty when the organization has no such team. */
	public Optional<TeamResponse> getTeam(String org, String slug) {
		HttpResponse<String> resp = get(
				orgUrl(org) + "/teams/" + encodePathSegment(slug)
		);
		if (resp.statusCode() == 404) {
			return Optional.empty();
		}
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " GET team " + slug + " on "
							+ org + ": " + resp.body()
			);
		}
		return Optional.of(readValue(resp, TeamResponse.class));
	}

	/** The numeric id behind a team slug, for endpoints that want ids. */
	public long getTeamId(String org, String slug) {
		return getTeam(org, slug).orElseThrow(
				() -> new GitHubApiException("no team " + slug + " in " + org)
		).id();
	}

	public List<Secret> getEnvironmentSecrets(
			String owner,
			String repo,
			String env
	) {
		String url = environmentUrl(owner, repo, env) + "/secrets?per_page=100";
		HttpResponse<String> resp = get(url);
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " for environment secrets on "
							+ repo + "/" + env + ": " + resp.body()
			);
		}
		return collectPaginatedArrayItems(resp, "secrets", Secret.class);
	}

	public Secret getEnvironmentSecret(
			String owner,
			String repo,
			String env,
			String name
	) {
		HttpResponse<String> resp = get(
				environmentUrl(owner, repo, env) + "/secrets/"
						+ encodePathSegment(name)
		);
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " GET env secret " + name
							+ " on " + repo + "/" + env + ": " + resp.body()
			);
		}
		return readValue(resp, Secret.class);
	}

	public void deleteActionSecret(String owner, String repo, String name) {
		deleteSecret(
				actionSecretsUrl(owner, repo) + "/" + encodePathSegment(name),
				"action secret " + name + " on " + owner + "/" + repo
		);
	}

	public void deleteSecret(RepoRef ref, SecretStore store, String name) {
		deleteSecret(
				secretsUrl(ref, store) + "/" + encodePathSegment(name),
				store.label() + " secret " + name + " on " + ref
		);
	}

	public void deleteEnvironmentSecret(
			String owner,
			String repo,
			String env,
			String name
	) {
		deleteSecret(
				environmentUrl(owner, repo, env) + "/secrets/"
						+ encodePathSegment(name),
				"env secret " + name + " on " + owner + "/" + repo + "/" + env
		);
	}

	public void deleteOrgSecret(String org, SecretStore store, String name) {
		deleteSecret(
				orgUrl(org) + secretsPath(store) + "/"
						+ encodePathSegment(name),
				"org " + store.label() + " secret " + name + " on " + org
		);
	}

	private void deleteSecret(String url, String what) {
		HttpResponse<String> resp = delete(url);
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " deleting " + what + ": "
							+ resp.body()
			);
		}
	}

	public SecretPublicKeyResponse getActionSecretPublicKey(
			String owner,
			String repo
	) {
		return secretPublicKey(
				actionSecretsUrl(owner, repo),
				"action secret public key on " + repo
		);
	}

	public void createOrUpdateActionSecret(
			String owner,
			String repo,
			String secretName,
			String secretValue
	) {
		createOrUpdateActionSecret(
				owner,
				repo,
				secretName,
				encrypt(getActionSecretPublicKey(owner, repo), secretValue)
		);
	}

	public void createOrUpdateActionSecret(
			String owner,
			String repo,
			String name,
			SecretRequest request
	) {
		putSecret(
				actionSecretsUrl(owner, repo) + "/" + encodePathSegment(name),
				"action secret " + name + " on " + repo,
				request
		);
	}

	/**
	 * Encrypts with the store's own public key: a repository has one per store,
	 * and only the store it belongs to can decrypt with it.
	 */
	public void createOrUpdateSecret(
			RepoRef ref,
			SecretStore store,
			String name,
			String value
	) {
		String url = secretsUrl(ref, store);
		var publicKey = secretPublicKey(
				url,
				store.label() + " secret public key on " + ref.name()
		);
		putSecret(
				url + "/" + encodePathSegment(name),
				store.label() + " secret " + name + " on " + ref.name(),
				encrypt(publicKey, value)
		);
	}

	private SecretPublicKeyResponse secretPublicKey(
			String secretsUrl,
			String what
	) {
		HttpResponse<String> resp = get(secretsUrl + "/public-key");
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " GET " + what + ": "
							+ resp.body()
			);
		}
		return readValue(resp, SecretPublicKeyResponse.class);
	}

	private static SecretRequest encrypt(
			SecretPublicKeyResponse publicKey,
			String value
	) {
		return new SecretRequest(
				Secrets.encryptSecret(publicKey.key(), value),
				publicKey.keyId()
		);
	}

	private void putSecret(String url, String what, SecretRequest request) {
		HttpResponse<String> resp = put(url, writeValue(request));
		if (resp.statusCode() != 201 && resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " PUT " + what + ": "
							+ resp.body()
			);
		}
	}

	public SecretPublicKeyResponse getEnvironmentSecretPublicKey(
			String owner,
			String repo,
			String env
	) {
		HttpResponse<String> resp = get(
				environmentUrl(owner, repo, env) + "/secrets/public-key"
		);
		if (resp.statusCode() != 200) {
			throw readFailure(
					resp,
					"GET env secret public key on " + repo + "/" + env
			);
		}
		return readValue(resp, SecretPublicKeyResponse.class);
	}

	public void createOrUpdateEnvironmentSecret(
			String owner,
			String repo,
			String environmentName,
			String secretName,
			String secretValue
	) {
		var publicKey = getEnvironmentSecretPublicKey(
				owner,
				repo,
				environmentName
		);
		createOrUpdateEnvironmentSecret(
				owner,
				repo,
				environmentName,
				secretName,
				new SecretRequest(
						Secrets.encryptSecret(publicKey.key(), secretValue),
						publicKey.keyId()
				)
		);
	}

	public void createOrUpdateEnvironmentSecret(
			String owner,
			String repo,
			String env,
			String name,
			SecretRequest request
	) {
		String body = writeValue(request);
		HttpResponse<String> resp = put(
				environmentUrl(owner, repo, env) + "/secrets/"
						+ encodePathSegment(name),
				body
		);
		if (resp.statusCode() != 201 && resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " PUT env secret " + name
							+ " on " + repo + "/" + env + ": " + resp.body()
			);
		}
	}

	public WorkflowPermissions getWorkflowPermissions(
			String owner,
			String repo
	) {
		HttpResponse<String> resp = get(
				repoUrl(owner, repo) + "/actions/permissions/workflow"
		);
		if (resp.statusCode() != 200) {
			throw readFailure(resp, "GET workflow permissions on " + repo);
		}
		return readValue(resp, WorkflowPermissions.class);
	}

	public void updateWorkflowPermissions(
			String owner,
			String repo,
			WorkflowPermissions permissions
	) {
		String body = writeValue(permissions);
		HttpResponse<String> resp = put(
				repoUrl(owner, repo) + "/actions/permissions/workflow",
				body
		);
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " updating workflow permissions on " + repo + ": "
							+ resp.body()
			);
		}
	}

	public RepositoryActionsPermissions getActionsPermissions(RepoRef ref) {
		return getActionsPolicy(ref, "", RepositoryActionsPermissions.class);
	}

	public void updateActionsPermissions(
			RepoRef ref,
			RepositoryActionsPermissions permissions
	) {
		putActionsPolicy(ref, "", permissions);
	}

	/** GitHub answers 409 unless the allowed actions are {@code selected}. */
	public SelectedActions getSelectedActions(RepoRef ref) {
		return getActionsPolicy(
				ref,
				PATH_SELECTED_ACTIONS,
				SelectedActions.class
		);
	}

	public void updateSelectedActions(RepoRef ref, SelectedActions selected) {
		putActionsPolicy(ref, PATH_SELECTED_ACTIONS, selected);
	}

	public ForkPullRequestApproval getForkPullRequestApproval(RepoRef ref) {
		return getActionsPolicy(
				ref,
				PATH_FORK_APPROVAL,
				ForkPullRequestApproval.class
		);
	}

	public void updateForkPullRequestApproval(
			RepoRef ref,
			ForkPullRequestApproval approval
	) {
		putActionsPolicy(ref, PATH_FORK_APPROVAL, approval);
	}

	public ArtifactAndLogRetentionResponse getArtifactAndLogRetention(
			RepoRef ref
	) {
		return getActionsPolicy(
				ref,
				PATH_RETENTION,
				ArtifactAndLogRetentionResponse.class
		);
	}

	public void updateArtifactAndLogRetention(
			RepoRef ref,
			ArtifactAndLogRetentionRequest retention
	) {
		putActionsPolicy(ref, PATH_RETENTION, retention);
	}

	/** GitHub answers 422 for a public repository, to the PUT too. */
	public ActionsAccessLevel getActionsAccessLevel(RepoRef ref) {
		return getActionsPolicy(ref, PATH_ACCESS, ActionsAccessLevel.class);
	}

	public void updateActionsAccessLevel(
			RepoRef ref,
			ActionsAccessLevel level
	) {
		putActionsPolicy(ref, PATH_ACCESS, level);
	}

	/** GitHub answers 422 for a public repository, to the PUT too. */
	public PrivateForkPullRequestWorkflows getPrivateForkPullRequestWorkflows(
			RepoRef ref
	) {
		return getActionsPolicy(
				ref,
				PATH_PRIVATE_FORK_WORKFLOWS,
				PrivateForkPullRequestWorkflows.class
		);
	}

	public void updatePrivateForkPullRequestWorkflows(
			RepoRef ref,
			PrivateForkPullRequestWorkflows workflows
	) {
		putActionsPolicy(ref, PATH_PRIVATE_FORK_WORKFLOWS, workflows);
	}

	private <T> T getActionsPolicy(RepoRef ref, String path, Class<T> type) {
		HttpResponse<String> resp = get(
				repoUrl(ref.owner(), ref.name()) + PATH_ACTIONS_PERMISSIONS
						+ path
		);
		if (resp.statusCode() != 200) {
			throw readFailure(
					resp,
					"GET actions/permissions" + path + " on " + ref.name()
			);
		}
		return readValue(resp, type);
	}

	private void putActionsPolicy(RepoRef ref, String path, Object body) {
		HttpResponse<String> resp = put(
				repoUrl(ref.owner(), ref.name()) + PATH_ACTIONS_PERMISSIONS
						+ path,
				writeValue(body)
		);
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " updating actions/permissions" + path + " on "
							+ ref.name() + ": " + resp.body()
			);
		}
	}

	public DependabotRunnerSettingsResponse getDependabotRunnerSettings(
			RepoRef ref
	) {
		return dependabotRunnerSettings(
				get(repoUrl(ref.owner(), ref.name()) + PATH_DEPENDABOT_RUNNER),
				"for",
				ref
		);
	}

	/** @return what applies after the change */
	public DependabotRunnerSettingsResponse updateDependabotRunnerSettings(
			RepoRef ref,
			DependabotRunnerSettingsRequest settings
	) {
		return dependabotRunnerSettings(
				put(
						repoUrl(ref.owner(), ref.name())
								+ PATH_DEPENDABOT_RUNNER,
						writeValue(settings)
				),
				"updating",
				ref
		);
	}

	private DependabotRunnerSettingsResponse dependabotRunnerSettings(
			HttpResponse<String> resp,
			String what,
			RepoRef ref
	) {
		if (resp.statusCode() != 200) {
			throw failure(resp, what + " Dependabot runner of " + ref);
		}
		return readValue(resp, DependabotRunnerSettingsResponse.class);
	}

	public PullRequestCreationCapResponse getPullRequestCreationCap(
			RepoRef ref
	) {
		return readValue(
				getPullRequestLimit(ref, PATH_CREATION_CAP),
				PullRequestCreationCapResponse.class
		);
	}

	public PullRequestCreationCapResponse updatePullRequestCreationCap(
			RepoRef ref,
			PullRequestCreationCapRequest cap
	) {
		HttpResponse<String> resp = patch(
				repoUrl(ref.owner(), ref.name()) + PATH_CREATION_CAP,
				writeValue(cap)
		);
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " updating pull request limit of " + ref.owner()
							+ "/" + ref.name() + ": " + resp.body()
			);
		}
		return readValue(resp, PullRequestCreationCapResponse.class);
	}

	/**
	 * GitHub answered this for an organization with no Copilot seat too
	 * (2026-12-26), and documents no answer that means there is no plan. So
	 * nothing but a 200 says anything about the settings.
	 */
	public CopilotCodeReviewResponse getCopilotCodeReview(RepoRef ref) {
		return copilotCodeReview(
				get(
						repoUrl(ref.owner(), ref.name())
								+ PATH_COPILOT_CODE_REVIEW
				),
				"GET",
				ref
		);
	}

	public CopilotCodeReviewResponse updateCopilotCodeReview(
			RepoRef ref,
			CopilotCodeReviewRequest settings
	) {
		return copilotCodeReview(
				patch(
						repoUrl(ref.owner(), ref.name())
								+ PATH_COPILOT_CODE_REVIEW,
						writeValue(settings)
				),
				"updating",
				ref
		);
	}

	private CopilotCodeReviewResponse copilotCodeReview(
			HttpResponse<String> resp,
			String action,
			RepoRef ref
	) {
		if (resp.statusCode() != 200) {
			throw failure(
					resp,
					action + " " + PATH_COPILOT_CODE_REVIEW + " on " + ref
			);
		}
		return readValue(resp, CopilotCodeReviewResponse.class);
	}

	/**
	 * The logins on the list. GitHub documents no paging here, so none is asked
	 * for, and a next page it names all the same is read.
	 */
	public List<String> getPullRequestBypassList(RepoRef ref) {
		return collectPaginatedArrayItems(
				getPullRequestLimit(ref, PATH_BYPASS_LIST),
				null,
				SimpleUser.class
		).stream().map(SimpleUser::login).toList();
	}

	public void addToPullRequestBypassList(
			RepoRef ref,
			PullRequestBypassListRequest users
	) {
		HttpResponse<String> resp = put(
				repoUrl(ref.owner(), ref.name()) + PATH_BYPASS_LIST,
				writeValue(users)
		);
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " exempting "
							+ String.join(", ", users.users())
							+ " from the pull request limit of " + ref.owner()
							+ "/" + ref.name() + ": " + resp.body()
			);
		}
	}

	/** Unlike most reads, these take the right to write. */
	private HttpResponse<String> getPullRequestLimit(RepoRef ref, String path) {
		HttpResponse<String> resp = get(
				repoUrl(ref.owner(), ref.name()) + path
		);
		if (resp.statusCode() != 200) {
			boolean mayNotRead = resp.statusCode() == 403
					|| resp.statusCode() == 404;
			throw readFailure(
					resp,
					"for pull request limit of " + ref.owner() + "/"
							+ ref.name()
							+ (mayNotRead
									? ", which GitHub shows only to a token that may administer the repository (fine-grained: Administration, write)"
									: "")
			);
		}
		return resp;
	}

	public ActionsCacheRetention getActionsCacheRetention(RepoRef ref) {
		return getActionsCache(
				ref,
				PATH_CACHE_RETENTION,
				ActionsCacheRetention.class
		);
	}

	public void updateActionsCacheRetention(
			RepoRef ref,
			ActionsCacheRetention retention
	) {
		putActionsCache(ref, PATH_CACHE_RETENTION, retention);
	}

	public ActionsCacheStorage getActionsCacheStorage(RepoRef ref) {
		return getActionsCache(
				ref,
				PATH_CACHE_STORAGE,
				ActionsCacheStorage.class
		);
	}

	public void updateActionsCacheStorage(
			RepoRef ref,
			ActionsCacheStorage storage
	) {
		putActionsCache(ref, PATH_CACHE_STORAGE, storage);
	}

	/**
	 * GitHub answers 402, to the GET too, where the owner has neither a payment
	 * method on file nor a Pro, Team or Enterprise Cloud plan. Its description
	 * does not list the status.
	 */
	private <T> T getActionsCache(RepoRef ref, String path, Class<T> type) {
		HttpResponse<String> resp = get(
				repoUrl(ref.owner(), ref.name()) + path
		);
		if (resp.statusCode() == 402) {
			throw new FeatureUnavailableException(errorMessage(resp.body()));
		}
		if (resp.statusCode() != 200) {
			throw readFailure(resp, "GET " + path + " on " + ref);
		}
		return readValue(resp, type);
	}

	private void putActionsCache(RepoRef ref, String path, Object body) {
		HttpResponse<String> resp = put(
				repoUrl(ref.owner(), ref.name()) + path,
				writeValue(body)
		);
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " updating " + path + " on "
							+ ref.owner() + "/" + ref.name() + ": "
							+ resp.body()
			);
		}
	}

	public OidcSubjectClaimResponse getOidcSubjectClaim(RepoRef ref) {
		HttpResponse<String> resp = get(oidcSubjectClaimUrl(ref));
		if (resp.statusCode() != 200) {
			throw readFailure(resp, "for OIDC subject claim of " + ref);
		}
		return readValue(resp, OidcSubjectClaimResponse.class);
	}

	public void updateOidcSubjectClaim(
			RepoRef ref,
			OidcSubjectClaimRequest claim
	) {
		HttpResponse<String> resp = put(
				oidcSubjectClaimUrl(ref),
				writeValue(claim)
		);
		if (resp.statusCode() != 201) {
			String message = "HTTP " + resp.statusCode()
					+ " updating OIDC subject claim of " + ref.owner() + "/"
					+ ref.name() + ": " + resp.body();
			throw resp.statusCode() >= 500
					? new OutcomeUnknownException(message)
					: new GitHubApiException(message);
		}
	}

	private String oidcSubjectClaimUrl(RepoRef ref) {
		return repoUrl(ref.owner(), ref.name()) + PATH_OIDC_SUBJECT_CLAIM;
	}

	/**
	 * Every workflow GitHub lists. A fork nobody has enabled Actions in answers
	 * an empty listing. A 404 is read the same way, so that a repository
	 * without Actions is no error; GitHub documents only the 200. A token that
	 * may not read Actions gets a 403, which stays an error.
	 */
	public List<WorkflowResponse> getWorkflows(String owner, String repo) {
		HttpResponse<String> resp = get(
				workflowsUrl(owner, repo) + "?per_page=100"
		);
		if (resp.statusCode() == 404) {
			return List.of();
		}
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " for workflows of " + owner
							+ "/" + repo + ": " + resp.body()
			);
		}
		return collectPaginatedArrayItems(
				resp,
				"workflows",
				WorkflowResponse.class
		);
	}

	public void enableWorkflow(String owner, String repo, long id) {
		switchWorkflow(owner, repo, id, "enable");
	}

	public void disableWorkflow(String owner, String repo, long id) {
		switchWorkflow(owner, repo, id, "disable");
	}

	private void switchWorkflow(
			String owner,
			String repo,
			long id,
			String action
	) {
		HttpResponse<String> resp = put(
				workflowsUrl(owner, repo) + "/" + id + "/" + action,
				"{}"
		);
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " on " + action
							+ " of workflow " + id + " of " + owner + "/" + repo
							+ ": " + resp.body()
			);
		}
	}

	private String workflowsUrl(String owner, String repo) {
		return repoUrl(owner, repo) + "/actions/workflows";
	}

	public BranchProtectionResponse getBranchProtection(
			RepoRef ref,
			String branch
	) {
		HttpResponse<String> resp = get(
				branchProtectionUrl(ref.owner(), ref.name(), branch)
		);
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " getting the protection of "
							+ ref.owner() + "/" + ref.name() + "/" + branch
							+ ": " + resp.body()
			);
		}
		return readValue(resp, BranchProtectionResponse.class);
	}

	public BranchProtectionResponse updateBranchProtection(
			String owner,
			String repo,
			String branch,
			BranchProtectionRequest payload
	) {
		String body = writeValue(payload);
		HttpResponse<String> resp = put(
				branchProtectionUrl(owner, repo, branch),
				body
		);
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " updating branch protection on " + repo + ": "
							+ resp.body()
			);
		}
		return readValue(resp, BranchProtectionResponse.class);
	}

	/**
	 * Requires signed commits on a branch that is already protected; GitHub
	 * answers 404 on one that is not.
	 */
	public void enableRequiredSignatures(
			String owner,
			String repo,
			String branch
	) {
		HttpResponse<String> resp = post(
				branchProtectionUrl(owner, repo, branch) + PATH_SIGNATURES,
				""
		);
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " requiring signed commits on " + owner + "/"
							+ repo + "/" + branch + ": " + resp.body()
			);
		}
	}

	public void disableRequiredSignatures(
			String owner,
			String repo,
			String branch
	) {
		HttpResponse<String> resp = delete(
				branchProtectionUrl(owner, repo, branch) + PATH_SIGNATURES
		);
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " no longer requiring signed commits on " + owner
							+ "/" + repo + "/" + branch + ": " + resp.body()
			);
		}
	}

	public void deleteBranchProtection(
			String owner,
			String repo,
			String branch
	) {
		HttpResponse<String> resp = delete(
				branchProtectionUrl(owner, repo, branch)
		);
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " deleting branch protection on " + owner + "/"
							+ repo + "/" + branch + ": " + resp.body()
			);
		}
	}

	/**
	 * Answers the repository as GitHub holds it after the PATCH, which is not
	 * always what was sent: GitHub answers 200 to a field it ignores.
	 */
	public RepositoryDetailsResponse updateRepository(
			String owner,
			String repo,
			RepositoryUpdateRequest request
	) {
		String body = writeValue(request);
		HttpResponse<String> resp = patch(repoUrl(owner, repo), body);
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " updating " + owner + "/"
							+ repo + ": " + resp.body()
			);
		}
		return readValue(resp, RepositoryDetailsResponse.class);
	}

	public Optional<PagesResponse> getPages(String owner, String repo) {
		HttpResponse<String> resp = get(pagesUrl(owner, repo));
		if (resp.statusCode() == 404) {
			return Optional.empty();
		}
		if (resp.statusCode() != 200) {
			throw readFailure(resp, "GET pages on " + repo);
		}
		return Optional.of(readValue(resp, PagesResponse.class));
	}

	public PagesResponse createPages(
			String owner,
			String repo,
			PagesCreateRequest payload
	) {
		String body = writeValue(payload);
		HttpResponse<String> resp = post(pagesUrl(owner, repo), body);
		if (resp.statusCode() != 201) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " creating pages for " + owner
							+ "/" + repo + ": " + resp.body()
			);
		}
		return readValue(resp, PagesResponse.class);
	}

	public void updatePages(
			String owner,
			String repo,
			PagesUpdateRequest payload
	) {
		putPages(owner, repo, writeValue(payload));
	}

	/** @param cname the site's own domain, or {@code null} to remove it */
	public void updatePagesDomain(
			String owner,
			String repo,
			@Nullable String cname
	) {
		putPages(owner, repo, writeValue(new PagesDomainRequest(cname)));
	}

	private void putPages(String owner, String repo, String body) {
		HttpResponse<String> resp = put(pagesUrl(owner, repo), body);
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " updating pages for " + owner
							+ "/" + repo + ": " + resp.body()
			);
		}
	}

	public void enableVulnerabilityAlerts(String owner, String repo) {
		HttpResponse<String> resp = put(
				repoUrl(owner, repo) + PATH_VULNERABILITY_ALERTS
		);
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " enabling vulnerability-alerts on " + repo + ": "
							+ resp.body()
			);
		}
	}

	/**
	 * Whether Dependabot security updates are on, asked of the endpoint.
	 * <p>
	 * {@code security_and_analysis.dependabot_security_updates} on the
	 * repository's own details is the same bit and costs no request, so
	 * {@code RepositoryStateReader} asks here only where GitHub omits that
	 * section.
	 */
	public boolean getAutomatedSecurityFixes(String owner, String repo) {
		HttpResponse<String> resp = get(
				repoUrl(owner, repo) + PATH_AUTOMATED_SECURITY_FIXES
		);
		if (resp.statusCode() == 200) {
			return readValue(resp, AutomatedSecurityFixesResponse.class)
					.enabled();
		}
		if (resp.statusCode() == 404) {
			return false;
		}
		throw readFailure(resp, "GET automated-security-fixes on " + repo);
	}

	public void enableAutomatedSecurityFixes(String owner, String repo) {
		HttpResponse<String> resp = put(
				repoUrl(owner, repo) + PATH_AUTOMATED_SECURITY_FIXES
		);
		if (resp.statusCode() != 204) {
			String message = "HTTP " + resp.statusCode()
					+ " enabling automated-security-fixes on " + repo + ": "
					+ resp.body();
			throw refused(resp) ? new RequestRefusedException(message)
					: new GitHubApiException(message);
		}
	}

	private static boolean refused(HttpResponse<String> resp) {
		return resp.statusCode() == 409 || resp.statusCode() == 422;
	}

	public void disableVulnerabilityAlerts(String owner, String repo) {
		HttpResponse<String> resp = delete(
				repoUrl(owner, repo) + PATH_VULNERABILITY_ALERTS
		);
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " disabling vulnerability-alerts on " + repo
							+ ": " + resp.body()
			);
		}
	}

	public void disableAutomatedSecurityFixes(String owner, String repo) {
		HttpResponse<String> resp = delete(
				repoUrl(owner, repo) + PATH_AUTOMATED_SECURITY_FIXES
		);
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " disabling automated-security-fixes on " + repo
							+ ": " + resp.body()
			);
		}
	}

	public void enableImmutableReleases(String owner, String repo) {
		HttpResponse<String> resp = put(
				repoUrl(owner, repo) + PATH_IMMUTABLE_RELEASES
		);
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " enabling immutable-releases on " + repo + ": "
							+ resp.body()
			);
		}
	}

	public void disableImmutableReleases(String owner, String repo) {
		HttpResponse<String> resp = delete(
				repoUrl(owner, repo) + PATH_IMMUTABLE_RELEASES
		);
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " disabling immutable-releases on " + repo + ": "
							+ resp.body()
			);
		}
	}

	public boolean getPrivateVulnerabilityReporting(String owner, String repo) {
		HttpResponse<String> resp = get(
				repoUrl(owner, repo) + PATH_PRIVATE_VULNERABILITY_REPORTING
		);
		if (resp.statusCode() == 200) {
			return readValue(resp, PrivateVulnerabilityReportingResponse.class)
					.enabled();
		}
		if (resp.statusCode() == 404) {
			return false;
		}
		throw readFailure(
				resp,
				"GET private-vulnerability-reporting on " + repo
		);
	}

	public void enablePrivateVulnerabilityReporting(String owner, String repo) {
		HttpResponse<String> resp = put(
				repoUrl(owner, repo) + PATH_PRIVATE_VULNERABILITY_REPORTING
		);
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " enabling private-vulnerability-reporting on "
							+ repo + ": " + resp.body()
			);
		}
	}

	public void disablePrivateVulnerabilityReporting(
			String owner,
			String repo
	) {
		HttpResponse<String> resp = delete(
				repoUrl(owner, repo) + PATH_PRIVATE_VULNERABILITY_REPORTING
		);
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " disabling private-vulnerability-reporting on "
							+ repo + ": " + resp.body()
			);
		}
	}

	/** Empty where GitHub answers 404, which means it is off. */
	public Optional<CodeScanningDefaultSetupResponse> getCodeScanningDefaultSetup(
			String owner,
			String repo
	) {
		HttpResponse<String> resp = get(
				repoUrl(owner, repo) + PATH_CODE_SCANNING_DEFAULT_SETUP
		);
		if (resp.statusCode() == 200) {
			return Optional.of(
					readValue(resp, CodeScanningDefaultSetupResponse.class)
			);
		}
		if (resp.statusCode() == 404) {
			return Optional.empty();
		}
		if (resp.statusCode() == 403) {
			String message = errorMessage(resp.body());
			if (codeScanningUnavailable(message)) {
				throw new FeatureUnavailableException(message);
			}
		}
		throw readFailure(resp, "GET code-scanning/default-setup on " + repo);
	}

	/**
	 * Whether a 403 from the default-setup endpoint says the repository cannot
	 * have code scanning, rather than that the token may not read it. GitHub
	 * words it two ways: a private repository of a Free account is "not enabled
	 * for this repository", one whose organization has not turned on the paid
	 * product "must be enabled for this repository to use code scanning". A
	 * scope 403 says neither and is a refused read.
	 */
	static boolean codeScanningUnavailable(String message) {
		String lower = message.toLowerCase(Locale.ROOT);
		return lower.contains("code scanning is not enabled") || lower.contains(
				"must be enabled for this repository to use code scanning"
		);
	}

	/**
	 * The {@code message} of a GitHub error body, or the body itself when it is
	 * not one — an error is reported either way, and this only decides which
	 * words it carries.
	 */
	private String errorMessage(String body) {
		try {
			JsonNode message = mapper.readTree(body).path("message");
			return message.isTextual() ? message.asText() : body;
		} catch (IOException e) {
			return body;
		}
	}

	public void updateCodeScanningDefaultSetup(
			String owner,
			String repo,
			CodeScanningDefaultSetupRequest request
	) {
		HttpResponse<String> resp = patch(
				repoUrl(owner, repo) + PATH_CODE_SCANNING_DEFAULT_SETUP,
				writeValue(request)
		);
		if (resp.statusCode() != 200 && resp.statusCode() != 202) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " updating code-scanning/default-setup on " + repo
							+ ": " + errorMessage(resp.body())
			);
		}
	}

	/**
	 * GitHub answers 404 where the repository cannot have Code Quality, and
	 * says so (seen on 2026-12-26 on a personal account's). A bare 404 may hide
	 * the repository from the token, and stays an error.
	 */
	public CodeQualitySetupResponse getCodeQualitySetup(RepoRef ref) {
		HttpResponse<String> resp = get(
				repoUrl(ref.owner(), ref.name()) + PATH_CODE_QUALITY
		);
		if (resp.statusCode() == 200) {
			return readValue(resp, CodeQualitySetupResponse.class);
		}
		String message = errorMessage(resp.body());
		if (resp.statusCode() == 404 && message.toLowerCase(Locale.ROOT)
				.contains("code quality is not available")) {
			throw new FeatureUnavailableException(message);
		}
		throw readFailure(resp, "GET " + PATH_CODE_QUALITY + " on " + ref);
	}

	/**
	 * @return whether GitHub has made the change, rather than accepted it for a
	 *         run that is yet to finish
	 */
	public boolean updateCodeQualitySetup(
			RepoRef ref,
			CodeQualitySetupRequest request
	) {
		HttpResponse<String> resp = patch(
				repoUrl(ref.owner(), ref.name()) + PATH_CODE_QUALITY,
				writeValue(request)
		);
		if (resp.statusCode() != 200 && resp.statusCode() != 202) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " updating "
							+ PATH_CODE_QUALITY + " on " + ref.owner() + "/"
							+ ref.name() + ": " + errorMessage(resp.body())
			);
		}
		return resp.statusCode() == 200;
	}

	public RulesetDetailsResponse createRuleset(
			String owner,
			String repo,
			RulesetRequest payload
	) {
		String body = writeValue(payload);
		HttpResponse<String> resp = post(
				repoUrl(owner, repo) + "/rulesets",
				body
		);
		if (resp.statusCode() != 201) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " creating ruleset on "
							+ owner + "/" + repo + ": " + resp.body()
			);
		}
		return readValue(resp, RulesetDetailsResponse.class);
	}

	/** Whether the owner's plan offers this private repository rulesets. */
	public boolean offersRulesets(RepoRef ref) {
		HttpResponse<String> resp = get(
				repoUrl(ref.owner(), ref.name())
						+ "/rulesets?includes_parents=false&per_page=1"
		);
		if (resp.statusCode() == 200) {
			return true;
		}
		String message = errorMessage(resp.body());
		if (resp.statusCode() == 403
				&& FeatureUnavailableException.namesThePlan(message)) {
			return false;
		}
		throw new GitHubApiException(
				"HTTP " + resp.statusCode() + " GET rulesets on " + ref.owner()
						+ "/" + ref.name() + ": " + message
		);
	}

	/**
	 * One repository ruleset over REST. The GraphQL query answers every ruleset
	 * but names dismissal actors and required reviewers by node id, and stops
	 * at a hundred rules or bypass actors, so only such a ruleset is read again
	 * here.
	 */
	public RulesetDetailsResponse getRuleset(
			String owner,
			String repo,
			long rulesetId
	) {
		HttpResponse<String> resp = get(rulesetUrl(owner, repo, rulesetId));
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " reading ruleset "
							+ rulesetId + " on " + owner + "/" + repo + ": "
							+ resp.body()
			);
		}
		return readValue(resp, RulesetDetailsResponse.class);
	}

	public void deleteRuleset(String owner, String repo, long rulesetId) {
		HttpResponse<String> resp = delete(rulesetUrl(owner, repo, rulesetId));
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " deleting ruleset "
							+ rulesetId + " on " + owner + "/" + repo + ": "
							+ resp.body()
			);
		}
	}

	public RulesetDetailsResponse updateRuleset(
			String owner,
			String repo,
			long rulesetId,
			RulesetRequest payload
	) {
		String body = writeValue(payload);
		HttpResponse<String> resp = put(
				rulesetUrl(owner, repo, rulesetId),
				body
		);
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " updating ruleset "
							+ rulesetId + " on " + owner + "/" + repo + ": "
							+ resp.body()
			);
		}
		return readValue(resp, RulesetDetailsResponse.class);
	}

	// ─── Organization rulesets
	// ──────────────────────────────────────────────────────────

	/**
	 * GitHub answers 403 on a plan without them, the status of a token without
	 * the right and of a rate limit too. Only the first asks for an upgrade
	 * (tried on 2026-12-26).
	 */
	public List<RulesetSummaryResponse> listOrgRulesets(String org) {
		HttpResponse<String> resp = get(orgUrl(org) + "/rulesets?per_page=100");
		if (resp.statusCode() == 403) {
			String message = errorMessage(resp.body());
			if (message.startsWith("Upgrade to GitHub")) {
				throw new FeatureUnavailableException(message);
			}
		}
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " listing rulesets for " + org
							+ ": " + resp.body()
			);
		}
		return collectPaginatedArrayItems(
				resp,
				null,
				RulesetSummaryResponse.class
		);
	}

	public RulesetDetailsResponse getOrgRuleset(String org, long rulesetId) {
		HttpResponse<String> resp = get(orgUrl(org) + "/rulesets/" + rulesetId);
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " GET ruleset " + rulesetId
							+ " on " + org + ": " + resp.body()
			);
		}
		return readValue(resp, RulesetDetailsResponse.class);
	}

	public RulesetDetailsResponse createOrgRuleset(
			String org,
			RulesetRequest payload
	) {
		HttpResponse<String> resp = post(
				orgUrl(org) + "/rulesets",
				writeValue(payload)
		);
		if (resp.statusCode() != 201) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " creating ruleset on " + org
							+ ": " + resp.body()
			);
		}
		return readValue(resp, RulesetDetailsResponse.class);
	}

	public RulesetDetailsResponse updateOrgRuleset(
			String org,
			long rulesetId,
			RulesetRequest payload
	) {
		HttpResponse<String> resp = put(
				orgUrl(org) + "/rulesets/" + rulesetId,
				writeValue(payload)
		);
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " updating ruleset "
							+ rulesetId + " on " + org + ": " + resp.body()
			);
		}
		return readValue(resp, RulesetDetailsResponse.class);
	}

	public void deleteOrgRuleset(String org, long rulesetId) {
		HttpResponse<String> resp = delete(
				orgUrl(org) + "/rulesets/" + rulesetId
		);
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " deleting ruleset "
							+ rulesetId + " on " + org + ": " + resp.body()
			);
		}
	}

	public void replaceTopics(String owner, String repo, List<String> topics) {
		String body = writeValue(new ReplaceTopicsRequest(topics));
		HttpResponse<String> resp = put(repoUrl(owner, repo) + "/topics", body);
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " updating topics for "
							+ owner + "/" + repo + ": " + resp.body()
			);
		}
	}

	public RepositoryDetailsResponse createUserRepository(
			RepositoryCreateRequest request
	) {
		String body = writeValue(request);
		HttpResponse<String> resp = post(baseUrl + "/user/repos", body);
		if (resp.statusCode() != 201) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " creating user repository: "
							+ resp.body()
			);
		}
		return readValue(resp, RepositoryDetailsResponse.class);
	}

	public void deleteRepository(String owner, String repo) {
		HttpResponse<String> resp = delete(repoUrl(owner, repo));
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " deleting " + owner + "/"
							+ repo + ": " + resp.body()
			);
		}
	}

	public SimpleUser getAuthenticatedUser() {
		HttpResponse<String> resp = get(baseUrl + "/user");
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " getting authenticated user: " + resp.body()
			);
		}
		return readValue(resp, SimpleUser.class);
	}

	/**
	 * The login behind the token, or empty for that of an app's installation,
	 * which GitHub refuses with this message.
	 */
	public Optional<String> getAuthenticatedLogin() {
		HttpResponse<String> resp = get(baseUrl + "/user");
		if (resp.statusCode() == 403
				&& resp.body().contains("not accessible by integration")) {
			return Optional.empty();
		}
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " getting authenticated user: " + resp.body()
			);
		}
		return Optional.of(readValue(resp, SimpleUser.class).login());
	}

	// ─── Organizations
	// ─────────────────────────────────────────────────────

	public Optional<OrganizationResponse> getOrganization(String org) {
		HttpResponse<String> resp = get(orgUrl(org));
		if (resp.statusCode() == 404) {
			return Optional.empty();
		}
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " fetching organization "
							+ org + ": " + resp.body()
			);
		}
		return Optional.of(readValue(resp, OrganizationResponse.class));
	}

	/**
	 * Answers the organization as GitHub holds it after the PATCH — see
	 * {@link #updateRepository}.
	 */
	public OrganizationResponse updateOrganization(
			String org,
			OrganizationUpdateRequest request
	) {
		HttpResponse<String> resp = patch(orgUrl(org), writeValue(request));
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " updating organization "
							+ org + ": " + resp.body()
			);
		}
		return readValue(resp, OrganizationResponse.class);
	}

	public OrgActionsPermissionsResponse getOrgActionsPermissions(String org) {
		HttpResponse<String> resp = get(orgUrl(org) + "/actions/permissions");
		if (resp.statusCode() != 200) {
			throw readFailure(resp, "GET actions permissions on " + org);
		}
		return readValue(resp, OrgActionsPermissionsResponse.class);
	}

	public void updateOrgActionsPermissions(
			String org,
			OrgActionsPermissionsRequest request
	) {
		HttpResponse<String> resp = put(
				orgUrl(org) + "/actions/permissions",
				writeValue(request)
		);
		if (resp.statusCode() != 204) {
			String message = "HTTP " + resp.statusCode()
					+ " updating actions permissions on " + org + ": "
					+ resp.body();
			throw refused(resp) ? new RequestRefusedException(message)
					: new GitHubApiException(message);
		}
	}

	public SelectedActions getOrgSelectedActions(String org) {
		HttpResponse<String> resp = get(
				orgUrl(org) + "/actions/permissions/selected-actions"
		);
		if (resp.statusCode() != 200) {
			throw readFailure(resp, "GET selected actions on " + org);
		}
		return readValue(resp, SelectedActions.class);
	}

	public void updateOrgSelectedActions(String org, SelectedActions selected) {
		HttpResponse<String> resp = put(
				orgUrl(org) + "/actions/permissions/selected-actions",
				writeValue(selected)
		);
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " updating selected actions on " + org + ": "
							+ resp.body()
			);
		}
	}

	public ForkPullRequestApproval getOrgForkPullRequestApproval(String org) {
		return getOrgSetting(
				org,
				PATH_ACTIONS_PERMISSIONS + PATH_FORK_APPROVAL,
				ForkPullRequestApproval.class
		);
	}

	public void updateOrgForkPullRequestApproval(
			String org,
			ForkPullRequestApproval approval
	) {
		putOrgSetting(
				org,
				PATH_ACTIONS_PERMISSIONS + PATH_FORK_APPROVAL,
				approval
		);
	}

	public ArtifactAndLogRetentionResponse getOrgArtifactAndLogRetention(
			String org
	) {
		return getOrgSetting(
				org,
				PATH_ACTIONS_PERMISSIONS + PATH_RETENTION,
				ArtifactAndLogRetentionResponse.class
		);
	}

	public void updateOrgArtifactAndLogRetention(
			String org,
			ArtifactAndLogRetentionRequest retention
	) {
		putOrgSetting(
				org,
				PATH_ACTIONS_PERMISSIONS + PATH_RETENTION,
				retention
		);
	}

	public PrivateForkPullRequestWorkflows getOrgPrivateForkPullRequestWorkflows(
			String org
	) {
		return getOrgSetting(
				org,
				PATH_ACTIONS_PERMISSIONS + PATH_PRIVATE_FORK_WORKFLOWS,
				PrivateForkPullRequestWorkflows.class
		);
	}

	public void updateOrgPrivateForkPullRequestWorkflows(
			String org,
			PrivateForkPullRequestWorkflows workflows
	) {
		putOrgSetting(
				org,
				PATH_ACTIONS_PERMISSIONS + PATH_PRIVATE_FORK_WORKFLOWS,
				workflows
		);
	}

	public SelfHostedRunnersPermissions getOrgSelfHostedRunners(String org) {
		return getOrgSetting(
				org,
				PATH_ACTIONS_PERMISSIONS + PATH_SELF_HOSTED_RUNNERS,
				SelfHostedRunnersPermissions.class
		);
	}

	public void updateOrgSelfHostedRunners(
			String org,
			SelfHostedRunnersPermissions permissions
	) {
		putOrgSetting(
				org,
				PATH_ACTIONS_PERMISSIONS + PATH_SELF_HOSTED_RUNNERS,
				permissions
		);
	}

	/** The repositories that apply under {@code selected}. */
	public List<SelectedRepositoriesResponse.Repository> getOrgSelfHostedRunnersRepositories(
			String org
	) {
		return getOrgRepositories(
				org,
				PATH_ACTIONS_PERMISSIONS + PATH_SELF_HOSTED_RUNNERS
						+ "/repositories"
		);
	}

	private List<SelectedRepositoriesResponse.Repository> getOrgRepositories(
			String org,
			String path
	) {
		HttpResponse<String> resp = get(orgUrl(org) + path + "?per_page=100");
		if (resp.statusCode() != 200) {
			throw readFailure(resp, org, path);
		}
		return repositories(resp);
	}

	public DependabotRepositoryAccessResponse getOrgDependabotRepositoryAccess(
			String org
	) {
		HttpResponse<String> resp = get(
				orgUrl(org) + PATH_DEPENDABOT_REPOSITORY_ACCESS
						+ "?per_page=100"
		);
		if (resp.statusCode() != 200) {
			throw readFailure(resp, org, PATH_DEPENDABOT_REPOSITORY_ACCESS);
		}
		String field = "accessible_repositories";
		var pages = new ArrayList<>(List.of(resp));
		pages.addAll(remainingPages(resp, field));
		var repositories = new ArrayList<DependabotRepositoryAccessResponse.@Nullable AccessibleRepository>();
		for (HttpResponse<String> page : pages) {
			for (JsonNode item : arrayItems(page, field)) {
				repositories.add(
						item.isNull() ? null
								: convertValue(
										page,
										item,
										DependabotRepositoryAccessResponse.AccessibleRepository.class
								)
				);
			}
		}
		return new DependabotRepositoryAccessResponse(repositories);
	}

	public void updateOrgDependabotRepositoryAccess(
			String org,
			DependabotRepositoryAccessRequest change
	) {
		HttpResponse<String> resp = patch(
				orgUrl(org) + PATH_DEPENDABOT_REPOSITORY_ACCESS,
				writeValue(change)
		);
		if (resp.statusCode() != 204) {
			throw writeFailure(resp, org, PATH_DEPENDABOT_REPOSITORY_ACCESS);
		}
	}

	public void setOrgSelfHostedRunnersRepositories(
			String org,
			List<Long> repositoryIds
	) {
		putOrgSetting(
				org,
				PATH_ACTIONS_PERMISSIONS + PATH_SELF_HOSTED_RUNNERS
						+ "/repositories",
				new SelectedRepositoryIdsRequest(repositoryIds)
		);
	}

	public OrgImmutableReleasesResponse getOrgImmutableReleases(String org) {
		return getOrgSetting(
				org,
				PATH_ORG_IMMUTABLE_RELEASES,
				OrgImmutableReleasesResponse.class
		);
	}

	public void updateOrgImmutableReleases(
			String org,
			OrgImmutableReleasesRequest enforcement
	) {
		putOrgSetting(org, PATH_ORG_IMMUTABLE_RELEASES, enforcement);
	}

	/** The repositories that apply under {@code selected}. */
	public List<SelectedRepositoriesResponse.Repository> getOrgImmutableReleasesRepositories(
			String org
	) {
		return getOrgRepositories(
				org,
				PATH_ORG_IMMUTABLE_RELEASES + "/repositories"
		);
	}

	public void setOrgImmutableReleasesRepositories(
			String org,
			List<Long> repositoryIds
	) {
		putOrgSetting(
				org,
				PATH_ORG_IMMUTABLE_RELEASES + "/repositories",
				new SelectedRepositoryIdsRequest(repositoryIds)
		);
	}

	public RepositoryAiScanSettings getAiScan(RepoRef ref) {
		HttpResponse<String> resp = get(
				repoUrl(ref.owner(), ref.name()) + PATH_AI_SCAN
		);
		if (resp.statusCode() != 200) {
			throw readFailure(
					resp,
					ref.owner() + "/" + ref.name(),
					PATH_AI_SCAN
			);
		}
		return readValue(resp, RepositoryAiScanSettings.class);
	}

	/** @return what GitHub has after the change */
	public RepositoryAiScanSettings updateAiScan(
			RepoRef ref,
			RepositoryAiScanSettings settings
	) {
		HttpResponse<String> resp = patch(
				repoUrl(ref.owner(), ref.name()) + PATH_AI_SCAN,
				writeValue(settings)
		);
		if (resp.statusCode() != 200) {
			throw writeFailure(
					resp,
					ref.owner() + "/" + ref.name(),
					PATH_AI_SCAN
			);
		}
		return readValue(resp, RepositoryAiScanSettings.class);
	}

	public AiScanSettings getOrgAiScan(String org) {
		return getOrgSetting(org, PATH_AI_SCAN, AiScanSettings.class);
	}

	/** @return what GitHub has after the change */
	public AiScanSettings updateOrgAiScan(String org, AiScanSettings settings) {
		return patchOrgSetting(
				org,
				PATH_AI_SCAN,
				settings,
				AiScanSettings.class
		);
	}

	/**
	 * GitHub answers 404 where nobody has set a template, with a message that
	 * tells it from the 404 of a token without the right.
	 */
	public OrgOidcSubjectClaim getOrgOidcSubjectClaim(String org) {
		HttpResponse<String> resp = get(orgUrl(org) + PATH_OIDC_SUBJECT_CLAIM);
		if (resp.statusCode() == 404 && errorMessage(resp.body())
				.startsWith("No Actions OIDC custom sub claim template")) {
			return OrgOidcSubjectClaim.NONE;
		}
		if (resp.statusCode() != 200) {
			throw readFailure(resp, org, PATH_OIDC_SUBJECT_CLAIM);
		}
		return readValue(resp, OrgOidcSubjectClaim.class);
	}

	public void updateOrgOidcSubjectClaim(
			String org,
			OrgOidcSubjectClaim claim
	) {
		HttpResponse<String> resp = put(
				orgUrl(org) + PATH_OIDC_SUBJECT_CLAIM,
				writeValue(claim)
		);
		if (resp.statusCode() != 201) {
			throw writeFailure(resp, org, PATH_OIDC_SUBJECT_CLAIM);
		}
	}

	public List<OidcCustomPropertyResponse> getOrgOidcCustomProperties(
			String org
	) {
		HttpResponse<String> resp = get(
				orgUrl(org) + PATH_OIDC_CUSTOM_PROPERTIES
		);
		if (resp.statusCode() != 200) {
			throw readFailure(resp, org, PATH_OIDC_CUSTOM_PROPERTIES);
		}
		return collectPaginatedArrayItems(
				resp,
				null,
				OidcCustomPropertyResponse.class
		);
	}

	public void addOrgOidcCustomProperty(String org, String property) {
		HttpResponse<String> resp = post(
				orgUrl(org) + PATH_OIDC_CUSTOM_PROPERTIES,
				writeValue(new OidcCustomPropertyRequest(property))
		);
		if (resp.statusCode() != 201) {
			throw writeFailure(resp, org, PATH_OIDC_CUSTOM_PROPERTIES);
		}
	}

	/** The most a repository of the organization may set for itself. */
	public ActionsCacheRetention getOrgActionsCacheRetention(String org) {
		return getOrgSetting(
				organizationsUrl(org),
				org,
				PATH_CACHE_RETENTION,
				ActionsCacheRetention.class
		);
	}

	public void updateOrgActionsCacheRetention(
			String org,
			ActionsCacheRetention retention
	) {
		putOrgSetting(
				organizationsUrl(org),
				org,
				PATH_CACHE_RETENTION,
				retention
		);
	}

	/** The most a repository of the organization may set for itself. */
	public ActionsCacheStorage getOrgActionsCacheStorage(String org) {
		return getOrgSetting(
				organizationsUrl(org),
				org,
				PATH_CACHE_STORAGE,
				ActionsCacheStorage.class
		);
	}

	public void updateOrgActionsCacheStorage(
			String org,
			ActionsCacheStorage storage
	) {
		putOrgSetting(organizationsUrl(org), org, PATH_CACHE_STORAGE, storage);
	}

	public PullRequestCreationCapResponse getOrgPullRequestCreationCap(
			String org
	) {
		return getOrgSetting(
				org,
				PATH_CREATION_CAP,
				PullRequestCreationCapResponse.class
		);
	}

	public PullRequestCreationCapResponse updateOrgPullRequestCreationCap(
			String org,
			PullRequestCreationCapRequest cap
	) {
		HttpResponse<String> resp = patch(
				orgUrl(org) + PATH_CREATION_CAP,
				writeValue(cap)
		);
		if (resp.statusCode() != 200) {
			throw writeFailure(resp, org, PATH_CREATION_CAP);
		}
		return readValue(resp, PullRequestCreationCapResponse.class);
	}

	public List<IssueTypeResponse> getIssueTypes(String org) {
		return getOrgList(org, PATH_ISSUE_TYPES, IssueTypeResponse.class);
	}

	public IssueTypeResponse createIssueType(
			String org,
			IssueTypeRequest type
	) {
		return issueType(
				post(orgUrl(org) + PATH_ISSUE_TYPES, writeValue(type)),
				org,
				PATH_ISSUE_TYPES
		);
	}

	public IssueTypeResponse updateIssueType(
			String org,
			long id,
			IssueTypeRequest type
	) {
		String path = PATH_ISSUE_TYPES + "/" + id;
		return issueType(put(orgUrl(org) + path, writeValue(type)), org, path);
	}

	private IssueTypeResponse issueType(
			HttpResponse<String> resp,
			String org,
			String path
	) {
		if (resp.statusCode() != 200) {
			throw writeFailure(resp, org, path);
		}
		return readValue(resp, IssueTypeResponse.class);
	}

	public List<OrgBudget> getOrgBudgets(String org) {
		HttpResponse<String> resp = get(budgetsUrl(org) + "?per_page=100");
		if (resp.statusCode() != 200) {
			throw readFailure(resp, org, PATH_BUDGETS);
		}
		return collectPaginatedArrayItems(resp, "budgets", OrgBudget.class);
	}

	public BudgetWriteResponse createOrgBudget(
			String org,
			BudgetCreateRequest budget
	) {
		return budget(
				post(budgetsUrl(org), writeValue(budget)),
				org,
				PATH_BUDGETS
		);
	}

	public BudgetWriteResponse updateOrgBudget(
			String org,
			String id,
			BudgetUpdateRequest budget
	) {
		String path = "/" + encodePathSegment(id);
		return budget(
				patch(budgetsUrl(org) + path, writeValue(budget)),
				org,
				PATH_BUDGETS + path
		);
	}

	private BudgetWriteResponse budget(
			HttpResponse<String> resp,
			String org,
			String path
	) {
		if (resp.statusCode() != 200) {
			throw writeFailure(resp, org, path);
		}
		return readValue(resp, BudgetWriteResponse.class);
	}

	/** Under another root than the organization's other settings. */
	private String budgetsUrl(String org) {
		return baseUrl + "/organizations/" + encodePathSegment(org)
				+ PATH_BUDGETS;
	}

	public List<IssueFieldResponse> getIssueFields(String org) {
		return getOrgList(org, PATH_ISSUE_FIELDS, IssueFieldResponse.class);
	}

	public IssueFieldResponse createIssueField(
			String org,
			IssueFieldCreateRequest field
	) {
		return issueField(
				post(orgUrl(org) + PATH_ISSUE_FIELDS, writeValue(field)),
				org,
				PATH_ISSUE_FIELDS
		);
	}

	public IssueFieldResponse updateIssueField(
			String org,
			long id,
			IssueFieldUpdateRequest field
	) {
		String path = PATH_ISSUE_FIELDS + "/" + id;
		return issueField(
				patch(orgUrl(org) + path, writeValue(field)),
				org,
				path
		);
	}

	private IssueFieldResponse issueField(
			HttpResponse<String> resp,
			String org,
			String path
	) {
		if (resp.statusCode() != 200) {
			throw writeFailure(resp, org, path);
		}
		return readValue(resp, IssueFieldResponse.class);
	}

	public List<OrganizationRolesResponse.Role> getOrganizationRoles(
			String org
	) {
		return getOrgSetting(
				org,
				PATH_ORGANIZATION_ROLES,
				OrganizationRolesResponse.class
		).roles();
	}

	public List<RoleTeamResponse> getOrganizationRoleTeams(
			String org,
			long roleId
	) {
		return getOrgList(
				org,
				PATH_ORGANIZATION_ROLES + "/" + roleId + "/teams",
				RoleTeamResponse.class
		);
	}

	public List<RoleUserResponse> getOrganizationRoleUsers(
			String org,
			long roleId
	) {
		return getOrgList(
				org,
				PATH_ORGANIZATION_ROLES + "/" + roleId + "/users",
				RoleUserResponse.class
		);
	}

	public void giveTeamOrganizationRole(String org, String slug, long roleId) {
		giveOrganizationRole(org, "/teams/" + encodePathSegment(slug), roleId);
	}

	public void giveUserOrganizationRole(
			String org,
			String login,
			long roleId
	) {
		giveOrganizationRole(org, "/users/" + encodePathSegment(login), roleId);
	}

	private void giveOrganizationRole(String org, String to, long roleId) {
		String path = PATH_ORGANIZATION_ROLES + to + "/" + roleId;
		HttpResponse<String> resp = put(orgUrl(org) + path);
		if (resp.statusCode() != 204) {
			throw writeFailure(resp, org, path);
		}
	}

	public CopilotCodeReviewPolicyResponse getOrgCopilotCodeReviewPolicy(
			String org
	) {
		return getOrgSetting(
				org,
				PATH_COPILOT_REVIEW_POLICY,
				CopilotCodeReviewPolicyResponse.class
		);
	}

	public void updateOrgCopilotCodeReviewPolicy(
			String org,
			CopilotCodeReviewPolicyRequest policy
	) {
		putOrgSetting(org, PATH_COPILOT_REVIEW_POLICY, policy);
	}

	public CopilotCodeReviewOrgSettingsResponse getOrgCopilotCodeReviewSettings(
			String org
	) {
		return getOrgSetting(
				org,
				PATH_COPILOT_REVIEW_SETTINGS,
				CopilotCodeReviewOrgSettingsResponse.class
		);
	}

	/** @return what GitHub has after the change */
	public CopilotCodeReviewOrgSettingsResponse updateOrgCopilotCodeReviewSettings(
			String org,
			CopilotCodeReviewOrgSettingsRequest settings
	) {
		return patchOrgSetting(
				org,
				PATH_COPILOT_REVIEW_SETTINGS,
				settings,
				CopilotCodeReviewOrgSettingsResponse.class
		);
	}

	public CopilotCloudAgentPermissions getOrgCopilotCloudAgent(String org) {
		return getOrgSetting(
				org,
				PATH_COPILOT_CLOUD_AGENT,
				CopilotCloudAgentPermissions.class
		);
	}

	public void updateOrgCopilotCloudAgent(
			String org,
			CopilotCloudAgentPermissions permissions
	) {
		putOrgSetting(org, PATH_COPILOT_CLOUD_AGENT, permissions);
	}

	/** The repositories that apply under {@code selected}. */
	public List<SelectedRepositoriesResponse.Repository> getOrgCopilotCloudAgentRepositories(
			String org
	) {
		return getOrgRepositories(
				org,
				PATH_COPILOT_CLOUD_AGENT + "/repositories"
		);
	}

	public void setOrgCopilotCloudAgentRepositories(
			String org,
			List<Long> repositoryIds
	) {
		putOrgSetting(
				org,
				PATH_COPILOT_CLOUD_AGENT + "/repositories",
				new SelectedRepositoryIdsRequest(repositoryIds)
		);
	}

	/**
	 * An object with the rules of each repository, whose names are its fields.
	 */
	public JsonNode getOrgCopilotContentExclusion(String org) {
		// Taken for "no rules", an answer that is no object would have a fix
		// delete all there are.
		return getOrgSetting(
				org,
				PATH_COPILOT_CONTENT_EXCLUSION,
				ObjectNode.class
		);
	}

	/** Replaces all rules, with the comments GitHub's answer does not show. */
	public void setOrgCopilotContentExclusion(
			String org,
			Map<String, List<String>> rules
	) {
		HttpResponse<String> resp = put(
				orgUrl(org) + PATH_COPILOT_CONTENT_EXCLUSION,
				writeValue(rules)
		);
		if (resp.statusCode() != 200) {
			throw writeFailure(resp, org, PATH_COPILOT_CONTENT_EXCLUSION);
		}
	}

	/** The cache limits alone are not below {@code /orgs}. */
	private String organizationsUrl(String org) {
		return baseUrl + "/organizations/" + encodePathSegment(org);
	}

	private <T> T getOrgSetting(String org, String path, Class<T> type) {
		return getOrgSetting(orgUrl(org), org, path, type);
	}

	private <T> T getOrgSetting(
			String url,
			String org,
			String path,
			Class<T> type
	) {
		HttpResponse<String> resp = get(url + path);
		if (resp.statusCode() != 200) {
			throw readFailure(resp, org, path);
		}
		return readValue(resp, type);
	}

	private <T> List<T> getOrgList(String org, String path, Class<T> type) {
		HttpResponse<String> resp = get(orgUrl(org) + path + "?per_page=100");
		if (resp.statusCode() != 200) {
			throw readFailure(resp, org, path);
		}
		return collectPaginatedArrayItems(resp, null, type);
	}

	private GitHubApiException readFailure(
			HttpResponse<String> resp,
			String org,
			String path
	) {
		return readFailure(resp, "GET " + path + " on " + org);
	}

	private static final String NEXT_PAGE = "fetching next page";

	/** For an answer that a read and a write share. */
	private GitHubApiException failure(
			HttpResponse<String> resp,
			String request
	) {
		return "GET".equals(resp.request().method())
				? readFailure(resp, request)
				: new GitHubApiException(
						"HTTP " + resp.statusCode() + " " + request + ": "
								+ errorMessage(resp.body())
				);
	}

	/** A {@link ReadRefusedException} where asking again would not help. */
	private GitHubApiException readFailure(
			HttpResponse<String> resp,
			String request
	) {
		String message = "HTTP " + resp.statusCode() + " " + request + ": "
				+ errorMessage(resp.body());
		boolean refused = switch (resp.statusCode()) {
		case 403 -> !rateLimited(resp);
		case 402, 404, 405, 409, 422 -> true;
		default -> false;
		};
		return refused ? new ReadRefusedException(message)
				: new GitHubApiException(message);
	}

	private <T> T patchOrgSetting(
			String org,
			String path,
			Object body,
			Class<T> type
	) {
		HttpResponse<String> resp = patch(orgUrl(org) + path, writeValue(body));
		if (resp.statusCode() != 200) {
			throw writeFailure(resp, org, path);
		}
		return readValue(resp, type);
	}

	private void putOrgSetting(String org, String path, Object body) {
		putOrgSetting(orgUrl(org), org, path, body);
	}

	private void putOrgSetting(
			String url,
			String org,
			String path,
			Object body
	) {
		HttpResponse<String> resp = put(url + path, writeValue(body));
		if (resp.statusCode() != 204) {
			throw writeFailure(resp, org, path);
		}
	}

	private static GitHubApiException writeFailure(
			HttpResponse<String> resp,
			String org,
			String path
	) {
		String message = "HTTP " + resp.statusCode() + " updating " + path
				+ " on " + org + ": " + resp.body();
		if (resp.statusCode() >= 500) {
			return new OutcomeUnknownException(message);
		}
		return refused(resp) ? new RequestRefusedException(message)
				: new GitHubApiException(message);
	}

	public WorkflowPermissions getOrgWorkflowPermissions(String org) {
		HttpResponse<String> resp = get(
				orgUrl(org) + "/actions/permissions/workflow"
		);
		if (resp.statusCode() != 200) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " GET workflow permissions on " + org + ": "
							+ resp.body()
			);
		}
		return readValue(resp, WorkflowPermissions.class);
	}

	public void updateOrgWorkflowPermissions(
			String org,
			WorkflowPermissions permissions
	) {
		HttpResponse<String> resp = put(
				orgUrl(org) + "/actions/permissions/workflow",
				writeValue(permissions)
		);
		if (resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode()
							+ " updating workflow permissions on " + org + ": "
							+ resp.body()
			);
		}
	}

	public List<OrgSecretResponse> getOrgSecrets(
			String org,
			SecretStore store
	) {
		String path = secretsPath(store);
		HttpResponse<String> resp = get(orgUrl(org) + path + "?per_page=100");
		if (resp.statusCode() != 200) {
			throw readFailure(resp, org, path);
		}
		return collectPaginatedArrayItems(
				resp,
				"secrets",
				OrgSecretResponse.class
		);
	}

	public OrgSecretResponse getOrgSecret(
			String org,
			SecretStore store,
			String name
	) {
		return getOrgSetting(
				org,
				secretsPath(store) + "/" + encodePathSegment(name),
				OrgSecretResponse.class
		);
	}

	/** The repositories a {@code selected} secret is shared with. */
	public List<SelectedRepositoriesResponse.Repository> getOrgSecretRepositories(
			String org,
			SecretStore store,
			String name
	) {
		return getOrgRepositories(
				org,
				secretsPath(store) + "/" + encodePathSegment(name)
						+ "/repositories"
		);
	}

	/** As {@link #createOrUpdateSecret}, with a key per store too. */
	public void createOrUpdateOrgSecret(
			String org,
			SecretStore store,
			String name,
			String value,
			SecretVisibility visibility,
			List<Long> selectedRepositoryIds
	) {
		String url = orgUrl(org) + secretsPath(store);
		var publicKey = secretPublicKey(
				url,
				"org " + store.label() + " secret public key on " + org
		);
		var request = new OrgSecretRequest(
				Secrets.encryptSecret(publicKey.key(), value),
				publicKey.keyId(),
				visibility,
				visibility == SecretVisibility.SELECTED ? selectedRepositoryIds
						: null
		);
		HttpResponse<String> resp = put(
				url + "/" + encodePathSegment(name),
				writeValue(request)
		);
		if (resp.statusCode() != 201 && resp.statusCode() != 204) {
			throw new GitHubApiException(
					"HTTP " + resp.statusCode() + " PUT org " + store.label()
							+ " secret " + name + " on " + org + ": "
							+ resp.body()
			);
		}
	}

	private static final String PRIVATE_REGISTRIES = "/private-registries";

	private static String privateRegistryPath(String name) {
		return PRIVATE_REGISTRIES + "/" + encodePathSegment(name);
	}

	/** Without the repositories a {@code selected} one is shared with. */
	public List<PrivateRegistryResponse> getOrgPrivateRegistries(String org) {
		HttpResponse<String> resp = get(
				orgUrl(org) + PRIVATE_REGISTRIES + "?per_page=100"
		);
		if (resp.statusCode() != 200) {
			throw readFailure(resp, org, PRIVATE_REGISTRIES);
		}
		return collectPaginatedArrayItems(
				resp,
				"configurations",
				PrivateRegistryResponse.class
		);
	}

	public PrivateRegistryResponse getOrgPrivateRegistry(
			String org,
			String name
	) {
		return getOrgSetting(
				org,
				privateRegistryPath(name),
				PrivateRegistryResponse.class
		);
	}

	/** A value sealed with the public key of the private registries. */
	public SecretRequest encryptForPrivateRegistry(String org, String value) {
		return encrypt(
				secretPublicKey(
						orgUrl(org) + PRIVATE_REGISTRIES,
						"private registries public key on " + org
				),
				value
		);
	}

	public PrivateRegistryResponse createOrgPrivateRegistry(
			String org,
			PrivateRegistryCreateRequest request
	) {
		HttpResponse<String> resp = post(
				orgUrl(org) + PRIVATE_REGISTRIES,
				writeValue(request)
		);
		if (resp.statusCode() != 201) {
			throw writeFailure(resp, org, PRIVATE_REGISTRIES);
		}
		return readValue(resp, PrivateRegistryResponse.class);
	}

	public void updateOrgPrivateRegistry(
			String org,
			String name,
			PrivateRegistrySecretUpdateRequest request
	) {
		patchOrgPrivateRegistry(org, name, request);
	}

	public void updateOrgPrivateRegistry(
			String org,
			String name,
			PrivateRegistryUpdateRequest request
	) {
		patchOrgPrivateRegistry(org, name, request);
	}

	private void patchOrgPrivateRegistry(
			String org,
			String name,
			Object request
	) {
		String path = privateRegistryPath(name);
		HttpResponse<String> resp = patch(
				orgUrl(org) + path,
				writeValue(request)
		);
		if (resp.statusCode() != 204) {
			throw writeFailure(resp, org, path);
		}
	}

	public void deleteOrgPrivateRegistry(String org, String name) {
		deleteSecret(
				orgUrl(org) + privateRegistryPath(name),
				"private registry " + name + " on " + org
		);
	}

	private static String secretsPath(SecretStore store) {
		return "/" + store.path() + "/secrets";
	}

	// ─── Pagination
	// ──────────────────────────────────────────────────────────

	/**
	 * Collects all items from a paginated API response, following Link headers.
	 * The caller is responsible for validating the status of {@code firstResp}.
	 * {@code arrayField} names the JSON field that holds the array on each
	 * page; pass {@code null} when the page body is itself the array.
	 */
	private <T> List<T> collectPaginatedArrayItems(
			HttpResponse<String> firstResp,
			@Nullable String arrayField,
			Class<T> type
	) {
		List<T> items = new ArrayList<>(
				convertAll(firstResp, arrayField, type)
		);
		items.addAll(remainingItems(firstResp, arrayField, type));
		return List.copyOf(items);
	}

	/** Every item after the first page's, the pages fetched together. */
	private <T> List<T> remainingItems(
			HttpResponse<String> firstResp,
			@Nullable String arrayField,
			Class<T> type
	) {
		return remainingPages(firstResp, arrayField).stream()
				.flatMap(page -> convertAll(page, arrayField, type).stream())
				.toList();
	}

	private <T> List<T> convertAll(
			HttpResponse<String> page,
			@Nullable String arrayField,
			Class<T> type
	) {
		return arrayItems(page, arrayField).stream()
				.map(item -> convertValue(page, item, type))
				.toList();
	}

	/** Without the list a fix would take it for empty and create everything. */
	private List<JsonNode> arrayItems(
			HttpResponse<String> resp,
			@Nullable String arrayField
	) {
		JsonNode page = readTree(resp);
		JsonNode array = arrayField != null ? page.path(arrayField) : page;
		if (!array.isArray()) {
			throw unreadable(
					resp,
					arrayField != null ? arrayField + ": it is no list"
							: "it is no list"
			);
		}
		List<JsonNode> items = new ArrayList<>();
		for (JsonNode item : array) {
			items.add(item);
		}
		return items;
	}

	/**
	 * Every page after the first, in order.
	 * <p>
	 * A paginated GitHub response carries {@code rel="last"} as well as
	 * {@code rel="next"}, so the page count is known from the first answer and
	 * the rest can be asked for together. Walking {@code rel="next"} paid one
	 * round trip per page in series instead: the two pages of
	 * {@code /user/repos} for a 101-repository account were the first 1.31s of
	 * a check, before any repository had started.
	 * <p>
	 * Falls back to the walk when there is no {@code rel="last"} — GitHub omits
	 * it on the final page, and a cursor-paginated endpoint never sends one.
	 * Either way the listing is whatever the first response announced: a page
	 * added while it is being read is missed by both —
	 * {@link #withGrowthFallback} is what catches one added since.
	 */
	private List<HttpResponse<String>> remainingPages(
			HttpResponse<String> firstResp,
			@Nullable String arrayField
	) {
		String last = extractLink(
				firstResp.headers().firstValue("Link").orElse(""),
				"last"
		);
		int lastPage = last == null ? 0 : pageNumber(last);
		List<HttpResponse<String>> pages = lastPage < 2
				? walkNextLinks(firstResp)
				: fetchPages(last, lastPage);
		return withGrowthFallback(firstResp, pages, arrayField);
	}

	private List<HttpResponse<String>> fetchPages(
			@Nullable String last,
			int lastPage
	) {
		try (ExecutorService executor = Executors
				.newVirtualThreadPerTaskExecutor()) {
			List<Future<HttpResponse<String>>> pending = IntStream
					.rangeClosed(2, lastPage)
					.mapToObj(page -> pageUrl(last, page))
					.map(url -> executor.submit(() -> get(url)))
					.toList();
			return pending.stream().map(GitHubClient::await).map(resp -> {
				if (resp.statusCode() != 200) {
					throw readFailure(resp, NEXT_PAGE);
				}
				return resp;
			}).toList();
		}
	}

	/**
	 * A cached page one can say the listing ends where it no longer does: a
	 * page that was exactly one page's worth of items carried no {@code Link}
	 * at all, and a cached {@code rel="last"} stops naming a page added past it
	 * — either way GitHub's 304 answers with no {@code Link} to say so (see
	 * {@link CachedHttpResponse}), so there is nothing in the response to
	 * notice the listing has grown. This does not depend on how GitHub computes
	 * a listing's ETag: whatever the final page assembled so far turns out to
	 * be, one that came back exactly full is probed for one page more, whether
	 * or not anything was ever cached. A genuinely final full page costs one
	 * wasted request; a grown one is the request that would otherwise never
	 * have been sent.
	 */
	private List<HttpResponse<String>> withGrowthFallback(
			HttpResponse<String> firstResp,
			List<HttpResponse<String>> pages,
			@Nullable String arrayField
	) {
		HttpResponse<String> finalPage = pages.isEmpty() ? firstResp
				: pages.get(pages.size() - 1);
		int perPage = perPage(finalPage.request().uri().toString());
		if (perPage <= 0
				|| arrayItems(finalPage, arrayField).size() != perPage) {
			return pages;
		}
		HttpResponse<String> probe = get(forcedNextPageUrl(finalPage));
		if (probe.statusCode() != 200) {
			throw readFailure(probe, NEXT_PAGE);
		}
		if (arrayItems(probe, arrayField).isEmpty()) {
			return pages;
		}
		List<HttpResponse<String>> grown = new ArrayList<>(pages);
		grown.add(probe);
		grown.addAll(walkNextLinks(probe));
		return grown;
	}

	/**
	 * The next page's URL, whether or not {@code page} just fetched carried an
	 * explicit {@code page} parameter of its own — page one's never does.
	 */
	private static String forcedNextPageUrl(HttpResponse<String> page) {
		String url = page.request().uri().toString();
		int current = pageNumber(url);
		return current == 0 ? url + "&page=2" : pageUrl(url, current + 1);
	}

	private List<HttpResponse<String>> walkNextLinks(
			HttpResponse<String> firstResp
	) {
		List<HttpResponse<String>> pages = new ArrayList<>();
		HttpResponse<String> resp = firstResp;
		String next;
		while ((next = extractLink(
				resp.headers().firstValue("Link").orElse(""),
				"next"
		)) != null) {
			resp = get(next);
			if (resp.statusCode() != 200) {
				throw readFailure(resp, NEXT_PAGE);
			}
			pages.add(resp);
		}
		return pages;
	}

	/**
	 * Rethrows the page request's own exception rather than an
	 * {@link ExecutionException} wrapping it, so a failed page reads the same
	 * whether it was fetched in parallel or walked to. Everything a page
	 * request throws is a {@link GitHubApiException} already; anything else is
	 * a {@link DriftyFaultException}.
	 */
	private static <T> T await(Future<T> pending) {
		try {
			return pending.get();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new GitHubApiException("Interrupted fetching a page", e);
		} catch (ExecutionException e) {
			Throwable cause = e.getCause();
			if (cause == null) {
				throw new GitHubApiException(e.getMessage(), e);
			}
			if (cause instanceof GitHubApiException failed) {
				throw failed;
			}
			if (cause instanceof Error error) {
				throw error;
			}
			throw new DriftyFaultException(cause);
		}
	}

	private static String pageUrl(@Nullable String url, int page) {
		return PAGE_PARAM.matcher(url)
				.replaceFirst(match -> match.group(1) + page);
	}

	private static int pageNumber(String url) {
		Matcher matcher = PAGE_PARAM.matcher(url);
		if (!matcher.find()) {
			return 0;
		}
		try {
			return Integer.parseInt(matcher.group(2));
		} catch (NumberFormatException e) {
			return 0;
		}
	}

	private static int perPage(String url) {
		Matcher matcher = PER_PAGE_PARAM.matcher(url);
		if (!matcher.find()) {
			return 0;
		}
		try {
			return Integer.parseInt(matcher.group(1));
		} catch (NumberFormatException e) {
			return 0;
		}
	}

	private String repoUrl(String owner, String repo) {
		return baseUrl + "/repos/" + encodePathSegment(owner) + "/"
				+ encodePathSegment(repo);
	}

	private String orgUrl(String org) {
		return baseUrl + "/orgs/" + encodePathSegment(org);
	}

	private String pagesUrl(String owner, String repo) {
		return repoUrl(owner, repo) + "/pages";
	}

	private String branchProtectionUrl(
			String owner,
			String repo,
			String branch
	) {
		return repoUrl(owner, repo) + "/branches/" + encodePathSegment(branch)
				+ "/protection";
	}

	private String environmentUrl(String owner, String repo, String env) {
		return repoUrl(owner, repo) + "/environments/" + encodePathSegment(env);
	}

	private String rulesetUrl(String owner, String repo, long rulesetId) {
		return repoUrl(owner, repo) + "/rulesets/" + rulesetId;
	}

	private <T> T readValue(HttpResponse<String> resp, Class<T> type) {
		T value;
		try {
			value = ("GET".equals(resp.request().method()) ? mapper : writing)
					.readValue(resp.body(), type);
		} catch (IOException e) {
			throw unreadable(resp, e);
		}
		if (value == null) {
			throw unreadable(resp, "it is null");
		}
		return value;
	}

	private <T> T convertValue(
			HttpResponse<String> resp,
			JsonNode item,
			Class<T> type
	) {
		if (item.isNull()) {
			throw unreadable(resp, "an entry of the list is null");
		}
		try {
			return mapper.convertValue(item, type);
		} catch (IllegalArgumentException e) {
			throw unreadable(resp, e.getCause() == null ? e : e.getCause());
		}
	}

	private UnreadableAnswerException unreadable(
			HttpResponse<String> resp,
			String problem
	) {
		forget(resp);
		return UnreadableAnswer.to(request(resp), problem);
	}

	private UnreadableAnswerException unreadable(
			HttpResponse<String> resp,
			Throwable problem
	) {
		forget(resp);
		return UnreadableAnswer.to(request(resp), problem);
	}

	/** Kept, it would be read again at every 304. */
	private void forget(HttpResponse<String> resp) {
		cache.forget(cacheKey(resp.request().uri().toString()));
	}

	private static String request(HttpResponse<String> resp) {
		return resp.request().method() + " "
				+ resp.request().uri().getRawPath();
	}

	private String writeValue(Object value) {
		try {
			return writing.writeValueAsString(value);
		} catch (IOException e) {
			throw new GitHubApiException("Failed to serialize request body", e);
		}
	}

	private JsonNode readTree(HttpResponse<String> resp) {
		try {
			return mapper.readTree(resp.body());
		} catch (IOException e) {
			throw unreadable(resp, e);
		}
	}

	private HttpRequest.Builder requestBuilder(String url) {
		return HttpRequest.newBuilder(URI.create(url))
				.header("Authorization", "Bearer " + token)
				.header("Accept", MEDIA_TYPE_GITHUB)
				.header("X-GitHub-Api-Version", "2026-03-10");
	}

	/**
	 * Sends one request, waiting out and re-sending through a rate limit.
	 * <p>
	 * Two different things arrive as one here. A response that is otherwise
	 * fine but reports the budget spent is returned to the caller — it holds
	 * the data — after a pause that keeps the <em>next</em> request from being
	 * the one that is refused. A response that GitHub refused <em>because</em>
	 * of a limit carries no data, so it is re-sent after the pause: handing a
	 * secondary limit's 403 to the caller reported a group as unreadable that
	 * had never been read, and there is no field of the response that says
	 * which it was.
	 * <p>
	 * Either way the pause is handed to {@link RequestPacer} before this thread
	 * sleeps it out, because the limit is the token's and not this request's:
	 * every other thread has to stop too, or they spend the pause collecting
	 * refusals of their own.
	 */
	private HttpResponse<String> sendRequest(HttpRequest request) {
		return sendRequest(request, RequestPacer.pointsFor(request));
	}

	/** @param points what the request costs {@link RequestPacer} */
	private HttpResponse<String> sendRequest(HttpRequest request, int points) {
		try {
			for (int attempt = 1;; attempt++) {
				HttpResponse<String> resp = sendBounded(request, points);
				Duration pause = rateLimitPause(resp);
				if (pause == null) {
					return resp;
				}
				pacer.backOffFor(pause);
				report(pause, request);
				Thread.sleep(pause);
				if (!rateLimited(resp) || attempt == RATE_LIMIT_ATTEMPTS) {
					return resp;
				}
			}
		} catch (IOException e) {
			throw new OutcomeUnknownException(
					request.method() + " " + request.uri() + " failed: "
							+ cause(request, e),
					e
			);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new OutcomeUnknownException(
					request.method() + " " + request.uri() + " interrupted",
					e
			);
		}
	}

	/**
	 * The JDK leaves the message out where the host has no address, and on
	 * Linux for a refused connection too.
	 */
	static String cause(HttpRequest request, IOException failure) {
		String message = null;
		for (Throwable t = failure; t != null; t = t.getCause()) {
			if (t instanceof UnresolvedAddressException) {
				return "cannot resolve " + request.uri().getHost();
			}
			if (message == null && t.getMessage() != null
					&& !t.getMessage().isBlank()) {
				message = t.getMessage();
			}
		}
		if (message != null) {
			return message;
		}
		return failure instanceof ConnectException
				? "cannot connect to " + request.uri().getHost()
				: failure.getClass().getSimpleName();
	}

	/**
	 * Sends one request, holding a permit for as long as it is in flight — see
	 * {@link #MAX_CONCURRENT_REQUESTS}. The permit is gone by the time
	 * {@code sendRequest} waits out a rate limit, so a thread parked until the
	 * reset is not holding a stream while it waits, and the pacer's own wait is
	 * taken before the permit for the same reason.
	 */
	private HttpResponse<String> sendBounded(HttpRequest request, int points)
			throws IOException, InterruptedException {
		reportPacing(pacer.awaitTurn(points));
		inFlight.acquire();
		try {
			return http.send(request, HttpResponse.BodyHandlers.ofString());
		} finally {
			inFlight.release();
		}
	}

	/**
	 * One GET, asked conditionally when drifty has seen the answer before.
	 * <p>
	 * GitHub does not charge a 304 against the primary rate limit — an
	 * unchanged account costs nothing of the 5000 an hour — and the request
	 * still carries the current token, so a 304 is proof that this token may
	 * read the resource. {@code max-age} is ignored on purpose: a body is only
	 * ever used to fill in a 304 GitHub has just sent.
	 */
	private HttpResponse<String> get(String url) {
		return get(url, MEDIA_TYPE_GITHUB);
	}

	private HttpResponse<String> get(String url, String accept) {
		String key = cacheKey(url);
		ResponseCache.Entry cached = cache.lookup(key);
		HttpRequest.Builder builder = requestBuilder(url)
				.setHeader("Accept", accept)
				.GET();
		if (cached != null) {
			builder.header(HEADER_IF_NONE_MATCH, cached.etag());
		}
		HttpResponse<String> resp = sendRequest(builder.build());
		if (resp.statusCode() == 304 && cached != null) {
			cache.confirm(key);
			return new CachedHttpResponse(resp, cached);
		}
		if (resp.statusCode() == 200) {
			resp.headers()
					.firstValue("ETag")
					.ifPresent(
							etag -> cache.store(
									key,
									etag,
									resp.body(),
									resp.headers()
											.firstValue("Link")
											.orElse(null)
							)
					);
		}
		return resp;
	}

	/**
	 * What an entry is filed under: the URL without the host, so the file reads
	 * as {@code /repos/ArloL/drifty} and a WireMock port never reaches it.
	 */
	private String cacheKey(String url) {
		return url.startsWith(baseUrl) ? url.substring(baseUrl.length()) : url;
	}

	private HttpResponse<String> post(String url, String body) {
		return sendRequest(
				requestBuilder(url).header(HEADER_CONTENT_TYPE, MEDIA_TYPE_JSON)
						.POST(HttpRequest.BodyPublishers.ofString(body))
						.build()
		);
	}

	private HttpResponse<String> patch(String url, String body) {
		return sendRequest(
				requestBuilder(url).header(HEADER_CONTENT_TYPE, MEDIA_TYPE_JSON)
						.method(
								"PATCH",
								HttpRequest.BodyPublishers.ofString(body)
						)
						.build()
		);
	}

	private HttpResponse<String> put(String url, String body) {
		return sendRequest(
				requestBuilder(url).header(HEADER_CONTENT_TYPE, MEDIA_TYPE_JSON)
						.PUT(HttpRequest.BodyPublishers.ofString(body))
						.build()
		);
	}

	private HttpResponse<String> put(String url) {
		return sendRequest(
				requestBuilder(url).PUT(HttpRequest.BodyPublishers.noBody())
						.build()
		);
	}

	private HttpResponse<String> delete(String url) {
		return sendRequest(requestBuilder(url).DELETE().build());
	}

	/**
	 * Whether GitHub refused this request to protect a rate limit, rather than
	 * on its merits.
	 * <p>
	 * A secondary limit answers 403 or 429 with {@code Retry-After} or says so
	 * in its text alone; the primary one answers either status with
	 * {@code X-RateLimit-Remaining: 0}. A plain 403 — a token without a scope,
	 * an endpoint an organization does not have — carries none of it, and has
	 * to keep reaching the caller as the failure it is, since that is what
	 * {@code FetchFailures} turns into the group's note.
	 */
	private boolean rateLimited(HttpResponse<String> resp) {
		if (resp.statusCode() != 403 && resp.statusCode() != 429) {
			return false;
		}
		return resp.headers().firstValue("Retry-After").isPresent()
				|| budgetSpent(resp)
				|| errorMessage(resp.body()).toLowerCase(Locale.ROOT)
						.contains("secondary rate limit");
	}

	private static boolean budgetSpent(HttpResponse<String> resp) {
		return "0".equals(
				resp.headers()
						.firstValue("X-RateLimit-Remaining")
						.orElse("1000")
		);
	}

	/**
	 * How long to stay off the API after this response, or {@code null} when
	 * nothing in it says to wait.
	 * <p>
	 * {@code Retry-After} is all a secondary limit says, if anything, and is a
	 * number of seconds from now; {@code X-RateLimit-Reset} is what the primary
	 * limit says and is an absolute epoch second. It is read only on a response
	 * that was refused, because GitHub also sends {@code Retry-After} on the
	 * 202 of a computation it has not finished, which is not a limit.
	 */
	private @Nullable Duration rateLimitPause(HttpResponse<String> resp) {
		boolean refused = rateLimited(resp);
		if (!refused && !budgetSpent(resp)) {
			return null;
		}
		Optional<String> retryAfter = refused
				? resp.headers().firstValue("Retry-After")
				: Optional.empty();
		if (retryAfter.isPresent()) {
			return Duration
					.ofSeconds(seconds(retryAfter.orElseThrow(), 60) + 1);
		}
		if (!budgetSpent(resp)) {
			// The reset beside it is the primary limit's.
			return untimedPause;
		}
		Duration untilReset = Duration.ofMillis(
				seconds(
						resp.headers()
								.firstValue("X-RateLimit-Reset")
								.orElse("0"),
						0
				) * 1000L - System.currentTimeMillis() + 1000L
		);
		if (untilReset.isPositive()) {
			return untilReset;
		}
		// Refused for a limit that named no window, or named one that has
		// already passed. Re-sending immediately is what earns the next one.
		return refused ? untimedPause : null;
	}

	/**
	 * {@code Retry-After} may be an HTTP date rather than a count of seconds,
	 * and a header can be anything at all — neither is worth failing a run
	 * over, so an unreadable one takes the caller's fallback.
	 */
	private static long seconds(String header, long fallback) {
		try {
			return Long.parseLong(header.trim());
		} catch (NumberFormatException e) {
			return fallback;
		}
	}

	/**
	 * Says once what every thread is about to wait for. Without it the run
	 * printed nothing at all: exhausting the budget parked a check for eight
	 * minutes in silence. With one line per thread it would have printed
	 * {@link #MAX_CONCURRENT_REQUESTS} copies of the same sentence.
	 */
	private void report(Duration pause, HttpRequest request) {
		long end = System.currentTimeMillis() + pause.toMillis();
		long reported = reportedPauseEnd.get();
		if (end - reported < PAUSE_REPORTED_WITHIN_MILLIS
				|| !reportedPauseEnd.compareAndSet(reported, end)) {
			return;
		}
		System.err.printf(
				"Rate limited on %s %s. Waiting %.1f seconds before continuing...%n",
				request.method(),
				request.uri().getPath(),
				pause.toMillis() / 1000.0
		);
	}

	/**
	 * Says once that the run is being slowed on purpose. Without it a check of
	 * an account past {@link RequestPacer#POINTS_PER_MINUTE} looks like a check
	 * that has hung — the same silence an exhausted budget used to park a run
	 * in, arrived at from the other direction.
	 */
	private void reportPacing(long waited) {
		if (waited < PACING_REPORTED_OVER_MILLIS
				|| !reportedPacing.compareAndSet(false, true)) {
			return;
		}
		System.err.printf(
				"Pacing requests to stay inside GitHub's secondary rate limit of %d points a minute. This check will take longer than the API alone would.%n",
				RequestPacer.POINTS_PER_MINUTE
		);
	}

	private static @Nullable String extractLink(
			@Nullable String linkHeader,
			String rel
	) {
		if (linkHeader == null || linkHeader.isBlank()) {
			return null;
		}
		for (String part : linkHeader.split(",")) {
			String[] segments = part.trim().split(";");
			if (segments.length == 2
					&& segments[1].trim().equals("rel=\"" + rel + "\"")) {
				return segments[0].trim().replaceAll("[<>]", "");
			}
		}
		return null;
	}

}
