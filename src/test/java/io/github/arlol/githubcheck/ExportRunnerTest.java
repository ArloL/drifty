package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.pkl.formatter.Formatter;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.testsupport.GraphQlStub;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

/**
 * Drives {@link ExportRunner#run} against WireMock the way
 * {@code OrganizationCheckerTest} drives {@code OrganizationChecker}: every
 * endpoint {@code ManagedGroups.all(...)} could reach is stubbed, which is what
 * makes a group whose request escaped its guard fail these tests too.
 * <p>
 * The header carries a real timestamp, so only the body after it — everything
 * from {@code amends} on — is asserted with {@code isEqualTo}; the header line
 * itself is checked against a pattern that pins the version and login it names.
 */
@ExtendWith(LoopbackWireMock.class)
class ExportRunnerTest {

	private static final String SCHEMA = Path.of("config/drifty.pkl")
			.toAbsolutePath()
			.toString();

	/**
	 * What {@code SchemaDefaults.of} normalizes {@link #SCHEMA} to, and
	 * therefore what the exported file's {@code amends} line actually names — a
	 * {@code file:} URI, not the raw path passed in as {@code --schema}.
	 */
	private static final String SCHEMA_URI = Path.of("config/drifty.pkl")
			.toAbsolutePath()
			.toUri()
			.toString();

	/** Wrapped or not depending on how long the checkout's path is. */
	private static final String AMENDS = new Formatter()
			.format("amends \"%s\"\n".formatted(SCHEMA_URI));

	@Test
	void organizationExportWritesSettingsAndItsRepository(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganizationAtItsDefaults("acme");
		stubOrgReposListing("acme", "widget");
		stubRepositoryAtItsDefaultsExceptHasDiscussions("acme", "widget");

		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("export.pkl");

		int exitCode = ExportRunner.run(client, List.of("acme"), out, SCHEMA);

		assertThat(exitCode).isZero();
		String text = Files.readString(out);
		String[] parts = text.split("\n", 4);
		// Surefire never puts a manifest on the test classpath, so
		// getImplementationVersion() reads null here every time — this pins
		// the exact degraded text ("unknown"), not just "some version word",
		// so a regression back to the literal "drifty null" fails this test.
		assertThat(parts[0])
				.isEqualTo("/// Exported by drifty unknown from acme.");
		assertThat(parts[1]).isEqualTo(
				"/// Only settings that differ from the schema defaults are listed; everything"
		);
		assertThat(parts[2]).isEqualTo(
				"/// absent is at GitHub's default or, where a note says so, the organization's."
		);
		assertThat(parts[3]).isEqualTo("""
				%s
				organizations {
				  ["acme"] {
				    repositories {
				      new {
				        name = "widget"
				        hasDiscussions = true
				      }
				    }
				  }
				}
				""".formatted(AMENDS));
	}

	/** The file can be checked as written, so the group stays managed. */
	@Test
	void rulesetsThePlanLacksAreANoteAndNothingElse(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganizationAtItsDefaults("acme");
		stubOrgReposListing("acme", "widget");
		stubRepositoryAtItsDefaultsExceptHasDiscussions("acme", "widget");
		stubFor(
				get(urlPathEqualTo("/orgs/acme/rulesets")).willReturn(
						aResponse().withStatus(403)
								.withBody(
										"""
												{"message": "Upgrade to GitHub Team to enable this feature."}
												"""
								)
				)
		);
		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("export.pkl");

		ExportRunner.run(client, List.of("acme"), out, SCHEMA);

		assertThat(Files.readString(out)).endsWith(
				"""
						organizations {
						  ["acme"] {
						    // org_rulesets: Upgrade to GitHub Team to enable this feature.
						    repositories {
						      new {
						        name = "widget"
						        hasDiscussions = true
						      }
						    }
						  }
						}
						"""
		);
	}

