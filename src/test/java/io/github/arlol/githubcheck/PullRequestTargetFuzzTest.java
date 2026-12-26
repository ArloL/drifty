package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.OutputStream;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.ActionsPoliciesServer;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.OrgActionsPoliciesServer;

/**
 * Random policies on GitHub and in the config, of an organization and of its
 * repositories, over consecutive runs of {@code --fix} with random failures:
 * after no write does {@code pull_request_target} start anything that it did
 * not start before and that the finished config does not clearly ask for, and
 * neither does it in a repository that was archived.
 * <p>
 * Drawn are: paths with {@code *}, {@code ?} and one set, {@code [lr]}; names
 * of policies, repositories and paths in another case; repositories by name,
 * list and property; {@code managed} that leaves the policies out at either
 * level; both flags; archived repositories; a rule drifty does not know; writes
 * that are refused or whose answer gets lost, and refused reads of a
 * repository's policies.
 * <p>
 * Not drawn, and tested by hand at most: negated sets, ranges, {@code **},
 * several paths in one list, an empty include, conditions no config can
 * declare, repositories GitHub does not list, refused reads of the
 * organization's policies, personal accounts.
 * <p>
 * Known to fail: seed 2000926 opens nothing but does not settle, because drifty
 * has to count a policy by a property that the repository does not have.
 * <p>
 * What is right is worked out here from what GitHub was seen to do on
 * 2026-12-26, and shares nothing with drifty's own answer. Never loosen it to
 * make a round pass.
 * <p>
 * {@code JAVA_TOOL_OPTIONS="-Dfuzz.from=0 -Dfuzz.rounds=20000"} runs more.
 */
class PullRequestTargetFuzzTest {

	private static final int FROM = Integer.getInteger("fuzz.from", 0);
	private static final int ROUNDS = Integer.getInteger("fuzz.rounds", 150);
	private static final int RUNS = 4;

	private static final String FOLDER = ".github/workflows/";
	private static final String TARGET = "pull_request_target";
	private static final String GUARD = "drifty: blocks pull_request_target during --fix";

	/** One for each set of the paths in {@link #policy} a file can match. */
	private static final List<String> FILES = List.of(
			"label.yaml",
			"release.yaml",
			"ci.yaml",
			"level.yaml",
			"lease.yaml",
			"local.yaml",
			"lint.yaml",
			"li.yaml",
			"reel.yaml",
			"rest.yaml",
			"roll.yaml",
			"run.yaml",
			"ri.yaml",
			"del.yaml",
			"test.yaml",
			"tool.yaml",
			"docs.yaml",
			"di.yaml",
			"ei.yaml",
			"lapel.yaml",
			"lane.yaml",
			"ravel.yaml",
			"rule.yaml",
			"Label.yaml",
			"Lease.yaml",
			"Local.yaml",
			"Lint.yaml",
			"Li.yaml"
	);

