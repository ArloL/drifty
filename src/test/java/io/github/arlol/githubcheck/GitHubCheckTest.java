package io.github.arlol.githubcheck;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Covers the argument-, secret- and flag-handling helpers behind
 * {@link GitHubCheck#main(String[])}. {@code main} itself calls
 * {@link System#exit}, so it is exercised end to end by
 * {@code NativeExecutableIT} against the built binary instead.
 */
class GitHubCheckTest {

	// ─── optionValue
	// ────────────────────────────────────────────────────────────

	@Test
	void optionValue_returnsFollowingArgument() {
		assertThat(
				GitHubCheck.optionValue(
						List.of("--config", "custom.pkl", "--fix"),
						"--config"
				)
		).isEqualTo("custom.pkl");
	}

	@Test
	void optionValue_absentOption() {
		assertThat(GitHubCheck.optionValue(List.of("--fix"), "--config"))
				.isNull();
	}

	@Test
	void optionValue_optionIsLastArgument() {
		assertThat(
				GitHubCheck
						.optionValue(List.of("--fix", "--config"), "--config")
		).isNull();
	}

	// ─── exportLogins
	// ──────────────────────────────────────────────────────

	@Test
	void exportLogins_takesEveryArgumentUntilTheNextOption() {
		assertThat(
				GitHubCheck.exportLogins(
						List.of("--export", "acme", "arlol", "--out", "x.pkl")
				)
		).containsExactly("acme", "arlol");
	}

	@Test
	void exportLogins_emptyWhenExportIsAbsent() {
		assertThat(GitHubCheck.exportLogins(List.of("--fix"))).isEmpty();
	}

	@Test
	void exportLogins_emptyWhenExportNamesNoLogin() {
		assertThat(
				GitHubCheck.exportLogins(List.of("--export", "--out", "x.pkl"))
		).isEmpty();
	}

	// ─── parseGithubSecrets
	// ─────────────────────────────────────────────────────

	@Test
	void parseGithubSecrets_readsJsonObject() throws Exception {
		Map<String, String> secrets = GitHubCheck.parseGithubSecrets("""
				{"repo-TOKEN": "s3cret", "repo-prod-DEPLOY_KEY": "other"}
				""");

		assertThat(secrets).containsExactlyInAnyOrderEntriesOf(
				Map.of("repo-TOKEN", "s3cret", "repo-prod-DEPLOY_KEY", "other")
		);
	}

	@Test
	void parseGithubSecrets_nullOrBlankIsEmpty() throws Exception {
		assertThat(GitHubCheck.parseGithubSecrets(null)).isEmpty();
		assertThat(GitHubCheck.parseGithubSecrets("   ")).isEmpty();
	}

	// ─── collectMissingSecrets
	// ──────────────────────────────────────────────────

	private static DriftyConfig config(Drifty.Organization organization) {
		return new DriftyConfig(Map.of("my-org", organization), Map.of());
	}

	private static DriftyConfig config(Drifty.Repository... repositories) {
		return config(
				Desired.organization().withRepositories(List.of(repositories))
		);
	}

	private static Drifty.Repository repositoryWithSecrets() {
		return Desired.repository("repo")
				.withActionsSecrets(List.of("TOKEN"))
				.withEnvironments(
						Map.of(
								"prod",
								Desired.environment()
										.withSecrets(List.of("DEPLOY_KEY"))
						)
				);
	}

	@Test
	void collectMissingSecrets_noneMissing() {
		assertThat(
				GitHubCheck.collectMissingSecrets(
						config(repositoryWithSecrets()),
						Map.of("repo-TOKEN", "a", "repo-prod-DEPLOY_KEY", "b")
				)
		).isEmpty();
	}

	@Test
	void collectMissingSecrets_reportsActionAndEnvironmentSecrets() {
		assertThat(
				GitHubCheck.collectMissingSecrets(
						config(repositoryWithSecrets()),
						Map.of()
				)
		).containsExactlyInAnyOrder("repo-TOKEN", "repo-prod-DEPLOY_KEY");
	}

	/**
	 * A repository the config wants archived is compared on {@code archived}
	 * alone, so none of its declared secrets is ever pushed. Counting them
	 * aborted {@code --fix} over work it was never going to do.
	 */
	@Test
	void collectMissingSecrets_skipsARepositoryTheConfigWantsArchived() {
		assertThat(
				GitHubCheck.collectMissingSecrets(
						config(repositoryWithSecrets().withArchived(true)),
						Map.of()
				)
		).isEmpty();
	}

	/**
	 * One name in all three stores of one repository, in an environment called
	 * after the Dependabot prefix: three different values, so three keys. No
	 * repository name holds a slash, so nothing that starts with one can read
	 * like {@code dependabot/}.
	 */
	@Test
	void collectMissingSecrets_keepsDependabotKeysApartFromEveryOther() {
		var repository = Desired.repository("repo")
				.withActionsSecrets(List.of("TOKEN"))
				.withDependabotSecrets(List.of("TOKEN"))
				.withEnvironments(
						Map.of(
								"dependabot",
								Desired.environment()
										.withSecrets(List.of("TOKEN")),
								"dependabot/repo",
								Desired.environment()
										.withSecrets(List.of("TOKEN"))
						)
				);

		assertThat(
				GitHubCheck.collectMissingSecrets(config(repository), Map.of())
		).containsExactlyInAnyOrder(
				"repo-TOKEN",
				"dependabot/repo-TOKEN",
				"repo-dependabot-TOKEN",
				"repo-dependabot/repo-TOKEN"
		).doesNotHaveDuplicates();
	}

	@Test
	void collectMissingSecrets_skipsUnmanagedAndArchivedDependabotSecrets() {
		var repository = Desired.repository("repo")
				.withDependabotSecrets(List.of("TOKEN"));
		var unmanaged = repository.withManaged(
				new Drifty.Managed(
						Drifty.ManageMode.ALL_EXCEPT,
						List.of(Drifty.GroupName.DEPENDABOT_SECRETS)
				)
		);

		assertThat(
				GitHubCheck.collectMissingSecrets(config(repository), Map.of())
		).containsExactly("dependabot/repo-TOKEN");
		assertThat(
				GitHubCheck.collectMissingSecrets(config(unmanaged), Map.of())
		).isEmpty();
		assertThat(
				GitHubCheck.collectMissingSecrets(
						config(repository.withArchived(true)),
						Map.of()
				)
		).isEmpty();
	}

	@Test
	void collectMissingSecrets_countsCodespacesAndAgentsSecretsOnlyWhereManaged() {
		var repository = Desired.repository("repo")
				.withCodespacesSecrets(List.of("TOKEN"))
				.withAgentsSecrets(List.of("TOKEN"));

		assertThat(
				GitHubCheck.collectMissingSecrets(config(repository), Map.of())
		).containsExactly("codespaces/repo-TOKEN", "agents/repo-TOKEN");
		assertThat(
				GitHubCheck.collectMissingSecrets(
						config(repository.withArchived(true)),
						Map.of()
				)
		).isEmpty();
		assertThat(
				GitHubCheck.collectMissingSecrets(
						config(
								repository.withManaged(
										new Drifty.Managed(
												Drifty.ManageMode.ALL_EXCEPT,
												List.of(
														Drifty.GroupName.CODESPACES_SECRETS,
														Drifty.GroupName.AGENTS_SECRETS
												)
										)
								)
						),
						Map.of()
				)
		).isEmpty();
	}

	@Test
	void collectMissingSecrets_reportsOrganizationSecretsUnderTheOrgPrefix() {
		var config = config(
				Desired.organization()
						.withActionsSecrets(Map.of("PAT", Desired.orgSecret()))
		);

		assertThat(GitHubCheck.collectMissingSecrets(config, Map.of()))
				.containsExactly("org-my-org-PAT");
		assertThat(
				GitHubCheck.collectMissingSecrets(
						config,
						Map.of("org-my-org-PAT", "a")
				)
		).isEmpty();
	}

	@Test
	void collectMissingSecrets_wantsThePasswordsOfPrivateRegistries() {
		var registry = Desired.privateRegistry(
				Drifty.PrivateRegistryType.NPM_REGISTRY,
				"https://npm.example.com"
		);
		var organization = Desired.organization()
				.withPrivateRegistries(
						Map.of(
								"npm",
								registry,
								"cloud",
								registry.withAuthType(
										Drifty.PrivateRegistryAuthType.ANONYMOUS
								)
						)
				);

		assertThat(
				GitHubCheck
						.collectMissingSecrets(config(organization), Map.of())
		).containsExactly("registries/org-my-org-npm");
		assertThat(
				GitHubCheck.collectMissingSecrets(
						config(
								organization.withManaged(
										new Drifty.OrgManaged(
												Drifty.ManageMode.ALL_EXCEPT,
												List.of(
														Drifty.OrgGroupName.ORG_PRIVATE_REGISTRIES
												)
										)
								)
						),
						Map.of()
				)
		).isEmpty();
	}

	@Test
	void collectMissingSecrets_countsAnOrganizationsOtherSecretsOnlyWhereDeclared() {
		var secrets = Map.of("TOKEN", Desired.orgSecret());
		var organization = Desired.organization()
				.withDependabotSecrets(secrets)
				.withCodespacesSecrets(secrets)
				.withAgentsSecrets(secrets);

		assertThat(
				GitHubCheck.collectMissingSecrets(
						config(organization),
						Map.of("org-my-org-TOKEN", "for Actions")
				)
		).containsExactly(
				"dependabot/org-my-org-TOKEN",
				"codespaces/org-my-org-TOKEN",
				"agents/org-my-org-TOKEN"
		);
		assertThat(
				GitHubCheck.collectMissingSecrets(
						config(
								organization.withManaged(
										new Drifty.OrgManaged(
												Drifty.ManageMode.ALL_EXCEPT,
												List.of(
														Drifty.OrgGroupName.ORG_DEPENDABOT_SECRETS,
														Drifty.OrgGroupName.ORG_CODESPACES_SECRETS,
														Drifty.OrgGroupName.ORG_AGENTS_SECRETS
												)
										)
								)
						),
						Map.of()
				)
		).isEmpty();
	}

	@Test
	void collectMissingSecrets_countsWebhookSecretsOnlyWhereDeclared() {
		var repository = Desired.repository("repo")
				.withWebhooks(
						Map.of(
								"ci",
								Desired.webhook("https://ci.example.com")
										.withSecret(true),
								"open",
								Desired.webhook("https://open.example.com")
						)
				);
		var config = config(
				Desired.organization()
						.withRepositories(List.of(repository))
						.withWebhooks(
								Map.of(
										"audit",
										Desired.webhook(
												"https://audit.example.com"
										).withSecret(true)
								)
						)
		);

		assertThat(GitHubCheck.collectMissingSecrets(config, Map.of()))
				.containsExactlyInAnyOrder(
						"repo-webhook-ci",
						"org-my-org-webhook-audit"
				);

		var unmanaged = config(
				Desired.organization()
						.withRepositories(
								List.of(
										repository.withManaged(
												new Drifty.Managed(
														Drifty.ManageMode.ALL_EXCEPT,
														List.of(
																Drifty.GroupName.WEBHOOKS
														)
												)
										)
								)
						)
						.withWebhooks(
								Map.of(
										"audit",
										Desired.webhook(
												"https://audit.example.com"
										).withSecret(true)
								)
						)
						.withManaged(
								new Drifty.OrgManaged(
										Drifty.ManageMode.ALL_EXCEPT,
										List.of(
												Drifty.OrgGroupName.ORG_WEBHOOKS
										)
								)
						)
		);
		assertThat(GitHubCheck.collectMissingSecrets(unmanaged, Map.of()))
				.isEmpty();
	}

	@Test
	void collectMissingSecrets_skipsGroupsTheRepositoryLeavesUnmanaged() {
		var repository = repositoryWithSecrets().withManaged(
				new Drifty.Managed(
						Drifty.ManageMode.ALL_EXCEPT,
						List.of(
								Drifty.GroupName.ACTION_SECRETS,
								Drifty.GroupName.ENVIRONMENT_SECRETS
						)
				)
		);

		assertThat(
				GitHubCheck.collectMissingSecrets(config(repository), Map.of())
		).isEmpty();
	}

	@Test
	void collectMissingSecrets_skipsOneSecretGroupWithoutSkippingTheOther() {
		var withoutActionSecrets = repositoryWithSecrets().withManaged(
				new Drifty.Managed(
						Drifty.ManageMode.ALL_EXCEPT,
						List.of(Drifty.GroupName.ACTION_SECRETS)
				)
		);
		var withoutEnvironmentSecrets = repositoryWithSecrets().withManaged(
				new Drifty.Managed(
						Drifty.ManageMode.ALL_EXCEPT,
						List.of(Drifty.GroupName.ENVIRONMENT_SECRETS)
				)
		);

		assertThat(
				GitHubCheck.collectMissingSecrets(
						config(withoutActionSecrets),
						Map.of()
				)
		).containsExactly("repo-prod-DEPLOY_KEY");
		assertThat(
				GitHubCheck.collectMissingSecrets(
						config(withoutEnvironmentSecrets),
						Map.of()
				)
		).containsExactly("repo-TOKEN");
	}

	@Test
	void collectMissingSecrets_skipsGroupsTheOrganizationLeavesUnmanaged() {
		var config = config(
				Desired.organization()
						.withActionsSecrets(Map.of("PAT", Desired.orgSecret()))
						.withManaged(
								new Drifty.OrgManaged(
										Drifty.ManageMode.ALL_EXCEPT,
										List.of(
												Drifty.OrgGroupName.ORG_ACTION_SECRETS
										)
								)
						)
		);

		assertThat(GitHubCheck.collectMissingSecrets(config, Map.of()))
				.isEmpty();
	}

	@Test
	void reportMissingSecrets_signalsWhetherAnythingIsMissing() {
		var config = config(
				Desired.repository("repo").withActionsSecrets(List.of("TOKEN"))
		);

		assertThat(GitHubCheck.reportMissingSecrets(config, Map.of())).isTrue();
		assertThat(
				GitHubCheck
						.reportMissingSecrets(config, Map.of("repo-TOKEN", "a"))
		).isFalse();
	}

	/** {@code repo} in three accounts, one of which wants it archived. */
	private static DriftyConfig sharedName() {
		var repository = repositoryWithSecrets()
				.withDependabotSecrets(List.of("TOKEN"))
				.withWebhooks(
						Map.of(
								"ci",
								Desired.webhook("https://ci.example.com")
										.withSecret(true)
						)
				);
		var single = Desired.repository("single")
				.withActionsSecrets(List.of("TOKEN"));
		return new DriftyConfig(
				Map.of(
						"acme",
						Desired.organization()
								.withRepositories(List.of(repository, single))
				),
				Map.of(
						"dependabot",
						new Drifty.User(List.of(repository)),
						"attic",
						new Drifty.User(List.of(repository.withArchived(true)))
				)
		);
	}

	/**
	 * An account may be called {@code dependabot}, and its Actions key must
	 * still not be the short Dependabot key.
	 */
	@Test
	void collectMissingSecrets_namesTheAccountWhereTheNameIsShared() {
		var shortKeys = Map.of(
				"repo-TOKEN",
				"a",
				"repo-prod-DEPLOY_KEY",
				"b",
				"repo-webhook-ci",
				"c",
				"dependabot/repo-TOKEN",
				"d",
				"single-TOKEN",
				"e"
		);

		assertThat(GitHubCheck.collectMissingSecrets(sharedName(), shortKeys))
				.containsExactlyInAnyOrder(
						"@acme/repo/TOKEN",
						"@acme/repo/prod-DEPLOY_KEY",
						"webhook/@acme/repo/ci",
						"dependabot/@acme/repo/TOKEN",
						"@dependabot/repo/TOKEN",
						"@dependabot/repo/prod-DEPLOY_KEY",
						"webhook/@dependabot/repo/ci",
						"dependabot/@dependabot/repo/TOKEN"
				);
	}

	@Test
	void reportMissingSecrets_saysWhyTheShortKeyIsNotEnough() {
		var err = new ByteArrayOutputStream();
		PrintStream original = System.err;
		System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
		try {
			GitHubCheck.reportMissingSecrets(sharedName(), Map.of());
		} finally {
			System.setErr(original);
		}

		assertThat(err.toString(StandardCharsets.UTF_8).lines())
				.contains("  @acme/repo/TOKEN", "  single-TOKEN")
				.anySatisfy(
						line -> assertThat(line).contains(
								"have a repository called repo. Write the keys"
						)
				);
	}

	@Test
	void collectMissingSecrets_takesTheFullKeyForAnyRepository() {
		assertThat(
				GitHubCheck.collectMissingSecrets(
						config(repositoryWithSecrets()),
						Map.of(
								"@my-org/repo/TOKEN",
								"a",
								"repo-prod-DEPLOY_KEY",
								"b"
						)
				)
		).isEmpty();
	}

	/** Listed twice in one account, a name still means one repository. */
	@Test
	void collectMissingSecrets_keepsTheShortKeyWithinOneAccount() {
		assertThat(
				GitHubCheck.collectMissingSecrets(
						config(
								repositoryWithSecrets(),
								Desired.repository("repo")
						),
						Map.of()
				)
		).containsExactlyInAnyOrder("repo-TOKEN", "repo-prod-DEPLOY_KEY");
	}

	// ─── flags
	// ──────────────────────────────────────────────────────────────

	/**
	 * {@code --version} used to have to be the single argument given, so
	 * {@code drifty --version --fix} swept the account instead of printing a
	 * version. An argument drifty does not recognise is now refused before this
	 * runs, so "somewhere in the arguments" is enough.
	 */
	@Test
	void handledVersion_whereverTheVersionFlagAppears() {
		assertThat(GitHubCheck.handledVersion(List.of("--version"))).isTrue();
		assertThat(
				GitHubCheck
						.handledVersion(List.of("--fix", "--config", "x.pkl"))
		).isFalse();
		assertThat(GitHubCheck.handledVersion(List.of("--fix", "--version")))
				.isTrue();
		assertThat(GitHubCheck.handledVersion(List.of())).isFalse();
	}

	// ─── unknownArguments
	// ──────────────────────────────────

	@Test
	void unknownArguments_acceptsNothingAndEveryKnownFlag() {
		assertThat(GitHubCheck.unknownArguments(List.of())).isEmpty();
		assertThat(
				GitHubCheck.unknownArguments(
						List.of(
								"--fix",
								"--config",
								"drifty.pkl",
								"--state",
								"state.json",
								"--self-test",
								"--version",
								"--help",
								"-h"
						)
				)
		).isEmpty();
		assertThat(
				GitHubCheck.unknownArguments(
						List.of(
								"--export",
								"acme",
								"arlol",
								"--out",
								"x.pkl",
								"--schema",
								"file:///schema.pkl"
						)
				)
		).isEmpty();
	}

	/**
	 * The three invocations issue #140 lists, each of which silently ran a
	 * plain check instead of what was typed.
	 */
	@Test
	void unknownArguments_reportsATypedFlagAndTheValueItSwallowed() {
		assertThat(GitHubCheck.unknownArguments(List.of("--fixx")))
				.containsExactly("--fixx");
		assertThat(
				GitHubCheck.unknownArguments(List.of("--confg", "other.pkl"))
		).containsExactly("--confg", "other.pkl");
		assertThat(GitHubCheck.unknownArguments(List.of("--exports", "ArloL")))
				.containsExactly("--exports", "ArloL");
	}

	@Test
	void unknownArguments_reportsABarePositional() {
		assertThat(GitHubCheck.unknownArguments(List.of("acme")))
				.containsExactly("acme");
	}

	/**
	 * An option takes whatever follows it, the way
	 * {@link GitHubCheck#optionValue(List, String)} reads it — so
	 * {@code --config --fix} configures a file called {@code --fix} rather than
	 * reporting an unknown argument, and drifty then fails on the file it
	 * cannot find. Splitting the two apart here would report a value the rest
	 * of the run still uses.
	 */
	@Test
	void unknownArguments_letsAnOptionSwallowTheFlagAfterIt() {
		assertThat(GitHubCheck.unknownArguments(List.of("--config", "--fix")))
				.isEmpty();
		assertThat(GitHubCheck.unknownArguments(List.of("--config"))).isEmpty();
	}

	// ─── handledHelp / reportUnknownArguments
	// ─────────────────────────────

	/**
	 * The precedence {@code main} runs on, and the only place it is checked:
	 * {@code main} itself ends in {@link System#exit}. {@code --help} describes
	 * every other argument, so it wins over refusing them; an unrecognised
	 * argument refuses the invocation rather than being dropped from a
	 * {@code --version} that would otherwise print.
	 */
	@Test
	void answerFromArgumentsAlone_ordersHelpBeforeRefusalBeforeVersion() {
		var answered = new ArrayList<OptionalInt>();
		captureOut(
				() -> captureErr(
						() -> answered.addAll(
								List.of(
										GitHubCheck.answerFromArgumentsAlone(
												List.of("--help", "--fixx")
										),
										GitHubCheck.answerFromArgumentsAlone(
												List.of("--fixx", "--version")
										),
										GitHubCheck.answerFromArgumentsAlone(
												List.of("--version")
										),
										GitHubCheck.answerFromArgumentsAlone(
												List.of("--fix")
										)
								)
						)
				)
		);

		assertThat(answered).containsExactly(
				OptionalInt.of(0),
				OptionalInt.of(1),
				OptionalInt.of(0),
				OptionalInt.empty()
		);
	}

	@Test
	void handledHelp_printsTheUsageForEitherSpelling() {
		assertThat(captureOut(() -> GitHubCheck.handledHelp(List.of("--help"))))
				.contains("Usage:", "--fix");
		assertThat(captureOut(() -> GitHubCheck.handledHelp(List.of("-h"))))
				.contains("Usage:");
	}

	@Test
	void handledHelp_leavesEveryOtherInvocationAlone() {
		assertThat(captureOut(() -> GitHubCheck.handledHelp(List.of("--fix"))))
				.isEmpty();
	}

	@Test
	void reportUnknownArguments_namesThemAndPointsAtHelp() {
		var refused = new AtomicBoolean();
		String err = captureErr(
				() -> refused.set(
						GitHubCheck.reportUnknownArguments(
								List.of("--confg", "other.pkl")
						)
				)
		);

		assertThat(refused).isTrue();
		assertThat(err).contains(
				"ERROR: unrecognised arguments: --confg other.pkl",
				"drifty --help"
		);
	}

	@Test
	void reportUnknownArguments_saysNothingWhenEveryArgumentIsKnown() {
		var refused = new AtomicBoolean();
		String err = captureErr(
				() -> refused.set(
						GitHubCheck.reportUnknownArguments(
								List.of("--fix", "--config", "drifty.pkl")
						)
				)
		);

		assertThat(refused).isFalse();
		assertThat(err).isEmpty();
	}

	private static String captureOut(Runnable body) {
		PrintStream original = System.out;
		var captured = new ByteArrayOutputStream();
		try (var out = new PrintStream(
				captured,
				true,
				StandardCharsets.UTF_8
		)) {
			System.setOut(out);
			body.run();
		} finally {
			System.setOut(original);
		}
		return captured.toString(StandardCharsets.UTF_8);
	}

	private static String captureErr(Runnable body) {
		PrintStream original = System.err;
		var captured = new ByteArrayOutputStream();
		try (var err = new PrintStream(
				captured,
				true,
				StandardCharsets.UTF_8
		)) {
			System.setErr(err);
			body.run();
		} finally {
			System.setErr(original);
		}
		return captured.toString(StandardCharsets.UTF_8);
	}

	// ─── usage
	// ───────────────────────────────────────

	/**
	 * The help text is the only place a user learns which arguments exist, and
	 * the accept-list is the only place drifty does. A flag added to one and
	 * not the other is either undocumented or rejected, so they are checked
	 * against each other rather than by eye.
	 */
	/**
	 * Drifty asks for the whole of GitHub's documented hundred, because a token
	 * given to it is normally its alone. Leaving a margin costs about twelve
	 * per cent of a check, so it is asked for rather than assumed.
	 */
	@Test
	void maxConcurrentRequests_defaultsToGitHubsLimitAndIsSettable() {
		assertThat(GitHubCheck.maxConcurrentRequests(List.of())).isEqualTo(100);
		assertThat(
				GitHubCheck.maxConcurrentRequests(
						List.of("--max-concurrent-requests", "60")
				)
		).isEqualTo(60);
	}

	@Test
	void maxConcurrentRequests_refusesAValueGitHubWouldNotAccept() {
		assertThatThrownBy(
				() -> GitHubCheck.maxConcurrentRequests(
						List.of("--max-concurrent-requests", "101")
				)
		).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("100");
		assertThatThrownBy(
				() -> GitHubCheck.maxConcurrentRequests(
						List.of("--max-concurrent-requests", "0")
				)
		).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void usage_namesEveryArgumentDriftyAccepts() {
		var known = new ArrayList<String>();
		known.addAll(GitHubCheck.BOOLEAN_FLAGS);
		known.addAll(GitHubCheck.VALUE_OPTIONS);
		known.add(GitHubCheck.EXPORT);

		assertThat(GitHubCheck.usage()).contains(known);
	}

	/**
	 * The file is no longer only secret baselines, and it is about to go from
	 * nothing to roughly a megabyte on a run that records no secret. A user
	 * reading --help should find out from there.
	 */
	@Test
	void usage_saysTheStateFileHoldsTheResponseCache() {
		assertThat(GitHubCheck.usage()).contains("cache");
	}

	/**
	 * The same libsodium round trip the native binary runs; here it guards the
	 * exit code the JVM build produces.
	 */
	@Test
	void selfTest_succeedsOnTheJvm() {
		assertThat(GitHubCheck.selfTest(null)).isZero();
	}

	/**
	 * The config half of the self-test: it has to fail on a config it cannot
	 * evaluate, and on one that evaluates to nothing — what a mapper handing
	 * back empty maps instead of throwing would look like. An account of either
	 * kind is enough to pass, so a config declaring only users counts.
	 */
	@Test
	void selfTest_loadsTheConfigItIsGiven(@TempDir Path dir)
			throws IOException {
		String schema = Path.of("config/drifty.pkl")
				.toAbsolutePath()
				.toUri()
				.toString();
		Path empty = dir.resolve("empty.pkl");
		Files.writeString(empty, "amends \"%s\"%n".formatted(schema));
		Path usersOnly = dir.resolve("users-only.pkl");
		Files.writeString(usersOnly, """
				amends "%s"

				users {
				  ["ArloL"] { repositories { new { name = "drifty" } } }
				}
				""".formatted(schema));

		assertThat(GitHubCheck.selfTest("config/example.pkl")).isZero();
		assertThat(GitHubCheck.selfTest(usersOnly.toString())).isZero();
		assertThat(GitHubCheck.selfTest("config/does-not-exist.pkl")).isOne();
		assertThat(GitHubCheck.selfTest(empty.toString())).isOne();
	}

	@Test
	void stateFile_isWhatTheOptionNames() {
		assertThat(
				GitHubCheck
						.stateFile("/tmp/elsewhere.json", Path.of("drifty.pkl"))
		).isEqualTo(Path.of("/tmp/elsewhere.json"));
	}

	/**
	 * A check anchors its state file on the file it reads and an export on the
	 * file it writes, and those are the same file for the run an adopter
	 * actually makes: export, then check the export. The first check after an
	 * export is warm only while the two land in the same place.
	 */
	@Test
	void stateFile_putsAnExportsCacheWhereACheckOfItsOutputLooks(
			@TempDir Path dir
	) {
		assertThat(GitHubCheck.stateFile(null, dir.resolve("export.pkl")))
				.isEqualTo(dir.resolve("drifty-state.json"));
	}

	@Test
	void usage_saysWhereAnExportLeavesItsStateFile() {
		assertThat(GitHubCheck.usage()).contains("beside --out");
	}

}