	/** The file can be checked as written, so the group stays managed. */
	@ParameterizedTest
	@CsvSource(
		{ "404, Feature not available in this organization., Feature not available in this organization.",
				"404, Not Found, GitHub answers 404",
				"403, Resource not accessible, HTTP 403" }
	)
	void pushProtectionPatternsThatCannotBeReadAreANoteAndNothingElse(
			int code,
			String message,
			String note,
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganizationAtItsDefaults("acme");
		stubOrgReposListing("acme", "widget");
		stubRepositoryAtItsDefaultsExceptHasDiscussions("acme", "widget");
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/acme/secret-scanning/pattern-configurations"
						)
				).willReturn(
						aResponse().withStatus(code)
								.withBody("{\"message\": \"" + message + "\"}")
				)
		);
		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("export.pkl");

		ExportRunner.run(client, List.of("acme"), out, SCHEMA);

		assertThat(Files.readString(out))
				.contains("// org_push_protection_patterns: " + note)
				.doesNotContain("managed {", "pushProtectionPatterns {");
	}

	/** The schema refuses it, and one entry must not make the file unusable. */
	@Test
	void aCodeSecurityConfigurationNoConfigCanDeclareIsLeftOut(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganizationAtItsDefaults("acme");
		stubOrgReposListing("acme", "widget");
		stubRepositoryAtItsDefaultsExceptHasDiscussions("acme", "widget");
		String path = "/orgs/acme/code-security/configurations";
		stubFor(get(urlPathEqualTo(path)).willReturn(okJson("""
				[{"id": 1, "target_type": "organization", "name": "odd",
				  "advanced_security": "disabled", "secret_scanning": "enabled",
				  "enforcement": "enforced"}]
				""")));
		stubFor(
				get(urlPathEqualTo(path + "/defaults")).willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo(path + "/1/repositories"))
						.willReturn(okJson("[]"))
		);
		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("export.pkl");

		ExportRunner.run(client, List.of("acme"), out, SCHEMA);

		assertThat(Files.readString(out))
				.contains("managed {", "org_code_security_configurations")
				.contains("configuration odd: it has secret scanning enabled")
				.doesNotContain("codeSecurityConfigurations {");
	}

	/** Nothing of GitHub's configurations is compared unless declared. */
	@Test
	void aRefusalForGitHubsConfigurationLeavesTheOwnOnesInTheExport(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		String text = exportConfigurations(
				wm,
				dir,
				"""
						{"id": 1, "target_type": "organization", "name": "base",
						 "advanced_security": "disabled", "dependency_graph": "enabled", "enforcement": "unenforced"}
						""",
				"""
						{"message": "Forbidden"}""",
				403
		);

		assertThat(text).contains("""
				    codeSecurityConfigurations {
				      ["base"] {
				""")
				.contains(
						"enforcement = \"unenforced\"",
						"org_code_security_configurations: left out",
						"githubCodeSecurityConfigurations: HTTP 403"
				)
				.doesNotContain(
						"managed {",
						"githubCodeSecurityConfigurations {"
				);
		assertThat(
				PklConfigLoader.load(dir.resolve("export.pkl"))
						.organizations()
						.get("acme").codeSecurityConfigurations
		).containsOnlyKeys("base");
	}

	@Test
	void aRepositoryListedUnderBothKindsOfConfigurationIsLeftOut(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		String text = exportConfigurations(
				wm,
				dir,
				"""
						{"id": 1, "target_type": "organization", "name": "base",
						 "advanced_security": "disabled", "dependency_graph": "enabled", "enforcement": "enforced"}
						""",
				"""
						[{"status": "attaching", "repository": {"id": 1, "name": "Widget"}},
						 {"status": "attached", "repository": {"id": 2, "name": "gadget"}}]
						""",
				200
		);

		assertThat(text.replaceAll("\\s+//\\s+", " ")).contains(
				"managed {",
				"attached to a configuration of GitHub's and to one of the organization's own: [Widget]"
		);
		var acme = PklConfigLoader.load(dir.resolve("export.pkl"))
				.organizations()
				.get("acme");
		assertThat(acme.codeSecurityConfigurations.get("base").repositories)
				.isEmpty();
		assertThat(
				acme.githubCodeSecurityConfigurations
						.get("GitHub recommended").repositories
		).containsExactly("gadget");
	}

	@Test
	void extendedMetadataWithoutValidityChecksIsLeftOut(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		String text = exportConfigurations(
				wm,
				dir,
				"""
						{"id": 1, "target_type": "organization", "name": "odd",
						 "advanced_security": "enabled",
						 "secret_scanning_validity_checks": "disabled",
						 "secret_scanning_extended_metadata": "enabled",
						 "enforcement": "enforced"}
						""",
				"""
						[{"status": "attached", "repository": {"id": 1, "name": "widget"}}]
						""",
				200
		);

		assertThat(text.replaceAll("\\s+//\\s+", " ")).contains(
				"managed {",
				"configuration odd: it has extended metadata enabled without validity checks"
		);
		var acme = PklConfigLoader.load(dir.resolve("export.pkl"))
				.organizations()
				.get("acme");
		assertThat(acme.codeSecurityConfigurations).isEmpty();
		assertThat(
				acme.githubCodeSecurityConfigurations
						.get("GitHub recommended").repositories
		).containsExactly("widget");
	}

	/** "widget" is attached to the organization's own configuration. */
	private static String exportConfigurations(
			WireMockRuntimeInfo wm,
			Path dir,
			String own,
			String attachedToGitHubs,
			int code
	) throws Exception {
		stubOrganizationAtItsDefaults("acme");
		stubOrgReposListing("acme", "widget");
		stubRepositoryAtItsDefaultsExceptHasDiscussions("acme", "widget");
		String path = "/orgs/acme/code-security/configurations";
		stubFor(get(urlPathEqualTo(path)).willReturn(okJson("""
				[%s, {"id": 17, "target_type": "global",
				      "name": "GitHub recommended"}]
				""".formatted(own))));
		stubFor(get(urlPathEqualTo(path + "/defaults")).willReturn(okJson("""
				[{"default_for_new_repos": "all", "configuration": {"id": 17,
				  "target_type": "global", "name": "GitHub recommended"}}]
				""")));
		stubFor(
				get(urlPathEqualTo(path + "/1/repositories")).willReturn(
						okJson(
								"""
										[{"status": "attached", "repository": {"id": 1, "name": "widget"}}]
										"""
						)
				)
		);
		stubFor(
				get(urlPathEqualTo(path + "/17/repositories")).willReturn(
						aResponse().withStatus(code).withBody(attachedToGitHubs)
				)
		);
		Path out = dir.resolve("export.pkl");
		ExportRunner.run(
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				List.of("acme"),
				out,
				SCHEMA
		);
		return Files.readString(out);
	}

	/**
	 * GitHub's listing order is not drifty's — creating a repository can
	 * reorder the account's listing GitHub returns — so unlike every other
	 * exported collection, {@code repositories} was the one left unsorted.
	 */
	@Test
	void repositoriesAreExportedSortedByNameRegardlessOfListingOrder(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganizationAtItsDefaults("acme");
		stubOrgReposListing("acme", "zebra", "api");
		stubRepositoryAtItsDefaultsExceptHasDiscussions("acme", "zebra");
		stubRepositoryAtItsDefaultsExceptHasDiscussions("acme", "api");

		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("export.pkl");

		int exitCode = ExportRunner.run(client, List.of("acme"), out, SCHEMA);

		assertThat(exitCode).isZero();
		String text = Files.readString(out);
		String body = text.substring(text.indexOf("amends"));
		assertThat(body).isEqualTo("""
				%s
				organizations {
				  ["acme"] {
				    repositories {
				      new {
				        name = "api"
				        hasDiscussions = true
				      }
				      new {
				        name = "zebra"
				        hasDiscussions = true
				      }
				    }
				  }
				}
				""".formatted(AMENDS));
	}

	/**
	 * {@code Files.writeString} does not create the directories in its path, so
	 * {@code --out reports/export.pkl} against a fresh checkout used to die
	 * with an uncaught {@code NoSuchFileException} instead of just creating
	 * {@code reports/}.
	 */
	@Test
	void aNonExistentOutputDirectoryIsCreated(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganizationAtItsDefaults("acme");
		stubOrgReposListing("acme", "widget");
		stubRepositoryAtItsDefaultsExceptHasDiscussions("acme", "widget");

		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("reports").resolve("export.pkl");

		int exitCode = ExportRunner.run(client, List.of("acme"), out, SCHEMA);

		assertThat(exitCode).isZero();
		assertThat(out).exists();
	}

	@Test
	void aRepositoryThatFailsToFetchBecomesANoteInsteadOfAbortingTheExport(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganizationAtItsDefaults("acme");
		stubOrgReposListing("acme", "widget", "broken");
		stubRepositoryAtItsDefaultsExceptHasDiscussions("acme", "widget");
		stubFor(
				get(urlPathEqualTo("/repos/acme/broken"))
						.willReturn(aResponse().withStatus(403).withBody("""
								{"message": "Forbidden"}
								"""))
		);

		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("export.pkl");

		// A per-repository failure is a gap in the file, not a failed export:
		// widget's own entry is unaffected and acme still counts as exported.
		int exitCode = ExportRunner.run(client, List.of("acme"), out, SCHEMA);

		assertThat(exitCode).isZero();
		String text = Files.readString(out);
		String body = text.substring(text.indexOf("amends"));
		assertThat(body).isEqualTo("""
				%s
				organizations {
				  ["acme"] {
				    repositories {
				      // broken: HTTP 403 fetching repo acme/broken
				      new {
				        name = "widget"
				        hasDiscussions = true
				      }
				    }
				  }
				}
				""".formatted(AMENDS));
	}

	/**
	 * Regression test for a bug review caught: one shared
	 * {@code RepositoryChecker}/{@code FetchFailures.collecting()} across the
	 * whole account loop would carry {@code leaky}'s failure into whichever
	 * repository rendered next. Two repositories both fetch cleanly except
	 * {@code leaky}'s own {@code actions/secrets} read, which 403s — the note
	 * must land only on {@code leaky}, in {@code actionsSecrets}'s position,
	 * and {@code widget} must carry none at all.
	 */
	@Test
	void aGroupFailureOnOneRepositoryDoesNotLeakIntoAnother(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganizationAtItsDefaults("acme");
		stubOrgReposListing("acme", "widget", "leaky");
		stubRepositoryAtItsDefaultsExceptHasDiscussions("acme", "widget");
		stubRepositoryAtItsDefaultsExceptHasDiscussions("acme", "leaky");
		stubForbidden("/repos/acme/leaky/actions/secrets");

		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("export.pkl");

		int exitCode = ExportRunner.run(client, List.of("acme"), out, SCHEMA);

		assertThat(exitCode).isZero();
		String text = Files.readString(out);
		String body = text.substring(text.indexOf("amends"));
		assertThat(body).isEqualTo(
				"""
						%s
						organizations {
						  ["acme"] {
						    repositories {
						      new {
						        name = "leaky"
						        // drifty could not export these groups in full; leaving them unmanaged
						        // is what makes this file checkable as written. The reason for each is
						        // noted below; drop a name once its reason no longer applies.
						        managed {
						          groups {
						            "action_secrets"
						          }
						        }
						        hasDiscussions = true
						        // action_secrets: HTTP 403 for action secrets on leaky: Forbidden
						      }
						      new {
						        name = "widget"
						        hasDiscussions = true
						      }
						    }
						  }
						}
						"""
						.formatted(AMENDS)
		);
	}

	/**
	 * The file's own note is only visible to someone who opens it; a scripted
	 * {@code drifty --export acme && drifty --fix} needs the same information
	 * on stderr. Exit code stays 0 — an unreadable group is a gap in the file,
	 * not a failed export, and this test pins that alongside the new stderr
	 * line so a future change cannot fix one while breaking the other.
	 */
	@Test
	void anUnreadableGroupIsSummarizedOnStderr(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganizationAtItsDefaults("acme");
		stubOrgReposListing("acme", "widget", "leaky");
		stubRepositoryAtItsDefaultsExceptHasDiscussions("acme", "widget");
		stubRepositoryAtItsDefaultsExceptHasDiscussions("acme", "leaky");
		stubForbidden("/repos/acme/leaky/actions/secrets");

		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("export.pkl");

		PrintStream originalErr = System.err;
		var capturedErr = new ByteArrayOutputStream();
		int exitCode;
		try (var err = new PrintStream(
				capturedErr,
				true,
				StandardCharsets.UTF_8
		)) {
			System.setErr(err);
			exitCode = ExportRunner.run(client, List.of("acme"), out, SCHEMA);
		} finally {
			System.setErr(originalErr);
		}

		assertThat(exitCode).isZero();
		// System.err.println emits the platform line separator (\r\n on
		// Windows), not necessarily \n — a hardcoded \n here is what made
		// this fail on Windows CI while passing on Linux and macOS.
		assertThat(capturedErr.toString(StandardCharsets.UTF_8)).isEqualTo(
				"1 group(s) could not be exported in full and are left unmanaged in the file: action_secrets"
						+ System.lineSeparator()
		);
	}

	/**
	 * The count and the names counted different things as soon as two
	 * repositories failed the same group — every failed read against a
	 * de-duplicated list — so the fourteen and the five in issue #147 read as
	 * nine names missing from the line. The count is of the names now, and the
	 * reads behind them keep a number of their own: a group that failed on one
	 * repository and one that failed on every repository are worth telling
	 * apart without opening the file.
	 */
	@Test
	void groupsFailingOnSeveralRepositoriesAreCountedOnceEach(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganizationAtItsDefaults("acme");
		stubOrgReposListing("acme", "widget", "leaky");
		stubRepositoryAtItsDefaultsExceptHasDiscussions("acme", "widget");
		stubRepositoryAtItsDefaultsExceptHasDiscussions("acme", "leaky");
		stubForbidden("/repos/acme/widget/actions/secrets");
		stubForbidden("/repos/acme/leaky/actions/secrets");
		stubFor(
				GraphQlStub.answeringFor(
						"leaky",
						"""
								{
								  "data": {
								    "rs": null,
								    "bp": {"branchProtectionRules": {"nodes": []}},
								    "br": {"defaultBranchRef": null, "refs": {"nodes": []}},
								    "co": {"collaborators": {"edges": []}},
								    "va": {"hasVulnerabilityAlertsEnabled": false},
								    "ic": {"id": "R_1", "issueCreationPolicy": "ALL"},
								    "sp": {"id": "R_1", "hasSponsorshipsEnabled": false}
								  },
								  "errors": [{
								    "path": ["rs", "rulesets"],
								    "message": "Resource not accessible by personal access token"
								  }]
								}
								"""
				)
		);

		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("export.pkl");

		PrintStream originalErr = System.err;
		var capturedErr = new ByteArrayOutputStream();
		int exitCode;
		try (var err = new PrintStream(
				capturedErr,
				true,
				StandardCharsets.UTF_8
		)) {
			System.setErr(err);
			exitCode = ExportRunner.run(client, List.of("acme"), out, SCHEMA);
		} finally {
			System.setErr(originalErr);
		}

		assertThat(exitCode).isZero();
		assertThat(capturedErr.toString(StandardCharsets.UTF_8)).isEqualTo(
				"2 group(s) could not be exported in full and are left unmanaged in the file (3 cases): action_secrets, rulesets"
						+ System.lineSeparator()
		);
	}

	/** What a check reads only when declared is not left unmanaged. */
	@Test
	void aGroupReadOnlyWhenDeclaredIsSummarizedApart(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganizationAtItsDefaults("acme");
		stubOrgReposListing("acme", "widget");
		stubRepositoryAtItsDefaultsExceptHasDiscussions("acme", "widget");
		stubForbidden("/repos/acme/widget/actions/secrets");
		stubForbidden(
				"/repos/acme/widget/interaction-limits/pulls/creation-cap"
		);
		stubForbidden("/orgs/acme/actions/permissions");
		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");

		PrintStream originalErr = System.err;
		var capturedErr = new ByteArrayOutputStream();
		try (var err = new PrintStream(
				capturedErr,
				true,
				StandardCharsets.UTF_8
		)) {
			System.setErr(err);
			ExportRunner.run(
					client,
					List.of("acme"),
					dir.resolve("export.pkl"),
					SCHEMA
			);
		} finally {
			System.setErr(originalErr);
		}

		assertThat(
				capturedErr.toString(StandardCharsets.UTF_8).lines()
		).containsExactly(
				"1 group(s) could not be exported in full and are left unmanaged in the file: action_secrets",
				"2 group(s) could not be exported in full and are only noted in the file, since a check reads them only when declared: org_actions_permissions, pull_request_limit"
		);
	}

	@Test
	void aPersonalLoginThatIsNotTheTokenOwnerFailsWithAClearMessage(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubFor(
				get(urlPathEqualTo("/orgs/someone-else"))
						.willReturn(aResponse().withStatus(404))
		);
		stubFor(get(urlPathEqualTo("/user")).willReturn(okJson("""
				{
				  "login": "token-owner",
				  "id": 1,
				  "node_id": "n1",
				  "avatar_url": "https://example.com/a.png",
				  "url": "https://api.github.com/users/token-owner",
				  "html_url": "https://github.com/token-owner",
				  "type": "User",
				  "site_admin": false
				}
				""")));

		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("export.pkl");

		PrintStream originalErr = System.err;
		var capturedErr = new ByteArrayOutputStream();
		int exitCode;
		try (var err = new PrintStream(
				capturedErr,
				true,
				StandardCharsets.UTF_8
		)) {
			System.setErr(err);
			exitCode = ExportRunner
					.run(client, List.of("someone-else"), out, SCHEMA);
		} finally {
			System.setErr(originalErr);
		}

		assertThat(exitCode).isEqualTo(1);
		// System.err.println emits the platform line separator (\r\n on
		// Windows), not necessarily \n.
		assertThat(capturedErr.toString(StandardCharsets.UTF_8)).isEqualTo(
				"ERROR: someone-else is not an organization, and a personal account can only be exported by its own token"
						+ System.lineSeparator()
		);
		// Nothing exported, so nothing is written — an empty
		// `organizations {}` would silently overwrite whatever export.pkl
		// already existed with a file worse than no file at all.
		assertThat(out).doesNotExist();
	}

	/**
	 * The same property
	 * {@link #aPersonalLoginThatIsNotTheTokenOwnerFailsWithAClearMessage}
	 * checks by way of a file that never existed: when every login fails, an
	 * export.pkl a previous run left behind is not overwritten with an empty
	 * one.
	 */
	@Test
	void everyLoginFailingLeavesAnExistingExportUntouched(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubFor(
				get(urlPathEqualTo("/orgs/someone-else"))
						.willReturn(aResponse().withStatus(404))
		);
		stubFor(get(urlPathEqualTo("/user")).willReturn(okJson("""
				{
				  "login": "token-owner",
				  "id": 1,
				  "node_id": "n1",
				  "avatar_url": "https://example.com/a.png",
				  "url": "https://api.github.com/users/token-owner",
				  "html_url": "https://github.com/token-owner",
				  "type": "User",
				  "site_admin": false
				}
				""")));

		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("export.pkl");
		Files.writeString(out, "a previous good export\n");

		int exitCode = ExportRunner
				.run(client, List.of("someone-else"), out, SCHEMA);

		assertThat(exitCode).isEqualTo(1);
		assertThat(Files.readString(out)).isEqualTo("a previous good export\n");
	}

	/**
	 * GitHub shows a repository the limit of its organization. Exported as its
	 * own, it would outlast a change there.
	 */
	@Test
	void theOrganizationsPullRequestLimitIsExportedOnce(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganizationAtItsDefaults("acme");
		stubOrgReposListing("acme", "widget");
		stubRepositoryAtItsDefaultsExceptHasDiscussions("acme", "widget");
		stubPullRequestLimit("/orgs/acme", true);
		stubPullRequestLimit("/repos/acme/widget", true);
		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("export.pkl");

		ExportRunner.run(client, List.of("acme"), out, SCHEMA);

		assertThat(Files.readString(out)).containsOnlyOnce("pullRequestLimit {")
				.doesNotContain("may be the organization's");

		stubForbidden("/orgs/acme/interaction-limits/pulls/creation-cap");
		ExportRunner.run(client, List.of("acme"), out, SCHEMA);

		assertThat(Files.readString(out)).containsOnlyOnce("pullRequestLimit {")
				.contains("may be the organization's");
	}

	/** Unread, the organization's value cannot vouch for the repository's. */
	@Test
	void anActionsSettingIsWrittenWhereTheOrganizationsCouldNotBeRead(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganizationAtItsDefaults("acme");
		stubOrgReposListing("acme", "gadget", "widget");
		stubRepositoryAtItsDefaultsExceptHasDiscussions("acme", "gadget");
		stubRepositoryAtItsDefaultsExceptHasDiscussions("acme", "widget");
		stubActionsPolicy("/orgs/acme");
		stubActionsPolicy("/repos/acme/gadget");
		stubActionsPolicy("/repos/acme/widget");
		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("export.pkl");

		ExportRunner.run(client, List.of("acme"), out, SCHEMA);

		assertThat(Files.readString(out))
				.containsOnlyOnce("shaPinningRequired = true")
				.containsOnlyOnce("artifactAndLogRetentionDays = 30")
				.containsOnlyOnce("Settings equal to the organization's");

		String policy = "/orgs/acme/actions/permissions";
		stubForbidden(policy);
		ExportRunner.run(client, List.of("acme"), out, SCHEMA);

		assertThat(Files.readString(out).split("shaPinningRequired = true"))
				.hasSize(3);
		assertThat(Files.readString(out))
				.containsOnlyOnce("artifactAndLogRetentionDays = 30")
				.containsOnlyOnce("Settings equal to the organization's");

		stubForbidden(policy + "/artifact-and-log-retention");
		ExportRunner.run(client, List.of("acme"), out, SCHEMA);

		assertThat(
				Files.readString(out).split("artifactAndLogRetentionDays = 30")
		).hasSize(3);
		assertThat(Files.readString(out))
				.doesNotContain("Settings equal to the organization's");
	}

	private static void stubActionsPolicy(String of) {
		stubFor(
				get(urlPathEqualTo(of + "/actions/permissions")).willReturn(
						okJson(
								"""
										{"enabled": true, "enabled_repositories": "all",
										 "allowed_actions": "all", "sha_pinning_required": true}
										"""
						)
				)
		);
		stubFor(
				get(
						urlPathEqualTo(
								of + "/actions/permissions/artifact-and-log-retention"
						)
				).willReturn(okJson("""
						{"days": 30, "maximum_allowed_days": 90}
						"""))
		);
	}

	private static void stubPullRequestLimit(String of, boolean enabled) {
		stubFor(
				get(
						urlPathEqualTo(
								of + "/interaction-limits/pulls/creation-cap"
						)
				).willReturn(
						okJson(
								"""
										{"enabled": %s, "max_open_pull_requests": 4, "include_drafts": false}
										"""
										.formatted(enabled)
						)
				)
		);
	}

	/**
	 * Left out without a note, the rule would be extra to the next check, and a
	 * token that sees it would delete it.
	 */
	@Test
	void hiddenProtectionRulesAreANoteAndAnUnmanagedGroup(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubOrganizationAtItsDefaults("acme");
		stubOrgReposListing("acme", "widget");
		stubRepositoryAtItsDefaultsExceptHasDiscussions("acme", "widget");
		stubFor(
				GraphQlStub.answering(
						GraphQlStub.branches(
								GraphQlStub.sections(null, null, null, false),
								GraphQlStub.branch("main", "main")
						)
				)
		);
		Path out = dir.resolve("export.pkl");

		ExportRunner.run(
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				List.of("acme"),
				out,
				SCHEMA
		);

		assertThat(Files.readString(out)).contains("\"branch_protection\"")
				.contains("GitHub protects main with a classic rule");
	}

	// ─── Stubs
	// ──────────────────────────────────────────────────────────────

	/**
	 * Registered after the stub that already answers the same path — the
	 * repository helper below stubs every endpoint — because WireMock resolves
	 * a request to the most-recently-registered match.
	 */
	private static void stubForbidden(String path) {
		stubFor(
				get(urlPathEqualTo(path))
						.willReturn(aResponse().withStatus(403).withBody("""
								{"message": "Forbidden"}
								"""))
		);
	}

	private static void stubOrganizationAtItsDefaults(String login) {
		stubFor(get(urlPathEqualTo("/orgs/" + login)).willReturn(okJson("""
				{
				  "login": "%s",
				  "description": null,
				  "default_repository_permission": "read",
				  "default_repository_branch": "main",
				  "has_organization_projects": true,
				  "has_repository_projects": true,
				  "members_can_create_repositories": true,
				  "members_can_create_public_repositories": true,
				  "members_can_create_private_repositories": true,
				  "members_can_create_pages": true,
				  "members_can_create_public_pages": true,
				  "members_can_create_private_pages": true,
				  "members_can_delete_repositories": true,
				  "members_can_change_repo_visibility": true,
				  "members_can_invite_outside_collaborators": true,
				  "members_can_create_teams": true,
				  "members_can_view_dependency_insights": true,
				  "readers_can_create_discussions": true
				}
				""".formatted(login))));
		stubFor(
				get(urlPathEqualTo("/orgs/" + login + "/actions/permissions"))
						.willReturn(okJson("""
								{
								  "enabled_repositories": "all",
								  "allowed_actions": "all"
								}
								"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/" + login
										+ "/actions/permissions/workflow"
						)
				).willReturn(okJson("""
						{
						  "default_workflow_permissions": "read",
						  "can_approve_pull_request_reviews": false
						}
						"""))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/" + login + "/actions/policies"))
						.willReturn(
								okJson("{\"total_count\": 0, \"policies\": []}")
						)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/" + login
										+ "/actions/permissions/fork-pr-contributor-approval"
						)
				).willReturn(okJson("""
						{"approval_policy": "first_time_contributors"}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/" + login
										+ "/actions/permissions/artifact-and-log-retention"
						)
				).willReturn(okJson("""
						{"days": 90, "maximum_allowed_days": 90}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/" + login
										+ "/actions/permissions/fork-pr-workflows-private-repos"
						)
				).willReturn(okJson("""
						{"run_workflows_from_fork_pull_requests": false,
						 "send_write_tokens_to_workflows": false,
						 "send_secrets_and_variables": false,
						 "require_approval_for_fork_pr_workflows": false}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/" + login
										+ "/actions/permissions/self-hosted-runners"
						)
				).willReturn(okJson("""
						{"enabled_repositories": "all"}
						"""))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/" + login + "/code-scanning/ai-scan"))
						.willReturn(okJson("""
								{"pr_scan": "disabled"}
								"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/" + login
										+ "/copilot/code-review/settings"
						)
				).willReturn(okJson("""
						{"default_review_effort": {"configured": null,
						   "effective": "lite", "github_default": "lite",
						   "editable": true, "managed_by": "organization"},
						 "available_review_efforts": ["lite"]}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/" + login
										+ "/copilot/policies/code-review"
						)
				).willReturn(okJson("""
						{"configured_state": null, "effective_state": "enabled",
						 "editable": true, "managed_by": "organization"}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/" + login
										+ "/copilot/coding-agent/permissions"
						)
				).willReturn(okJson("""
						{"enabled_repositories": "all"}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/" + login + "/copilot/content_exclusion"
						)
				).willReturn(okJson("""
						{}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/" + login
										+ "/settings/immutable-releases"
						)
				).willReturn(okJson("""
						{"enforced_repositories": "none"}
						"""))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/" + login + "/dependabot/secrets"))
						.willReturn(okJson("{\"secrets\": []}"))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/" + login + "/codespaces/secrets"))
						.willReturn(okJson("{\"secrets\": []}"))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/" + login + "/agents/secrets"))
						.willReturn(okJson("{\"secrets\": []}"))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/" + login + "/agents/variables"))
						.willReturn(okJson("{\"variables\": []}"))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/" + login + "/private-registries"))
						.willReturn(okJson("{\"configurations\": []}"))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/" + login
										+ "/dependabot/repository-access"
						)
				).willReturn(okJson("{\"accessible_repositories\": []}"))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/organizations/" + login
										+ "/actions/cache/retention-limit"
						)
				).willReturn(okJson("{\"max_cache_retention_days\": 7}"))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/organizations/" + login
										+ "/actions/cache/storage-limit"
						)
				).willReturn(okJson("{\"max_cache_size_gb\": 10}"))
		);
		stubPullRequestLimit("/orgs/" + login, false);
		stubFor(
				get(
						urlPathEqualTo(
								"/organizations/" + login
										+ "/settings/billing/budgets"
						)
				).willReturn(okJson("{\"budgets\": []}"))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/" + login + "/actions/hosted-runners"
						)
				).willReturn(okJson("{\"runners\": []}"))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/" + login + "/issue-types"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/" + login + "/issue-fields"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(
						urlPathEqualTo("/orgs/" + login + "/organization-roles")
				).willReturn(okJson("""
						{"roles": [{"id": 138, "name": "security_manager"}]}
						"""))
		);
		stubFor(
				get(
						urlPathMatching(
								"/orgs/" + login
										+ "/organization-roles/138/(teams|users)"
						)
				).willReturn(okJson("[]"))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/" + login
										+ "/actions/oidc/customization/properties/repo"
						)
				).willReturn(okJson("[]"))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/" + login
										+ "/actions/oidc/customization/sub"
						)
				).willReturn(
						aResponse().withStatus(404)
								.withBody(
										"""
												{"message": "No Actions OIDC custom sub claim template found for the organization acme"}
												"""
								)
				)
		);
		stubFor(
				get(urlPathEqualTo("/orgs/" + login + "/actions/secrets"))
						.willReturn(okJson("""
								{"secrets": []}
								"""))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/" + login + "/actions/variables"))
						.willReturn(okJson("""
								{"variables": []}
								"""))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/" + login + "/hooks"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/" + login + "/properties/schema"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/" + login + "/rulesets"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/" + login
										+ "/code-security/configurations"
						)
				).willReturn(okJson("[]"))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/orgs/" + login
										+ "/secret-scanning/pattern-configurations"
						)
				).willReturn(okJson("""
						{"pattern_config_version": null,
						 "provider_pattern_overrides": [
						   {"token_type": "A", "default_setting": "enabled",
						    "setting": "not-set"}],
						 "custom_pattern_overrides": []}
						"""))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/" + login + "/teams"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/" + login + "/members"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo("/orgs/" + login + "/actions/runner-groups"))
						.willReturn(okJson("""
								{"runner_groups": []}
								"""))
		);
	}

	private static void stubOrgReposListing(String login, String... names) {
		StringBuilder body = new StringBuilder("[");
		for (int i = 0; i < names.length; i++) {
			if (i > 0) {
				body.append(",");
			}
			body.append(
					"""
							{"id": %d, "name": "%s", "archived": false, "visibility": "public"}
							"""
							.formatted(i + 1, names[i])
			);
		}
		body.append("]");
		stubFor(
				get(urlPathEqualTo("/orgs/" + login + "/repos"))
						.willReturn(okJson(body.toString()))
		);
	}

	/**
	 * Every field matches {@code config/drifty.pkl}'s {@code Repository}
	 * defaults except {@code has_discussions}, which is the one field this test
	 * expects to see exported.
	 */
	private static void stubRepositoryAtItsDefaultsExceptHasDiscussions(
			String owner,
			String repo
	) {
		stubFor(
				get(urlPathEqualTo("/repos/" + owner + "/" + repo)).willReturn(
						okJson(
								"""
										{
										  "id": 1,
										  "name": "%s",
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
										  "has_discussions": true,
										  "has_pages": false,
										  "allow_forking": true,
										  "web_commit_signoff_required": false,
										  "allow_squash_merge": true,
										  "allow_merge_commit": true,
										  "allow_rebase_merge": true,
										  "allow_auto_merge": false,
										  "delete_branch_on_merge": false,
										  "allow_update_branch": false,
										  "squash_merge_commit_title": "COMMIT_OR_PR_TITLE",
										  "squash_merge_commit_message": "COMMIT_MESSAGES",
										  "merge_commit_title": "MERGE_MESSAGE",
										  "merge_commit_message": "PR_TITLE",
										  "security_and_analysis": {
										    "secret_scanning": {"status": "enabled"},
										    "secret_scanning_push_protection": {"status": "enabled"},
										    "secret_scanning_non_provider_patterns": {"status": "disabled"},
										    "secret_scanning_validity_checks": {"status": "disabled"}
										  }
										}
										"""
										.formatted(repo)
						)
				)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/" + owner + "/" + repo
										+ "/vulnerability-alerts"
						)
				).willReturn(aResponse().withStatus(204))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/" + owner + "/" + repo
										+ "/automated-security-fixes"
						)
				).willReturn(okJson("""
						{"enabled": false}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/" + owner + "/" + repo
										+ "/immutable-releases"
						)
				).willReturn(okJson("""
						{"enabled": false, "enforced_by_owner": false}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/" + owner + "/" + repo
										+ "/private-vulnerability-reporting"
						)
				).willReturn(okJson("""
						{"enabled": false}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/" + owner + "/" + repo
										+ "/code-scanning/default-setup"
						)
				).willReturn(okJson("""
						{"state": "not-configured"}
						"""))
		);
		stubFor(GraphQlStub.atDefaults());
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/" + owner + "/" + repo
										+ "/actions/secrets"
						)
				).willReturn(okJson("""
						{"secrets": []}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/" + owner + "/" + repo
										+ "/agents/secrets"
						)
				).willReturn(okJson("""
						{"secrets": []}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/" + owner + "/" + repo
										+ "/agents/variables"
						)
				).willReturn(okJson("""
						{"variables": []}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/" + owner + "/" + repo
										+ "/codespaces/secrets"
						)
				).willReturn(okJson("""
						{"secrets": []}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/" + owner + "/" + repo
										+ "/dependabot/secrets"
						)
				).willReturn(okJson("""
						{"secrets": []}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/" + owner + "/" + repo
										+ "/actions/variables"
						)
				).willReturn(okJson("""
						{"variables": []}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/" + owner + "/" + repo + "/environments"
						)
				).willReturn(okJson("""
						{"environments": []}
						"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/" + owner + "/" + repo + "/hooks"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/" + owner + "/" + repo
										+ "/collaborators"
						)
				).willReturn(okJson("[]"))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/" + owner + "/" + repo
										+ "/properties/values"
						)
				).willReturn(okJson("[]"))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/" + owner + "/" + repo
										+ "/actions/permissions"
						)
				).willReturn(okJson("""
						{"enabled": true, "allowed_actions": "all",
						 "sha_pinning_required": false}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/" + owner + "/" + repo
										+ "/actions/permissions/fork-pr-contributor-approval"
						)
				).willReturn(okJson("""
						{"approval_policy": "first_time_contributors"}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/" + owner + "/" + repo
										+ "/actions/oidc/customization/sub"
						)
				).willReturn(okJson("""
						{"use_default": true, "use_immutable_subject": false}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/" + owner + "/" + repo
										+ "/actions/cache/retention-limit"
						)
				).willReturn(okJson("{\"max_cache_retention_days\": 7}"))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/" + owner + "/" + repo
										+ "/actions/cache/storage-limit"
						)
				).willReturn(okJson("{\"max_cache_size_gb\": 10}"))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/" + owner + "/" + repo
										+ "/interaction-limits/pulls/creation-cap"
						)
				).willReturn(
						okJson(
								"""
										{"enabled": false, "max_open_pull_requests": 1, "include_drafts": false}
										"""
						)
				)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/" + owner + "/" + repo
										+ "/interaction-limits/pulls/bypass-list"
						)
				).willReturn(okJson("""
						[]
						"""))
		);
		stubFor(
				get(urlPathEqualTo("/repos/" + owner + "/" + repo + "/keys"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/" + owner + "/" + repo
										+ "/copilot/code-review/settings"
						)
				).willReturn(
						okJson(
								"""
										{"review_effort": {"configured": null, "effective": "balanced"},
										 "available_review_efforts": ["adaptive", "lite", "balanced", "max"],
										 "severity_filter": "no_filter", "custom_instructions_enabled": true,
										 "mcp_enabled": true, "cross_repo_context_enabled": true}
										"""
						)
				)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/" + owner + "/" + repo
										+ "/code-quality/setup"
						)
				).willReturn(
						okJson(
								"""
										{"state": "not-configured", "languages": ["go"],
										 "updated_at": null, "schedule": null, "runner_type": "standard",
										 "runner_label": null, "ai_findings_option": "disabled"}
										"""
						)
				)
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/" + owner + "/" + repo
										+ "/code-scanning/ai-scan"
						)
				).willReturn(okJson("{\"pr_scan\": \"disabled\"}"))
		);
		stubFor(
				get(urlPathEqualTo("/repos/" + owner + "/" + repo + "/labels"))
						.willReturn(okJson("[]"))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/" + owner + "/" + repo + "/autolinks"
						)
				).willReturn(okJson("[]"))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/" + owner + "/" + repo
										+ "/actions/policies"
						)
				).willReturn(okJson("{\"total_count\": 0, \"policies\": []}"))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/" + owner + "/" + repo
										+ "/actions/permissions/artifact-and-log-retention"
						)
				).willReturn(okJson("""
						{"days": 90, "maximum_allowed_days": 90}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/" + owner + "/" + repo
										+ "/actions/permissions/workflow"
						)
				).willReturn(okJson("""
						{
						  "default_workflow_permissions": "read",
						  "can_approve_pull_request_reviews": false
						}
						"""))
		);
		stubFor(
				get(
						urlPathEqualTo(
								"/repos/" + owner + "/" + repo + "/rulesets"
						)
				).willReturn(okJson("[]"))
		);
		stubFor(
				get(urlPathEqualTo("/repos/" + owner + "/" + repo + "/pages"))
						.willReturn(aResponse().withStatus(404))
		);
	}

	@Test
	void theTokensOwnLoginIsExportedInAnyCase(
			WireMockRuntimeInfo wm,
			@TempDir Path dir
	) throws Exception {
		stubFor(
				get(urlPathEqualTo("/orgs/Token-Owner"))
						.willReturn(aResponse().withStatus(404))
		);
		stubFor(
				get(urlPathEqualTo("/user"))
						.willReturn(okJson("{\"login\": \"token-owner\"}"))
		);
		stubFor(get(urlPathEqualTo("/user/repos")).willReturn(okJson("[]")));
		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		Path out = dir.resolve("export.pkl");

		assertThat(
				ExportRunner.run(client, List.of("Token-Owner"), out, SCHEMA)
		).isZero();
		assertThat(out).content().contains("[\"Token-Owner\"]");
	}

}