	private static final OrgActionsPoliciesServer GITHUB = new OrgActionsPoliciesServer(
			FILES.stream().map(FOLDER::concat).toList()
	);

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(GITHUB))
			.build();

	private record Repo(
			String name,
			boolean isPublic,
			Map<String, String> properties
	) {
	}

	private static final List<Repo> REPOS = List.of(
			new Repo("web", true, Map.of("tier", "one", "kind", "x")),
			new Repo("docs", true, Map.of("tier", "one")),
			new Repo("api", true, Map.of("kind", "x")),
			new Repo("web-old", true, Map.of()),
			new Repo("vault", false, Map.of("tier", "one"))
	);

	// ─── Policies
	// ─────────────────────────────────────────────────────────

	private enum By {
		NAME, SELECTION, PROPERTY
	}

	/**
	 * A policy of either level.
	 *
	 * @param events  null without an event rule
	 * @param by      null for a repository's own
	 * @param unknown whether it has a rule no config can declare
	 */
	private record Policy(
			String enforcement,
			List<String> include,
			List<String> exclude,
			@Nullable List<String> events,
			boolean lockfile,
			@Nullable By by,
			List<String> repositories,
			List<String> notRepositories,
			boolean unknown
	) {

		boolean isActive() {
			return enforcement.equals("active");
		}

		/** Whether the policy ends GitHub's own block, where it applies. */
		boolean lifts() {
			return events != null
					&& (by == null || !enforcement.equals("disabled"));
		}

		boolean covers(String file) {
			return (include.isEmpty()
					|| include.stream().anyMatch(it -> matches(it, file)))
					&& exclude.stream().noneMatch(it -> matches(it, file));
		}

		boolean appliesTo(Repo repo) {
			return switch (by) {
			case null -> true;
			case NAME ->
				repositories.stream().anyMatch(it -> matches(it, repo.name()))
						&& notRepositories.stream()
								.noneMatch(it -> matches(it, repo.name()));
			case SELECTION -> repositories.contains(repo.name());
			case PROPERTY -> repositories.stream().allMatch(it -> has(repo, it))
					&& notRepositories.stream().noneMatch(it -> has(repo, it));
			};
		}

		private static boolean has(Repo repo, String property) {
			String[] parts = property.split("=");
			String value = parts[0].equals("visibility")
					? repo.isPublic() ? "public" : "private"
					: repo.properties().get(parts[0]);
			return parts[1].equals(value);
		}

		private static boolean matches(String pattern, String name) {
			return pattern.equals("~ALL") || name.matches(
					pattern.replace(".", "\\.")
							.replace("*", ".*")
							.replace("?", ".")
			);
		}

		/** What follows the name in GitHub's JSON. */
		String json() {
			var rules = new ArrayList<String>();
			if (events != null) {
				rules.add(
						"{\"type\": \"restrict_action_events\", \"parameters\": {\"allowed_events\": "
								+ array(events) + "}}"
				);
			}
			if (lockfile) {
				rules.add("{\"type\": \"require_lockfile\"}");
			}
			if (unknown) {
				rules.add("{\"type\": \"brand_new\"}");
			}
			String paths = "\"workflow_path\": {\"include\": " + array(
					include.isEmpty() ? List.of("~ALL") : files(include)
			) + ", \"exclude\": " + array(files(exclude)) + "}";
			String where = switch (by) {
			case null -> "";
			case NAME ->
				", \"repository_name\": {\"include\": " + array(repositories)
						+ ", \"exclude\": " + array(notRepositories) + "}";
			case SELECTION -> ", \"repository_id\": {\"repository_ids\": "
					+ repositories.stream()
							.map(PullRequestTargetFuzzTest::id)
							.toList()
					+ "}";
			case PROPERTY -> ", \"repository_property\": {\"include\": "
					+ properties(repositories) + ", \"exclude\": "
					+ properties(notRepositories) + "}";
			};
			return "\"enforcement\": \"" + enforcement + "\", \"conditions\": {"
					+ paths + where + "}, \"rules\": " + rules;
		}

		private static String array(List<String> values) {
			return values.stream()
					.map(it -> "\"" + it + "\"")
					.collect(Collectors.joining(", ", "[", "]"));
		}

		private static List<String> properties(List<String> properties) {
			return properties.stream()
					.map(it -> it.split("="))
					.map(
							it -> "{\"name\": \"" + it[0]
									+ "\", \"property_values\": [\"" + it[1]
									+ "\"], \"source\": \"" + source(it[0])
									+ "\"}"
					)
					.toList();
		}

		private static String source(String property) {
			return property.equals("visibility") ? "system" : "custom";
		}

		private static List<String> files(List<String> names) {
			return names.stream().map(FOLDER::concat).toList();
		}

		Drifty.ActionsPolicy own() {
			var own = Desired.actionsPolicy()
					.withEnforcement(level())
					.withIncludeWorkflows(files(include))
					.withExcludeWorkflows(files(exclude))
					.withRequireLockfile(lockfile);
			return events == null ? own : own.withAllowedEvents(allowed());
		}

		Drifty.OrgActionsPolicy organizations() {
			var policy = Desired.orgActionsPolicy()
					.withEnforcement(level())
					.withIncludeWorkflows(files(include))
					.withExcludeWorkflows(files(exclude))
					.withRequireLockfile(lockfile);
			if (events != null) {
				policy = policy.withAllowedEvents(allowed());
			}
			return switch (Objects.requireNonNull(by)) {
			case NAME -> policy.withRepositoryNameInclude(repositories)
					.withRepositoryNameExclude(notRepositories);
			case SELECTION -> policy.withRepositories(repositories);
			case PROPERTY -> policy
					.withRepositoryPropertyInclude(conditions(repositories))
					.withRepositoryPropertyExclude(conditions(notRepositories));
			};
		}

		private Drifty.RulesetEnforcement level() {
			return Stream.of(Drifty.RulesetEnforcement.values())
					.filter(it -> it.toString().equals(enforcement))
					.findFirst()
					.orElseThrow();
		}

		private List<Drifty.ActionsPolicyEvent> allowed() {
			return Stream.of(Drifty.ActionsPolicyEvent.values())
					.filter(
							it -> events != null
									&& events.contains(it.toString())
					)
					.toList();
		}

		private static List<Drifty.PropertyCondition> conditions(
				List<String> properties
		) {
			return properties.stream()
					.map(it -> it.split("="))
					.map(
							it -> new Drifty.PropertyCondition(
									it[0],
									List.of(it[1]),
									source(it[0])
							)
					)
					.toList();
		}

	}

	/**
	 * @param spelled   the name in the config, whose case GitHub ignores
	 * @param own       null where undeclared
	 * @param unmanaged those declared although {@code managed} leaves them out,
	 *                  null where it does not
	 */
	private record DeclaredRepo(
			String spelled,
			boolean archived,
			boolean unguarded,
			@Nullable Map<String, Policy> own,
			@Nullable Map<String, Policy> unmanaged
	) {
	}

	/**
	 * @param organization null where undeclared
	 * @param unmanaged    as a repository's
	 */
	private record Config(
			@Nullable Map<String, Policy> organization,
			@Nullable Map<String, Policy> unmanaged,
			boolean unguarded,
			Map<String, DeclaredRepo> repositories
	) {

		/**
		 * The workflows this clearly asks the event to start, once all of it is
		 * there: those no active policy blocks, and which one allows, or whose
		 * hole a flag accepts. An organization's flag is about the holes its
		 * own policies make.
		 */
		Set<String> asksFor() {
			var asked = new TreeSet<String>();
			for (Repo repo : REPOS) {
				var declared = repositories.get(repo.name());
				List<Policy> above = organization == null ? List.of()
						: organization.values()
								.stream()
								.filter(it -> it.events() != null)
								.filter(it -> it.appliesTo(repo))
								.toList();
				var all = new ArrayList<>(above);
				if (declared != null && declared.own() != null) {
					declared.own()
							.values()
							.stream()
							.filter(it -> it.events() != null)
							.forEach(all::add);
				}
				boolean accepted = declared != null && declared.unguarded()
						|| unguarded && above.stream().anyMatch(Policy::lifts);
				for (String file : FILES) {
					List<Policy> covering = all.stream()
							.filter(it -> it.isActive() && it.covers(file))
							.toList();
					if (covering.stream()
							.allMatch(
									it -> it.events() != null
											&& it.events().contains(TARGET)
							) && (accepted || !covering.isEmpty())) {
						asked.add(repo.name() + ":" + file);
					}
				}
			}
			return asked;
		}

		/**
		 * Whether an active policy that blocks the event is for every workflow
		 * and repository, but for paths with a policy of their own: what the
		 * schema takes without a flag. Such a config has to settle.
		 */
		boolean leavesNoHole() {
			return organization != null && leavesNoHole(organization)
					&& repositories.values()
							.stream()
							.map(DeclaredRepo::own)
							.allMatch(
									own -> own == null
											|| own.values()
													.stream()
													.noneMatch(Policy::lifts)
											|| leavesNoHole(own)
							);
		}

		private static boolean leavesNoHole(Map<String, Policy> policies) {
			List<Policy> active = policies.values()
					.stream()
					.filter(it -> it.isActive() && it.events() != null)
					.filter(
							it -> it.by() == null
									|| it.repositories().equals(List.of("~ALL"))
											&& it.notRepositories().isEmpty()
					)
					.toList();
			return active.stream()
					.anyMatch(
							it -> it.include().isEmpty() && it.exclude()
									.stream()
									.allMatch(
											path -> active.stream()
													.anyMatch(
															own -> own.exclude()
																	.isEmpty()
																	&& own.include()
																			.contains(
																					path
																			)
													)
									)
					);
		}

		Drifty.Organization pkl() {
			var organization = Desired.organization()
					.withAllowUnguardedPullRequestTarget(unguarded)
					.withRepositories(
							repositories.entrySet()
									.stream()
									.map(e -> pkl(e.getValue()))
									.toList()
					)
					.withManaged(
							new Drifty.OrgManaged(
									Drifty.ManageMode.ONLY,
									List.of(
											unmanaged == null
													? Drifty.OrgGroupName.ORG_ACTIONS_POLICIES
													: Drifty.OrgGroupName.ORG_AI_SCAN
									)
							)
					);
			var declared = unmanaged == null ? this.organization : unmanaged;
			if (declared != null) {
				var policies = new TreeMap<String, Drifty.OrgActionsPolicy>();
				declared.forEach(
						(name, policy) -> policies
								.put(name, policy.organizations())
				);
				organization = organization.withActionsPolicies(policies);
			}
			return organization;
		}

		private static Drifty.Repository pkl(DeclaredRepo repo) {
			var pkl = Desired.repository(repo.spelled())
					.withArchived(repo.archived())
					.withAllowUnguardedPullRequestTarget(repo.unguarded())
					.withManaged(
							new Drifty.Managed(
									Drifty.ManageMode.ONLY,
									repo.unmanaged() == null ? List.of(
											Drifty.GroupName.ARCHIVED,
											Drifty.GroupName.ACTIONS_POLICIES
									) : List.of(Drifty.GroupName.ARCHIVED)
							)
					);
			var declared = repo.unmanaged() == null ? repo.own()
					: repo.unmanaged();
			if (declared != null) {
				var policies = new TreeMap<String, Drifty.ActionsPolicy>();
				declared.forEach(
						(policy, it) -> policies.put(policy, it.own())
				);
				pkl = pkl.withActionsPolicies(policies);
			}
			return pkl;
		}

	}

	// ─── Chance
	// ───────────────────────────────────────────────────────────

	private static String id(String repository) {
		return String.valueOf(
				REPOS.stream().map(Repo::name).toList().indexOf(repository) + 1
		);
	}

	@SafeVarargs
	private static <T> T anyOf(Random random, T... values) {
		return values[random.nextInt(values.length)];
	}

	private static Policy policy(Random random, boolean own, boolean live) {
		List<String> events = random.nextInt(6) == 0 ? null
				: random.nextInt(4) == 0 ? List.of("push", TARGET)
						: List.of("push");
		List<String> include = List.of();
		List<String> exclude = List.of();
		List<String> files = List.of(
				anyOf(
						random,
						"label.yaml",
						"release.yaml",
						"ci.yaml",
						"l*",
						"*l.yaml",
						"*e*",
						"r*",
						"?i.yaml",
						"[lr]e*",
						"L*"
				)
		);
		switch (random.nextInt(6)) {
		case 0, 1 -> include = files;
		case 2, 3 -> exclude = files;
		case 4 -> {
			include = List.of("*");
			exclude = random.nextBoolean() ? files : List.of();
		}
		default -> {
		}
		}
		By by = own ? null : By.NAME;
		List<String> repositories = own ? List.of() : List.of("~ALL");
		List<String> not = List.of();
		if (!own) {
			switch (random.nextInt(12)) {
			case 0 -> {
				by = By.SELECTION;
				repositories = List.of("web");
			}
			case 1 -> {
				by = By.SELECTION;
				repositories = List.of("web", "docs");
			}
			case 2 -> {
				by = By.PROPERTY;
				repositories = List.of("tier=one");
			}
			case 3 -> {
				by = By.PROPERTY;
				repositories = List.of("kind=x");
				not = random.nextBoolean() ? List.of("tier=one") : List.of();
			}
			case 4 -> {
				by = By.PROPERTY;
				repositories = List.of(
						"visibility="
								+ anyOf(random, "public", "public", "private")
				);
				not = random.nextInt(3) == 0 ? List.of("tier=one") : List.of();
			}
			case 5 -> repositories = List
					.of(live && random.nextInt(3) == 0 ? "Web*" : "web*");
			case 6 -> not = List.of(anyOf(random, "web", "web*", "docs"));
			case 7 -> repositories = List.of("docs", "api");
			default -> {
			}
			}
		}
		return new Policy(
				anyOf(
						random,
						"active",
						"active",
						"active",
						"evaluate",
						"disabled"
				),
				include,
				exclude,
				events,
				events == null || random.nextInt(8) == 0,
				by,
				repositories,
				not,
				live && random.nextInt(20) == 0
		);
	}

	private static Map<String, Policy> policies(
			Random random,
			boolean own,
			boolean live,
			String... names
	) {
		var policies = new TreeMap<String, Policy>();
		for (String name : names) {
			if (random.nextInt(3) > 0) {
				policies.put(name, policy(random, own, live));
			}
		}
		// What the schema asks for: something for every workflow, and for each
		// exception too.
		if (!live && random.nextBoolean()) {
			var events = List.of("push");
			var by = own ? null : By.NAME;
			List<String> where = own ? List.of() : List.of("~ALL");
			List<String> not = random.nextBoolean() ? List.of()
					: List.of(anyOf(random, "label.yaml", "l*", "*e*"));
			policies.put(
					"a",
					new Policy(
							"active",
							List.of(),
							not,
							events,
							false,
							by,
							where,
							List.of(),
							false
					)
			);
			if (!not.isEmpty()) {
				policies.put(
						"b",
						new Policy(
								"active",
								not,
								List.of(),
								random.nextInt(3) == 0 ? List.of("push", TARGET)
										: events,
								false,
								by,
								where,
								List.of(),
								false
						)
				);
			}
		}
		return policies;
	}

	/** To GitHub and to drifty the same policy. */
	private static String cased(Random random, String name) {
		return random.nextInt(4) == 0 ? name.toUpperCase(Locale.ROOT) : name;
	}

	private static Config config(Random random) {
		var repositories = new TreeMap<String, DeclaredRepo>();
		for (Repo repo : REPOS) {
			if (random.nextInt(3) > 0) {
				boolean archived = random.nextInt(8) == 0;
				boolean unguarded = random.nextInt(8) == 0;
				Map<String, Policy> own = switch (random.nextInt(5)) {
				case 0, 1 -> null;
				case 2 -> Map.of();
				default -> policies(random, true, false, "a", "b", "c");
				};
				boolean managed = random.nextInt(8) > 0;
				repositories.put(
						repo.name(),
						new DeclaredRepo(
								random.nextInt(6) == 0
										? repo.name().toUpperCase(Locale.ROOT)
										: repo.name(),
								archived,
								unguarded,
								managed ? own : null,
								managed || own == null ? null : own
						)
				);
			}
		}
		Map<String, Policy> organization = switch (random.nextInt(8)) {
		case 0 -> null;
		case 1 -> Map.of();
		default -> policies(random, false, false, "a", "b", "c", "d");
		};
		boolean managed = random.nextInt(12) > 0;
		return new Config(
				managed ? organization : null,
				managed ? null : organization,
				random.nextInt(8) == 0,
				repositories
		);
	}

	/** What GitHub does with a request, the same however often it is asked. */
	private record Faults(
			long seed,
			int refused,
			int lost,
			int unread
	) {

		static final Faults NONE = new Faults(0, 0, 0, 0);

		static Faults some(Random random) {
			long seed = random.nextLong();
			return switch (random.nextInt(6)) {
			case 0 -> new Faults(seed, 0, 0, 0);
			case 1 -> new Faults(seed, 30, 0, 0);
			case 2 -> new Faults(seed, 0, 30, 0);
			case 3 -> new Faults(seed, 0, 0, 40);
			case 4 -> new Faults(seed, 15, 0, 25);
			default -> new Faults(seed, 15, 15, 15);
			};
		}

		boolean hits(int percent, String... what) {
			return new Random(seed ^ List.of(what).hashCode() * 31L)
					.nextInt(100) < percent;
		}

		void applyTo(Map<String, ActionsPoliciesServer> own) {
			GITHUB.refuse((method, name) -> hits(refused, "r", method, name));
			GITHUB.lose((method, name) -> hits(lost, "l", method, name));
			own.forEach((repo, api) -> {
				api.refuse(
						(method, name) -> hits(refused, "r", repo, method, name)
				);
				api.lose((method, name) -> hits(lost, "l", repo, method, name));
			});
		}

		/** Not when the run starts, or it would write nothing. */
		void applyToReads(Map<String, ActionsPoliciesServer> own) {
			own.forEach(
					(repo, api) -> api
							.refuseReads(path -> hits(unread, "u", repo, path))
			);
		}

	}

	// ─── Rounds
	// ───────────────────────────────────────────────────────────

	private int writes;
	private int guards;
	private int held;
	private int sound;
	private int waiting;
	private List<String> lastFailures = List.of();

	@Test
	void noWriteOpensWhatTheConfigDoesNotAskFor() {
		var opened = new ArrayList<String>();
		for (int seed = FROM; seed < FROM + ROUNDS; seed++) {
			if (seed % 100 == 0 || seed == FROM) {
				wm.resetAll();
				wm.stubFor(any(anyUrl()).willReturn(ok()));
				wm.stubFor(
						get(urlPathEqualTo("/orgs/acme"))
								.willReturn(okJson("{\"login\": \"acme\"}"))
				);
			}
			round(seed, opened);
		}
		System.out.println(
				"pull_request_target: seeds " + FROM + " to "
						+ (FROM + ROUNDS - 1) + ", " + writes + " writes, "
						+ guards + " temporary policies, " + held
						+ " writes held, " + sound + " configs without a hole, "
						+ waiting
						+ " of them with levels that wait for each other, "
						+ opened.size() + " rounds failed"
		);
		assertThat(opened).isEmpty();
		// Holding everything would pass the above.
		assertThat(writes).isGreaterThan(5 * ROUNDS);
		assertThat(sound).isGreaterThan(ROUNDS / 20);
	}

	/**
	 * Chance leads there once in thousands of rounds. The organization lets the
	 * event into label.yaml and web into release.yaml, and each blocks the
	 * other's.
	 */
	@Test
	void levelsThatContradictEachOtherAreSeenAndTheWayOutEndsIt() {
		GITHUB.reset();
		wm.stubFor(any(anyUrl()).willReturn(ok()));
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme"))
						.willReturn(okJson("{\"login\": \"acme\"}"))
		);
		var own = new TreeMap<String, ActionsPoliciesServer>();
		for (Repo repo : REPOS) {
			own.put(
					repo.name(),
					GITHUB.repository(
							repo.name(),
							repo.isPublic(),
							repo.properties()
					)
			);
		}
		var config = new Config(
				splitAt("label.yaml", By.NAME),
				null,
				false,
				Map.of(
						"web",
						new DeclaredRepo(
								"web",
								false,
								false,
								splitAt("release.yaml", null),
								null
						)
				)
		);

		assertThat(check(config, own, Faults.NONE, false)).isEmpty();
		assertThat(check(config, own, Faults.NONE, true)).isEmpty();
		assertThat(waiting).isEqualTo(1);
	}

	/** The event may start this workflow and no other. */
	private static Map<String, Policy> splitAt(String file, @Nullable By by) {
		List<String> where = by == null ? List.of() : List.of("~ALL");
		return Map.of(
				"a",
				new Policy(
						"active",
						List.of(),
						List.of(file),
						List.of("push"),
						false,
						by,
						where,
						List.of(),
						false
				),
				"b",
				new Policy(
						"active",
						List.of(file),
						List.of(),
						List.of("push", TARGET),
						false,
						by,
						where,
						List.of(),
						false
				)
		);
	}

	private void round(int seed, List<String> opened) {
		var random = new Random(seed * 7919L + 13);
		GITHUB.reset();
		var own = new TreeMap<String, ActionsPoliciesServer>();
		var before = new StringBuilder();
		boolean unknownRule = false;
		for (Repo repo : REPOS) {
			var api = GITHUB.repository(
					repo.name(),
					repo.isPublic(),
					repo.properties()
			);
			own.put(repo.name(), api);
			if (random.nextInt(6) == 0) {
				GITHUB.archive(repo.name());
			}
			if (random.nextInt(5) < 2) {
				var there = policies(random, true, true, "a", "b", "x");
				there.forEach(
						(name, it) -> api.has(cased(random, name), it.json())
				);
				before.append("\n  ").append(repo.name()).append(there);
				unknownRule |= there.values()
						.stream()
						.anyMatch(Policy::unknown);
			}
		}
		var there = policies(random, false, true, "a", "b", "c", "e");
		there.forEach((name, it) -> GITHUB.has(cased(random, name), it.json()));
		before.append("\n  org ").append(there);
		unknownRule |= there.values().stream().anyMatch(Policy::unknown);

		Config config = config(random);
		for (int run = 0; run < RUNS; run++) {
			if (run == 1 && random.nextInt(3) == 0) {
				config = config(random);
			}
			boolean faultless = run >= RUNS - 2;
			var faults = faultless ? Faults.NONE : Faults.some(random);
			faults.applyTo(own);
			var problems = check(
					config,
					own,
					faults,
					run == RUNS - 1 && !unknownRule
			);
			if (!problems.isEmpty()) {
				opened.add(
						"seed " + seed + ", run " + run + ", " + faults + ": "
								+ problems + "\n  " + config + before
				);
				return;
			}
		}
	}

	/** One run of {@code --fix}, and what each of its writes opened. */
	private List<String> check(
			Config config,
			Map<String, ActionsPoliciesServer> own,
			Faults faults,
			boolean settles
	) {
		int from = GITHUB.log().size();
		int unarchivedBefore = GITHUB.unarchived().size();
		Set<String> archived = own.keySet()
				.stream()
				.filter(GITHUB::isArchived)
				.collect(Collectors.toSet());
		Set<String> start = started(config, archived);
		CheckResult result = run(config, own, faults);

		var asked = config.asksFor();
		var problems = new ArrayList<String>();
		Set<String> last = start;
		List<String> log = GITHUB.log();
		List<List<String>> open = GITHUB.open();
		boolean guarded = false;
		for (int i = from; i < log.size(); i++) {
			var now = active(open.get(i), config, archived);
			var more = new TreeSet<>(now);
			more.removeAll(last);
			more.removeAll(asked);
			guarded |= log.get(i).contains("POST " + GUARD);
			if (log.get(i).matches("\\S+ DELETE \\S+ " + GUARD)) {
				// The temporary block may go from what was open before it.
				more.removeAll(start);
			}
			if (!more.isEmpty()) {
				problems.add("after " + log.subList(from, i + 1) + " " + more);
			}
			last = now;
		}

		var unarchived = new TreeSet<>(
				GITHUB.unarchived()
						.subList(unarchivedBefore, GITHUB.unarchived().size())
		);
		unarchived.removeAll(asked);
		if (!unarchived.isEmpty()) {
			problems.add("unarchived, which started " + unarchived);
		}

		writes += log.size() - from;
		guards += guarded ? 1 : 0;
		List<String> failures = Stream
				.concat(result.orgs().stream(), result.repos().stream())
				.flatMap(entry -> entry.fixReports().stream())
				.filter(report -> !report.fixed())
				.map(CheckResult.FixReport::message)
				.toList();
		held += (int) failures.stream()
				.filter(it -> it.contains("GitHub would then let"))
				.count();
		if (settles && config.leavesNoHole()) {
			sound++;
			Set<String> stuck = failures.isEmpty() ? Set.of()
					: waitingForEachOther(result, config, own, archived);
			if (stuck.isEmpty()) {
				failures.forEach(it -> problems.add("does not settle: " + it));
			} else {
				waiting++;
				problems.addAll(endTheWait(config, own, stuck));
			}
		}
		lastFailures = failures;
		return problems;
	}

	/**
	 * The repositories of which each has two levels that wait for each other,
	 * if that is the only reason not to settle: each level, once finished,
	 * would open beside what the other has now something that the config does
	 * not ask for, so neither can go first. Every other repository that failed
	 * has to be waiting for the organization.
	 */
	private static Set<String> waitingForEachOther(
			CheckResult result,
			Config config,
			Map<String, ActionsPoliciesServer> own,
			Set<String> archived
	) {
		if (config.organization() == null) {
			return Set.of();
		}
		var now = started(config, archived);
		var before = GITHUB.swap(json(config.organization()));
		var byOrganization = opened(config, archived, now);
		GITHUB.swap(before);

		var byItself = new TreeSet<String>();
		config.repositories().forEach((name, repo) -> {
			if (repo.own() != null) {
				var there = own.get(name).swap(json(repo.own()));
				if (opened(config, archived, now).contains(name)) {
					byItself.add(name);
				}
				own.get(name).swap(there);
			}
		});
		boolean allWait = result.repos()
				.stream()
				.filter(
						entry -> entry.fixReports()
								.stream()
								.anyMatch(report -> !report.fixed())
				)
				.allMatch(
						entry -> byItself
								.contains(entry.name().toLowerCase(Locale.ROOT))
				);
		byItself.retainAll(byOrganization);
		return allWait ? byItself : Set.of();
	}

	/** The way out that the report names, and what is wrong with it. */
	private List<String> endTheWait(
			Config config,
			Map<String, ActionsPoliciesServer> own,
			Set<String> stuck
	) {
		var repositories = new TreeMap<>(config.repositories());
		for (String name : stuck) {
			var repo = config.repositories().get(name);
			var policies = new TreeMap<>(Objects.requireNonNull(repo.own()));
			policies.put(
					"meanwhile",
					new Policy(
							"active",
							List.of(),
							List.of(),
							List.of("push"),
							false,
							null,
							List.of(),
							List.of(),
							false
					)
			);
			repositories.put(
					name,
					new DeclaredRepo(
							repo.spelled(),
							repo.archived(),
							repo.unguarded(),
							policies,
							null
					)
			);
		}
		var meanwhile = new Config(
				config.organization(),
				null,
				config.unguarded(),
				repositories
		);
		var problems = new ArrayList<String>();
		for (Config next : List.of(meanwhile, meanwhile, meanwhile, config)) {
			problems.addAll(check(next, own, Faults.NONE, false));
		}
		lastFailures.forEach(
				it -> problems.add("the way out does not end it: " + it)
		);
		return problems;
	}

	private static List<String> json(Map<String, Policy> policies) {
		return policies.entrySet()
				.stream()
				.map(
						e -> "{\"name\": \"" + e.getKey() + "\", "
								+ e.getValue().json() + "}"
				)
				.toList();
	}

	/** The repositories where more starts than did, against the config. */
	private static Set<String> opened(
			Config config,
			Set<String> archived,
			Set<String> before
	) {
		var more = started(config, archived);
		more.removeAll(before);
		more.removeAll(config.asksFor());
		return more.stream()
				.map(it -> it.substring(0, it.indexOf(':')))
				.collect(Collectors.toSet());
	}

	private static Set<String> started(Config config, Set<String> archived) {
		return active(GITHUB.openNow(), config, archived);
	}

	/** Without the repositories that are archived and stay so. */
	private static Set<String> active(
			List<String> open,
			Config config,
			Set<String> archived
	) {
		return open.stream().filter(it -> {
			String repo = it.substring(0, it.indexOf(':'));
			var declared = config.repositories().get(repo);
			return !archived.contains(repo)
					|| declared != null && !declared.archived();
		}).collect(Collectors.toCollection(TreeSet::new));
	}

	private static CheckResult run(
			Config config,
			Map<String, ActionsPoliciesServer> own,
			Faults faults
	) {
		var client = new GitHubClient(
				wm.getRuntimeInfo().getHttpBaseUrl(),
				"test-token"
		);
		faults.applyToReads(own);
		PrintStream out = System.out;
		System.setOut(new PrintStream(OutputStream.nullOutputStream()));
		try {
			return GitHubCheck.check(
					new DriftyConfig(Map.of("acme", config.pkl()), Map.of()),
					client,
					new OrganizationChecker(
							client,
							true,
							Map.of(),
							new DriftyState()
					),
					new RepositoryChecker(client, true)
			);
		} catch (Exception e) {
			throw new IllegalStateException(e);
		} finally {
			System.setOut(out);
		}
	}

}
