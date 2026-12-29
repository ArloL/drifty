package io.github.arlol.githubcheck;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.pkl.core.PklException;

import io.github.arlol.githubcheck.actual.ActualPullRequestLimit;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.OrganizationResponse;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.RepositorySummaryResponse;
import io.github.arlol.githubcheck.client.SimpleUser;
import io.github.arlol.githubcheck.drift.ManagedGroups;
import io.github.arlol.githubcheck.export.AccountExporter;
import io.github.arlol.githubcheck.export.DriftyFileExporter;
import io.github.arlol.githubcheck.export.OrganizationValues;
import io.github.arlol.githubcheck.export.PklNode;
import io.github.arlol.githubcheck.export.RepositoryExporter;
import io.github.arlol.githubcheck.export.SchemaDefaults;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;

/**
 * Drives {@code drifty --export}: resolves each login to an organization or a
 * personal account, reads everything {@link OrganizationStateReader} and
 * {@link RepositoryStateReader} can reach with every group managed, and writes
 * the result through {@link DriftyFileExporter}.
 * <p>
 * Every group read here goes through a {@link FetchFailures#collecting()}
 * instance rather than the {@link FetchFailures#checking()} a check or fix run
 * uses: a token missing one scope should produce a file with a note where that
 * group would sit, not abort the whole account the way a 403 aborts an entry in
 * {@code GitHubCheck.check}. What it collects does two things —
 * {@code AccountExporter.addUnmanagedGroups} turns it into the entry's
 * {@code managed} block, so the next run skips the request rather than
 * repeating the failure (except for a group compared only when declared, see
 * {@link RepositoryExporter#leftUnmanaged}), and each failure's reason becomes
 * the note beside the section it would have filled.
 * <p>
 * {@link RepositoryChecker#checkOne} is not used here: it turns a repository
 * whose read failed into a {@code CheckResult.Entry}, and an export needs a
 * note in the file instead. {@code fetchState} is called directly, wrapped in
 * its own {@code try/catch} per repository, so one repository's 403 does not
 * discard every other repository the account has.
 * <p>
 * The file is written only when at least one login produced an entry: writing
 * an empty {@code organizations {}} because every login failed would silently
 * discard whatever a previous good run left at {@code --out}.
 */
final class ExportRunner {

	private static final String LEFT_TO_THE_ORGANIZATION_NOTE = "Settings equal to the organization's are left out of the repositories below, so that a later change there is not undone: ";

	private ExportRunner() {
	}

	static int run(
			GitHubClient client,
			List<String> logins,
			Path out,
			String schemaUri
	) throws IOException {
		SchemaDefaults defaults = SchemaDefaults.of(schemaUri);
		List<PklNode.Member> organizations = new ArrayList<>();
		List<PklNode.Member> users = new ArrayList<>();
		List<FetchFailures.Failure> unreadableGroups = new ArrayList<>();
		boolean anyFailed = false;

		for (String login : logins) {
			try {
				Optional<OrganizationResponse> organization = client
						.getOrganization(login);
				if (organization.isPresent()) {
					organizations.add(
							exportOrganization(
									client,
									login,
									defaults,
									unreadableGroups
							)
					);
				} else {
					Optional<PklNode.Member> userEntry = exportUserIfOwnAccount(
							client,
							login,
							defaults,
							unreadableGroups
					);
					if (userEntry.isPresent()) {
						users.add(userEntry.orElseThrow());
					} else {
						anyFailed = true;
					}
				}
			} catch (GitHubApiException e) {
				System.err.println("ERROR: " + login + ": " + e.getMessage());
				anyFailed = true;
			}
		}

		reportUnreadableGroups(unreadableGroups, defaults);

		// Every login failed outright (or none was given): writing would
		// overwrite a good export.pkl from an earlier run with an empty
		// organizations {}, which is worse than leaving it untouched.
		if (organizations.isEmpty() && users.isEmpty()) {
			return anyFailed ? 1 : 0;
		}

		// defaults.uri(), not the raw schemaUri: the file's amends line must
		// name the exact URI the diff was evaluated against, and
		// SchemaDefaults is what normalizes a filesystem path (a Windows one
		// included) into the file: URI that both sides then agree on.
		String text = DriftyFileExporter.file(
				defaults.uri(),
				version(),
				organizations,
				users,
				List.of()
		);
		if (defaults.unknownSecrets()) {
			text = DriftyFileExporter.file(
					defaults.uri(),
					version(),
					organizations,
					users,
					secretKeys(text)
			);
		}
		Path outDir = out.toAbsolutePath().getParent();
		if (outDir != null) {
			Files.createDirectories(outDir);
		}
		Files.writeString(out, text);
		System.out.printf("Wrote %s (%d lines)%n", out, text.lines().count());

		return anyFailed ? 1 : 0;
	}

	/**
	 * The key of every secret the file declares, read from the file itself: an
	 * entry too many would be an error of the config, and one missing would
	 * stop {@code --fix}.
	 */
	private static List<String> secretKeys(String file) {
		try {
			return DeclaredSecrets.distinctKeys(PklConfigLoader.loadText(file));
		} catch (PklException e) {
			System.err.println(
					"WARNING: the file does not load as it is, so it lacks the list of unknownSecrets: "
							+ e.getMessage()
			);
			return List.of();
		}
	}

	/**
	 * The file's own {@code //} notes already say this per group, but a
	 * scripted {@code drifty --export acme && drifty --fix} never reads the
	 * file — this is what makes a token missing a scope visible without opening
	 * it. Exit code 0 stands regardless: gaps inside a file are comments, not
	 * failures, per the spec, and the run that follows sends none of the failed
	 * requests again: the file leaves the group unmanaged, or declares nothing
	 * of one that is read only when declared.
	 */
	private static void reportUnreadableGroups(
			List<FetchFailures.Failure> unreadableGroups,
			SchemaDefaults defaults
	) {
		var byUnmanaged = unreadableGroups.stream()
				.collect(
						Collectors.partitioningBy(
								RepositoryExporter.leftUnmanaged(defaults)
										.and(
												AccountExporter
														.leftUnmanaged(defaults)
										)
						)
				);
		reportUnreadableGroups(
				byUnmanaged.getOrDefault(true, List.of()),
				"are left unmanaged in the file"
		);
		reportUnreadableGroups(
				byUnmanaged.getOrDefault(false, List.of()),
				"are only noted in the file, since a check reads them only when declared"
		);
	}

	private static void reportUnreadableGroups(
			List<FetchFailures.Failure> unreadableGroups,
			String consequence
	) {
		if (unreadableGroups.isEmpty()) {
			return;
		}
		List<String> names = unreadableGroups.stream()
				.map(FetchFailures.Failure::group)
				.distinct()
				.sorted()
				.toList();
		// The count is of the names, not of the failures behind them: a
		// group that fails on every repository in the account is one name
		// and as many failures as the account has repositories, and the
		// larger number against a de-duplicated list read as names missing
		// from the line (issue #147). The failures still say what the names
		// cannot — one repository lacking a scope looks the same as the
		// token lacking it — so they are named as what they are whenever
		// they outnumber the names.
		String reads = unreadableGroups.size() > names.size()
				? " (%d cases)".formatted(unreadableGroups.size())
				: "";
		System.err.printf(
				"%d group(s) could not be exported in full and %s%s: %s%n",
				names.size(),
				consequence,
				reads,
				String.join(", ", names)
		);
	}

	/**
	 * {@code /user/repos} serves the authenticated user alone, so a login that
	 * is not an organization is exportable only when it is the token's own
	 * account — otherwise this would silently emit the token owner's
	 * repositories under somebody else's name.
	 *
	 * @return the {@code users} entry, or empty when the login is a personal
	 *         account that does not belong to this token — already reported to
	 *         stderr, so the caller only needs to know exporting it failed
	 */
	private static Optional<PklNode.Member> exportUserIfOwnAccount(
			GitHubClient client,
			String login,
			SchemaDefaults defaults,
			List<FetchFailures.Failure> unreadableGroups
	) {
		SimpleUser authenticatedUser = client.getAuthenticatedUser();
		if (!Names.same(login, authenticatedUser.login())) {
			System.err.println(
					"ERROR: " + login
							+ " is not an organization, and a personal account can only be exported by its own token"
			);
			return Optional.empty();
		}
		System.out.println("Fetching repo list for user: " + login);
		List<RepositorySummaryResponse> repos = client.listUserRepos(login);
		System.out.printf("Found %d repos.%n", repos.size());
		List<PklNode> repositories = exportRepositories(
				client,
				login,
				repos,
				defaults,
				unreadableGroups,
				null,
				OrganizationValues.NONE
		);
		return Optional.of(AccountExporter.user(login, repositories));
	}

	private static PklNode.Member exportOrganization(
			GitHubClient client,
			String login,
			SchemaDefaults defaults,
			List<FetchFailures.Failure> unreadableGroups
	) {
		System.out.println("Fetching repo list for organization: " + login);
		List<RepositorySummaryResponse> repos = client.listOrgRepos(login)
				.orElse(List.of());
		System.out.printf("Found %d repos.%n", repos.size());
		var reader = new OrganizationStateReader(
				client,
				FetchFailures.collecting()
		);
		OrganizationState state = reader.fetchState(
				login,
				ManagedGroups.all(Drifty.OrgGroupName.class),
				repos,
				OrgOptInReads.ALL
		);
		unreadableGroups.addAll(reader.fetchFailures());
		List<PklNode> repositories = exportRepositories(
				client,
				login,
				repos,
				defaults,
				unreadableGroups,
				Objects.requireNonNullElse(
						state.optIns().pullRequestLimit(),
						Reading.refused("not read")
				),
				OrganizationValues.of(
						state,
						reader.fetchFailures()
								.stream()
								.noneMatch(
										it -> it.group()
												.equals(
														Drifty.OrgGroupName.ORG_CODE_SECURITY_CONFIGURATIONS
																.toString()
												)
								)
				)
		);
		return AccountExporter.organization(
				state,
				reader.fetchFailures(),
				repositories,
				defaults
		);
	}

	/**
	 * One repository at a time, each through its own fresh
	 * {@link RepositoryStateReader} and its own
	 * {@link FetchFailures#collecting()}: reusing one collector across the loop
	 * would attribute one repository's group failures to whichever repository
	 * rendered next, since {@code Failure} carries only a group name, not which
	 * repository it belongs to. A group's read failing does not abort the
	 * repository either way, and a repository whose own details ({@code GET
	 * /repos/{owner}/{repo}}, never wrapped by {@link FetchFailures}) cannot be
	 * read at all becomes a note in the listing instead of losing every other
	 * repository's export.
	 * <p>
	 * Sorted by name before fetching anything: GitHub's own listing order is
	 * not stable across runs, and every other collection this export writes is
	 * sorted for the same reason — two exports of an unchanged account must
	 * produce the identical file.
	 *
	 * @param organizationLimit null for a personal account
	 */
	private static List<PklNode> exportRepositories(
			GitHubClient client,
			String owner,
			List<RepositorySummaryResponse> repos,
			SchemaDefaults defaults,
			List<FetchFailures.Failure> unreadableGroups,
			@Nullable Reading<ActualPullRequestLimit.Cap> organizationLimit,
			OrganizationValues organizationValues
	) {
		var sorted = repos.stream()
				.sorted(Comparator.comparing(RepositorySummaryResponse::name))
				.toList();
		var everything = ManagedGroups.all(Drifty.GroupName.class);
		var entries = new ArrayList<PklNode>();
		var leftToTheOrganization = new TreeSet<String>();
		for (RepositorySummaryResponse summary : sorted) {
			var reader = new RepositoryStateReader(
					client,
					FetchFailures.collecting()
			);
			try {
				RepositoryState state = reader.fetchState(
						new RepoRef(owner, summary.name()),
						summary,
						// RepositoryExporter.entry renders no group's section
						// for an archived repository — it writes one note in
						// place of all of them — so reading them is a request
						// per group whose answer is dropped.
						summary.archived() ? everything
								.and(RepositoryStateReader.ARCHIVED_ONLY)
								: everything
				);
				unreadableGroups.addAll(reader.fetchFailures());
				entries.add(
						RepositoryExporter.entry(
								state,
								reader.fetchFailures(),
								defaults,
								organizationLimit,
								organizationValues
						)
				);
				leftToTheOrganization.addAll(
						RepositoryExporter.leftToTheOrganization(
								state,
								defaults,
								organizationValues
						)
				);
			} catch (GitHubApiException e) {
				entries.add(
						new PklNode.Note(
								summary.name() + ": "
										+ FetchFailures.Collecting
												.firstLine(e.getMessage())
						)
				);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				entries.add(
						new PklNode.Note(summary.name() + ": " + e.getMessage())
				);
			} catch (IOException e) {
				entries.add(
						new PklNode.Note(summary.name() + ": " + e.getMessage())
				);
			}
		}
		if (!leftToTheOrganization.isEmpty()) {
			entries.addFirst(
					new PklNode.Note(
							LEFT_TO_THE_ORGANIZATION_NOTE
									+ String.join(", ", leftToTheOrganization)
					)
			);
		}
		return List.copyOf(entries);
	}

	/**
	 * The manifest attribute {@code handledVersion} also reads, which is
	 * {@code null} under surefire because no manifest is on the test classpath
	 * — so the header degrades to a word that is still honest rather than the
	 * literal text "drifty null".
	 */
	private static String version() {
		String version = GitHubCheck.class.getPackage()
				.getImplementationVersion();
		return version == null ? "unknown" : version;
	}

}
