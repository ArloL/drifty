package io.github.arlol.githubcheck;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.ParameterizedTest;

import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;

class PklConfigLoaderTest {

	@Test
	void loadsExampleConfig() throws IOException {
		DriftyConfig config = PklConfigLoader
				.load(Path.of("config/example.pkl").toAbsolutePath());

		assertThat(config.organizations()).containsOnlyKeys("example-org");
		assertThat(config.users()).containsOnlyKeys("example-user");
		assertThat(config.allRepositories()).extracting(r -> r.name)
				.contains("example-service", "personal-site");
	}

	@Test
	void managedDefaultsToEverything() throws IOException {
		DriftyConfig config = PklConfigLoader
				.load(Path.of("config/example.pkl").toAbsolutePath());

		assertThat(config.allRepositories())
				.filteredOn(
						repo -> !"shared-with-another-team".equals(repo.name)
				)
				.allSatisfy(repo -> {
					assertThat(repo.managed.mode)
							.isEqualTo(Drifty.ManageMode.ALL_EXCEPT);
					assertThat(repo.managed.groups).isEmpty();
				});
	}

	@Test
	void load_readsOrganizationsAndUsers(@TempDir Path dir) throws Exception {
		Path config = dir.resolve("drifty.pkl");
		Files.writeString(
				config,
				"""
						amends "%s"

						organizations {
						  ["my-org"] {
						    repositories {
						      new { name = "repo-a" }
						    }
						  }
						}

						users {
						  ["ArloL"] {
						    repositories {
						      new { name = "drifty" }
						    }
						  }
						}
						""".formatted(
						Path.of("config/drifty.pkl").toAbsolutePath().toUri()
				)
		);

		DriftyConfig loaded = PklConfigLoader.load(config);

		assertThat(loaded.organizations()).containsOnlyKeys("my-org");
		assertThat(loaded.organizations().get("my-org").repositories)
				.extracting(r -> r.name)
				.containsExactly("repo-a");
		assertThat(loaded.users()).containsOnlyKeys("ArloL");
		assertThat(loaded.users().get("ArloL").repositories)
				.extracting(r -> r.name)
				.containsExactly("drifty");
	}

	/**
	 * Accounts and their repositories come back in declaration order. The maps
	 * used to be {@code Map.copyOf}, whose order is salted per JVM run, so the
	 * progress lines and the missing-secrets list came out differently on every
	 * run of one config. Four accounts each, in non-alphabetical order, so a
	 * salted or sorted map would not pass by luck.
	 */
	@Test
	void load_keepsAccountsInDeclarationOrder(@TempDir Path dir)
			throws Exception {
		Path config = dir.resolve("drifty.pkl");
		Files.writeString(
				config,
				"""
						amends "%s"

						organizations {
						  ["zeta"] { repositories { new { name = "z1" } } }
						  ["alpha"] { repositories { new { name = "a1" } } }
						  ["mike"] { repositories { new { name = "m1" } } }
						  ["bravo"] { repositories { new { name = "b1" } } }
						}

						users {
						  ["yankee"] { repositories { new { name = "y1" } } }
						  ["charlie"] { repositories { new { name = "c1" } } }
						  ["xray"] { repositories { new { name = "x1" } } }
						  ["delta"] { repositories { new { name = "d1" } } }
						}
						""".formatted(
						Path.of("config/drifty.pkl").toAbsolutePath().toUri()
				)
		);

		DriftyConfig loaded = PklConfigLoader.load(config);

		assertThat(loaded.organizations().keySet())
				.containsExactly("zeta", "alpha", "mike", "bravo");
		assertThat(loaded.users().keySet())
				.containsExactly("yankee", "charlie", "xray", "delta");
		// Organizations first, then users, each in declaration order.
		assertThat(loaded.allRepositories()).extracting(
				r -> r.name
		).containsExactly("z1", "a1", "m1", "b1", "y1", "c1", "x1", "d1");
	}

	@Test
	void unknownGroupName_failsToEvaluate(@TempDir Path tempDir)
			throws IOException {
		// A file: URI, not a plain path: on Windows an absolute path is
		// "D:\\a\\drifty\\config\\drifty.pkl", and Pkl rejects "\\a" as an
		// invalid escape before it ever reaches the group name under test.
		String schema = Path.of("config/drifty.pkl")
				.toAbsolutePath()
				.toUri()
				.toString();
		Path config = tempDir.resolve("drifty.pkl");
		Files.writeString(config, """
				amends "%s"

				users {
				  ["owner"] {
				    repositories {
				      new {
				        name = "repo"
				        managed { mode = "only"; groups { "not_a_group" } }
				      }
				    }
				  }
				}
				""".formatted(schema));

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining("not_a_group");
	}

	/** A path would never match: the config names the file alone. */
	@Test
	void aPathInDisabledWorkflows_failsToEvaluate(@TempDir Path tempDir)
			throws IOException {
		String schema = Path.of("config/drifty.pkl")
				.toAbsolutePath()
				.toUri()
				.toString();
		Path config = tempDir.resolve("drifty.pkl");
		Files.writeString(config, """
				amends "%s"

				users {
				  ["owner"] {
				    repositories {
				      new {
				        name = "repo"
				        disabledWorkflows { ".github/workflows/nightly.yaml" }
				      }
				    }
				  }
				}
				""".formatted(schema));

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining(".github/workflows/nightly.yaml");
	}

	/**
	 * The allow-list has an endpoint GitHub answers 409 on under any other
	 * {@code allowedActions}, an unset one included.
	 */
	@ParameterizedTest
	@ValueSource(
			strings = { "https://docs.example.com", "http://docs.example.com",
					"docs.example.com/guide", "docs.example.com/",
					"example.com:8080", "docs", ".", "docs example.com",
					" docs.example.com", "docs.example.com " }
	)
	void aPagesDomainThatIsNoDomain_failsToEvaluate(
			String cname,
			@TempDir Path tempDir
	) throws IOException {
		Path config = write(tempDir, pagesWithDomain(cname));

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining("Pages cname \"" + cname + "\"")
				.hasMessageContaining("Write the domain alone")
				.hasMessageContaining("docs.example.com");
	}

	@Test
	void anInternationalizedPagesDomain_namesTheFormToWrite(
			@TempDir Path tempDir
	) throws IOException {
		Path config = write(tempDir, pagesWithDomain("bücher.example.com"));

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining("bücher.example.com")
				.hasMessageContaining("cname")
				.hasMessageContaining("Punycode")
				.hasMessageContaining("xn--");
	}

	@ParameterizedTest
	@ValueSource(
			strings = { "", "example.com", "Docs.example.com.",
					"xn--bcher-kva.example.com" }
	)
	void aPagesDomainMayBeEmptyOrEndInADot(String cname, @TempDir Path tempDir)
			throws IOException {
		Path config = write(tempDir, pagesWithDomain(cname));

		assertThat(
				PklConfigLoader.load(config).users().get("owner").repositories
						.getFirst().pages.cname
		).isEqualTo(cname);
	}

	private static String pagesWithDomain(String cname) {
		return """
				users {
				  ["owner"] {
				    repositories {
				      new {
				        name = "repo"
				        pages = new Pages { cname = "%s" }
				      }
				    }
				  }
				}
				""".formatted(cname);
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "allowedActions = \"all\"" })
	void selectedActionsWithoutSelected_failsToEvaluate(
			String allowedActions,
			@TempDir Path tempDir
	) throws IOException {
		Path config = write(tempDir, """
				users {
				  ["owner"] {
				    repositories {
				      new {
				        name = "repo"
				        actionsPermissions {
				          %s
				          selectedActions { patternsAllowed { "acme/*" } }
				        }
				      }
				    }
				  }
				}
				""".formatted(allowedActions));

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining("allowedActions == \"selected\"");
	}

	/** The order is what the claim is made of. */
	@Test
	void anOidcSubjectClaimKeepsItsOrder(@TempDir Path tempDir)
			throws IOException {
		var repositories = PklConfigLoader.load(repository(tempDir, """
				oidcSubjectClaim {
				  useDefault = false
				  includeClaimKeys { "repo"; "context"; "actor" }
				}
				""")).users().get("owner").repositories;

		var claim = repositories.getFirst().oidcSubjectClaim;
		assertThat(claim.useDefault).isFalse();
		assertThat(claim.includeClaimKeys)
				.containsExactly("repo", "context", "actor");
		assertThat(claim.useImmutableSubject).isNull();
	}

	@ParameterizedTest
	@CsvSource(
		{ "'includeClaimKeys { \"repo\" }',useDefault == false",
				"'useDefault = true; includeClaimKeys { \"repo\" }',useDefault == false",
				"'useDefault = false; includeClaimKeys {}',!isEmpty",
				"'useDefault = false; includeClaimKeys { \"repo\"; \"repo\" }',isDistinct",
				"'useDefault = false; includeClaimKeys { \"a b\" }',matches" }
	)
	void anOidcSubjectClaimGitHubWouldIgnoreOrRefuseFailsToEvaluate(
			String fields,
			String constraint,
			@TempDir Path tempDir
	) throws IOException {
		Path config = repository(
				tempDir,
				"oidcSubjectClaim { " + fields + " }"
		);

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining(constraint);
	}

	@ParameterizedTest
	@CsvSource(
		{ "'actionsCache { retentionDays = 91 }',90",
				"'visibility = \"private\"; actionsCache { retentionDays = 366 }',365",
				"'actionsCache { retentionDays = 0 }',365",
				"'actionsCache { maxSizeGb = 10001 }',10000" }
	)
	void anActionsCacheBeyondWhatGitHubOffersFailsToEvaluate(
			String fields,
			String limit,
			@TempDir Path tempDir
	) throws IOException {
		Path config = repository(tempDir, fields);

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining(limit);
	}

	/** A private repository may keep its caches longer than a public one. */
	@ParameterizedTest
	@CsvSource(
		{ "'visibility = \"private\"; actionsCache { retentionDays = 365 }',365",
				"'actionsCache { retentionDays = 90 }',90",
				"'actionsCache { maxSizeGb = 20 }',",
				"'visibility = \"public\"'," }
	)
	void anActionsCacheLoads(
			String fields,
			Long retentionDays,
			@TempDir Path tempDir
	) throws IOException {
		assertThat(
				PklConfigLoader.load(repository(tempDir, fields))
						.users()
						.get("owner").repositories
						.getFirst().actionsCache.retentionDays
		).isEqualTo(retentionDays);
	}

	@ParameterizedTest
	@CsvSource(
		{ "enabled = true,maxOpenPullRequests != null",
				"'enabled = true; maxOpenPullRequests = 1001',1000",
				"'bypassUsers { \"octocat\"; \"octocat\" }',isDistinct",
				"'bypassUsers { \"Octocat\"; \"octocat\" }','Exempt user names \"Octocat\", \"octocat\" differ only in case'" }
	)
	void aPullRequestLimitGitHubWouldRefuseFailsToEvaluate(
			String fields,
			String constraint,
			@TempDir Path tempDir
	) throws IOException {
		Path config = repository(
				tempDir,
				"pullRequestLimit { " + fields + " }"
		);

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining(constraint);
	}

	@Test
	void aPullRequestLimitLoads(@TempDir Path tempDir) throws IOException {
		var limit = PklConfigLoader.load(repository(tempDir, """
				pullRequestLimit {
				  enabled = false
				  bypassUsers { "octocat" }
				}
				""")).users().get("owner").repositories
				.getFirst().pullRequestLimit;

		assertThat(limit.enabled).isFalse();
		assertThat(limit.maxOpenPullRequests).isNull();
		assertThat(limit.includeDrafts).isNull();
		assertThat(limit.bypassUsers).containsExactly("octocat");
	}

	@Test
	void aCodeQualityRunnerLabelNeedsALabeledRunner(@TempDir Path tempDir)
			throws IOException {
		Path labeled = repository(
				tempDir,
				"codeQuality { runnerType = \"labeled\"; runnerLabel = \"quality\" }"
		);
		assertThat(
				PklConfigLoader.load(labeled).users().get("owner").repositories
						.getFirst().codeQuality.runnerLabel
		).isEqualTo("quality");

		Path standard = repository(
				tempDir,
				"codeQuality { enabled = true; runnerLabel = \"quality\" }"
		);
		assertThatThrownBy(() -> PklConfigLoader.load(standard))
				.hasMessageContaining("runnerLabel");
	}

	private static Path repository(Path dir, String fields) throws IOException {
		return write(dir, """
				users {
				  ["owner"] {
				    repositories {
				      new {
				        name = "repo"
				        %s
				      }
				    }
				  }
				}
				""".formatted(fields));
	}

	/** SPEC.md's example, as an adopter would write it. */
	@Test
	void autolinksLoadAndAreUnsetWithoutADeclaration(@TempDir Path tempDir)
			throws IOException {
		Path config = write(
				tempDir,
				"""
						local teamRepo: Repository = new {
						  autolinks {
						    ["JIRA-"] { urlTemplate = "https://jira.example.com/browse/JIRA-<num>" }
						  }
						}

						users {
						  ["owner"] {
						    repositories {
						      new { name = "plain" }
						      new { name = "none"; autolinks {} }
						      (teamRepo) { name = "shared" }
						      (teamRepo) {
						        name = "more"
						        autolinks {
						          ["BUG-"] {
						            urlTemplate = "https://bugs.example.com/<num>"
						            alphanumeric = false
						          }
						        }
						      }
						    }
						  }
						}
						"""
		);

		var repositories = PklConfigLoader.load(config)
				.users()
				.get("owner").repositories;

		assertThat(repositories.get(0).autolinks).isNull();
		assertThat(repositories.get(1).autolinks).isEmpty();
		assertThat(repositories.get(2).autolinks).containsOnlyKeys("JIRA-");
		var more = repositories.get(3).autolinks;
		assertThat(more).containsOnlyKeys("JIRA-", "BUG-");
		assertThat(more.get("JIRA-").alphanumeric).isTrue();
		assertThat(more.get("BUG-").alphanumeric).isFalse();
	}

	/** What SPEC.md says of a repository that amends a template. */
	@Test
	void aRepositoryKeepsEmptiesOrDropsItsTemplatesAutolinks(
			@TempDir Path tempDir
	) throws IOException {
		Path config = write(
				tempDir,
				"""
						local teamRepo: Repository = new {
						  autolinks {
						    ["JIRA-"] { urlTemplate = "https://jira.example.com/browse/JIRA-<num>" }
						  }
						}

						users {
						  ["owner"] {
						    repositories {
						      (teamRepo) { name = "keeps"; autolinks {} }
						      (teamRepo) { name = "empties"; autolinks = new {} }
						      (teamRepo) { name = "drops"; autolinks = null }
						    }
						  }
						}
						"""
		);

		var repositories = PklConfigLoader.load(config)
				.users()
				.get("owner").repositories;

		assertThat(repositories.get(0).autolinks).containsOnlyKeys("JIRA-");
		assertThat(repositories.get(1).autolinks).isEmpty();
		assertThat(repositories.get(2).autolinks).isNull();
	}

	@Test
	void anAutolinkWithoutItsVariableFailsToEvaluate(@TempDir Path tempDir)
			throws IOException {
		assertThatThrownBy(
				() -> PklConfigLoader.load(
						autolinks(
								tempDir,
								"[\"JIRA-\"] { urlTemplate = \"https://jira.example.com/\" }"
						)
				)
		).hasMessageContaining("contains(\"<num>\")");
	}

	/** GitHub's own example of what it does not allow. */
	@Test
	void autolinkPrefixesThatOverlapFailToEvaluate(@TempDir Path tempDir)
			throws IOException {
		assertThatThrownBy(() -> PklConfigLoader.load(autolinks(tempDir, """
				["TICKET"] { urlTemplate = "https://a.example.com/<num>" }
				["TICK"] { urlTemplate = "https://b.example.com/<num>" }
				""")))
				.hasMessageContaining(
						"Autolink prefixes \"TICK\" and \"TICKET\" overlap"
				)
				.hasMessageContaining(
						"remove one entry: drifty then leaves that link alone"
				);
	}

	/** GitHub goes by the prefix alone, whatever its case or kind. */
	@ParameterizedTest
	@ValueSource(strings = { "JIRA-X-", "jira-", "Jira-Y" })
	void aNumericPrefixOverlapsInAnyCase(String other, @TempDir Path tempDir)
			throws IOException {
		assertThatThrownBy(() -> PklConfigLoader.load(autolinks(tempDir, """
				["JIRA-"] {
				  urlTemplate = "https://a.example.com/<num>"
				  alphanumeric = false
				}
				["%s"] { urlTemplate = "https://b.example.com/<num>" }
				""".formatted(other)))).hasMessageContaining("overlap");
	}

	@Test
	void anAutolinkPrefixThatEndsInADigitFailsToEvaluate(@TempDir Path tempDir)
			throws IOException {
		assertThatThrownBy(() -> PklConfigLoader.load(autolinks(tempDir, """
				["TICK2"] { urlTemplate = "https://a.example.com/<num>" }
				"""))).hasMessageContaining("\"TICK2\" ends in a digit")
				.hasMessageContaining(
						"remove the entry: drifty then leaves that link alone"
				);
	}

	/** A repository that switches off what its template declares. */
	@Test
	void whatIsOnBesideForkWorkflowsThatAreOffLoads(@TempDir Path tempDir)
			throws IOException {
		var config = PklConfigLoader.load(write(tempDir, """
				local shared: Repository = new {
				  name = "template"
				  privateForkPullRequestWorkflows {
				    runWorkflows = true
				    requireApproval = true
				  }
				}
				users {
				  ["owner"] {
				    repositories {
				      (shared) {
				        name = "repo"
				        privateForkPullRequestWorkflows { runWorkflows = false }
				      }
				    }
				  }
				}
				"""));

		var forks = config.users().get("owner").repositories
				.getFirst().privateForkPullRequestWorkflows;
		assertThat(forks.runWorkflows).isFalse();
		assertThat(forks.requireApproval).isTrue();
	}

	@ParameterizedTest
	@ValueSource(
			strings = { "aiScan { pullRequests = true }",
					"aiScan { repository = true }",
					"aiScan { scheduled = true }" }
	)
	void anAiScanTheOrganizationSwitchesOffFailsToEvaluate(
			String declared,
			@TempDir Path tempDir
	) throws IOException {
		String config = """
				organizations {
				  ["acme"] {
				    aiScan { pullRequests = false; repositories = false }
				    repositories { new { name = "repo"; %s } }
				    %s
				  }
				}
				""";

		assertThatThrownBy(
				() -> PklConfigLoader
						.load(write(tempDir, config.formatted(declared, "")))
		).hasMessageContaining("the aiScan of \"repo\" switches on");
		PklConfigLoader.load(
				write(
						tempDir,
						config.formatted(
								declared,
								"managed { groups { \"org_ai_scan\" } }"
						)
				)
		);
		PklConfigLoader.load(
				write(
						tempDir,
						config.formatted(declared + "; archived = true", "")
				)
		);
	}

	@Test
	void aWeeklyAiScanWithoutTheScanItRepeatsFailsToEvaluate(
			@TempDir Path tempDir
	) throws IOException {
		Path config = repository(
				tempDir,
				"aiScan { repository = false; scheduled = true }"
		);

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining("scheduled");
	}

	@Test
	void rulesetsThatDifferOnlyInCaseFailToEvaluate(@TempDir Path tempDir)
			throws IOException {
		Path config = repository(tempDir, """
				rulesets { ["main"] {}; ["Main"] {} }
				""");

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining("differ only in case");
	}

	/** SPEC.md's example, as an adopter would write it. */
	@Test
	void scanOptionsLoadAndAreUnsetWithoutADeclaration(@TempDir Path tempDir)
			throws IOException {
		var repositories = PklConfigLoader.load(write(tempDir, """
				users {
				  ["owner"] {
				    repositories {
				      new {
				        name = "service"
				        codeScanningDefaultSetup = true
				        codeScanningDefaultSetupOptions {
				          querySuite = "extended"
				          threatModel = "remote_and_local"
				          runnerType = "labeled"
				          runnerLabel = "codeql"
				        }
				      }
				      new { name = "other" }
				    }
				  }
				}
				""")).users().get("owner").repositories;

		var declared = repositories.getFirst().codeScanningDefaultSetupOptions;
		assertThat(declared.querySuite)
				.isEqualTo(Drifty.CodeScanningQuerySuite.EXTENDED);
		assertThat(declared.runnerLabel).isEqualTo("codeql");
		var unset = repositories.getLast().codeScanningDefaultSetupOptions;
		assertThat(unset.querySuite).isNull();
		assertThat(unset.threatModel).isNull();
		assertThat(unset.runnerType).isNull();
		assertThat(unset.runnerLabel).isNull();
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "runnerType = \"standard\"" })
	void aRunnerLabelNeedsTheLabeledRunnerType(
			String type,
			@TempDir Path tempDir
	) throws IOException {
		Path config = write(tempDir, """
				users {
				  ["owner"] {
				    repositories {
				      new {
				        name = "repo"
				        codeScanningDefaultSetupOptions {
				          %s
				          runnerLabel = "codeql"
				        }
				      }
				    }
				  }
				}
				""".formatted(type));

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining("runnerType == \"labeled\"");
	}

	/** SPEC.md's example, as an adopter would write it. */
	@Test
	void aBypassReviewerIsAlwaysUnlessSaidOtherwise(@TempDir Path tempDir)
			throws IOException {
		var reviewers = PklConfigLoader
				.load(
						write(
								tempDir,
								"""
										users {
										  ["owner"] {
										    repositories {
										      new {
										        name = "service"
										        secretScanningDelegatedBypass = true
										        secretScanningDelegatedBypassReviewers {
										          new { reviewerId = 7; reviewerType = "TEAM" }
										          new { reviewerId = 9; reviewerType = "ROLE"; mode = "EXEMPT" }
										        }
										      }
										    }
										  }
										}
										"""
						)
				)
				.users()
				.get("owner").repositories
				.getFirst().secretScanningDelegatedBypassReviewers;

		assertThat(reviewers).extracting(reviewer -> reviewer.mode)
				.containsExactly(
						Drifty.SecretScanningBypassReviewerMode.ALWAYS,
						Drifty.SecretScanningBypassReviewerMode.EXEMPT
				);
	}

	private static Path orgSettings(Path dir, String settings)
			throws IOException {
		return write(
				dir,
				"organizations { [\"acme\"] { " + settings + " } }\n"
		);
	}

	@ParameterizedTest
	@CsvSource(
			delimiter = '|',
			textBlock = """
					amount = 1; stopsUsage = true | either product or sku
					product = "a"; sku = "b"; amount = 1; stopsUsage = true | either product or sku
					sku = "ai_credits"; amount = 1; stopsUsage = true | as its product
					product = "actions"; scope = "repository"; amount = 1; stopsUsage = true | needs a repository
					product = "actions"; repository = "web"; amount = 1; stopsUsage = true | needs a repository
					product = "ai_credits"; scope = "user"; amount = 1; stopsUsage = true | needs a user
					product = "actions"; scope = "multi_user_customer"; amount = 1; stopsUsage = true | can only be for
					product = "ai_credits"; scope = "user"; user = "mona"; alerts = true; amount = 1; stopsUsage = true | cannot have alerts
					product = "actions"; alertRecipients { "mona" }; amount = 1; stopsUsage = true | needs alerts
					product = "actions"; amount = -1; stopsUsage = true | amount
					product = "actions"; amount = 1; stopsUsage = true }; new { product = "Actions"; amount = 2; stopsUsage = true | two budgets for
					"""
	)
	void aBudgetGitHubWouldRefuseDoesNotLoad(
			String budget,
			String reason,
			@TempDir Path tempDir
	) throws IOException {
		Path config = orgSettings(
				tempDir,
				"budgets { new { " + budget + " } }"
		);

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining(reason);
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			a b | image = "x" | must be 1 to 64
			big | image = "x"; imageVersion = "1" | needs an imageVersion
			big | image = "3"; imageSource = "custom" | needs an imageVersion
			""")
	void aLargerRunnerGitHubWouldRefuseDoesNotLoad(
			String name,
			String image,
			String reason,
			@TempDir Path tempDir
	) throws IOException {
		Path config = orgSettings(
				tempDir,
				"largerRunners { [\"" + name + "\"] { " + image
						+ "; size = \"8-core\"; group = \"Default\"; maximumRunners = 1 } }"
		);

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining(reason);
	}

	private static Path autolinks(Path dir, String entries) throws IOException {
		return write(dir, """
				users {
				  ["owner"] {
				    repositories {
				      new {
				        name = "repo"
				        autolinks {
				          %s
				        }
				      }
				    }
				  }
				}
				""".formatted(entries));
	}

	private static Path orgActionsPolicies(Path dir, String members)
			throws IOException {
		return write(dir, """
				organizations {
				  ["acme"] {
				    %s
				    repositories {
				      new { name = "Web" }
				      new { name = "vault"; visibility = "private" }
				    }
				  }
				}
				""".formatted(members));
	}

	private static final String ORG_BLOCK = "[\"block\"] { allowedEvents { \"push\" }; repositoryNameInclude { \"~ALL\" } }; ";
	private static final String TEST = "enforcement = \"evaluate\"; allowedEvents { \"push\" }; ";

	@ParameterizedTest
	@ValueSource(
			strings = { "", ORG_BLOCK,
					"[\"a\"] { requireLockfile = true; repositoryNameInclude { \"Web\" } }",
					"[\"a\"] { allowedActors { new { actorId = 5; actorType = \"RepositoryRole\" } }; repositories { \"web\" } }",
					"[\"a\"] { enforcement = \"disabled\"; allowedEvents { \"push\" }; repositoryNameInclude { \"~ALL\" } }",
					ORG_BLOCK + "[\"a\"] { " + TEST
							+ "repositoryNameInclude { \"Web\" } }",
					"[\"a\"] { " + TEST + "repositories { \"vault\" } }",
					"[\"a\"] { " + TEST
							+ "repositoryPropertyInclude { new { name = \"visibility\"; propertyValues { \"private\" }; source = \"system\" } } }" }
	)
	void orgActionsPoliciesThatKeepTheBlockLoad(
			String policies,
			@TempDir Path tempDir
	) throws IOException {
		assertThat(
				PklConfigLoader
						.load(
								orgActionsPolicies(
										tempDir,
										"actionsPolicies { " + policies + " }"
								)
						)
						.organizations()
						.get("acme").actionsPolicies
		).isNotNull();
	}

	/** Each opens {@code pull_request_target} in a public repository. */
	@ParameterizedTest
	@ValueSource(
			strings = {
					"[\"a\"] { " + TEST
							+ "repositoryNameInclude { \"~ALL\" } }",
					"[\"a\"] { " + TEST
							+ "repositories { \"vault\"; \"Web\" } }",
					"[\"a\"] { allowedEvents { \"push\" }; includeWorkflows { \".github/workflows/a.yaml\" }; repositoryNameInclude { \"~ALL\" } }",
					"[\"a\"] { " + TEST
							+ "repositoryNameInclude { \"~ALL\" } }; [\"b\"] { allowedEvents { \"push\" }; repositoryNameInclude { \"~ALL\" }; repositoryNameExclude { \"docs\" } }",
					"[\"a\"] { " + TEST
							+ "repositoryPropertyInclude { new { name = \"visibility\"; propertyValues { \"public\" }; source = \"system\" } } }" }
	)
	void orgActionsPoliciesThatOpenPullRequestTargetNeedAcceptance(
			String policies,
			@TempDir Path tempDir
	) throws IOException {
		String declared = "actionsPolicies { " + policies + " }";
		Path refused = orgActionsPolicies(tempDir, declared);
		assertThatThrownBy(() -> PklConfigLoader.load(refused))
				.hasMessageContaining("pull_request_target");

		assertThat(
				PklConfigLoader.load(
						orgActionsPolicies(
								tempDir,
								"allowUnguardedPullRequestTarget = true; "
										+ declared
						)
				).organizations()
		).hasSize(1);
	}

	@ParameterizedTest
	@ValueSource(
			strings = { "repositoryNameInclude { \"~ALL\" }",
					"requireLockfile = true",
					"requireLockfile = true; repositories { \"Web\" }; repositoryNameInclude { \"~ALL\" }",
					"requireLockfile = true; repositoryNameInclude { \"acme/Web\" }",
					"requireLockfile = true; repositoryNameInclude { \"web\" }",
					"requireLockfile = true; repositoryNameInclude { \"~ALL\" }; repositoryNameExclude { \"~ALL\" }",
					"allowedActors {}; repositoryNameInclude { \"~ALL\" }",
					"requireLockfile = true; includeWorkflows { \"ci.yaml\" }; repositoryNameInclude { \"~ALL\" }" }
	)
	void anOrgActionsPolicyWithoutEffectIsRefused(
			String policy,
			@TempDir Path tempDir
	) throws IOException {
		Path config = orgActionsPolicies(
				tempDir,
				"actionsPolicies { [\"a\"] { " + policy + " } }"
		);

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.isInstanceOf(Exception.class);
	}

	private static Path actionsPolicies(Path dir, String members)
			throws IOException {
		return write(dir, """
				users {
				  ["owner"] {
				    repositories {
				      new {
				        name = "repo"
				        %s
				      }
				    }
				  }
				}
				""".formatted(members));
	}

	/** SPEC.md's example, as an adopter would write it. */
	@Test
	void actionsPoliciesLoad(@TempDir Path tempDir) throws IOException {
		var repository = PklConfigLoader.load(actionsPolicies(tempDir, """
				actionsPolicies {
				  ["everyday events"] {
				    allowedEvents { "push"; "pull_request"; "schedule" }
				    excludeWorkflows { ".github/workflows/release.yaml" }
				  }
				  ["releases by hand"] {
				    allowedEvents { "workflow_dispatch" }
				    includeWorkflows { ".github/workflows/release.yaml" }
				  }
				}
				""")).users().get("owner").repositories.getFirst();

		assertThat(repository.actionsPolicies.get("everyday events")).isEqualTo(
				Desired.actionsPolicy()
						.withAllowedEvents(
								List.of(
										Drifty.ActionsPolicyEvent.PUSH,
										Drifty.ActionsPolicyEvent.PULL_REQUEST,
										Drifty.ActionsPolicyEvent.SCHEDULE
								)
						)
						.withExcludeWorkflows(
								List.of(".github/workflows/release.yaml")
						)
		);
		assertThat(repository.allowUnguardedPullRequestTarget).isFalse();
		assertThat(
				PklConfigLoader.load(actionsPolicies(tempDir, ""))
						.users()
						.get("owner").repositories.getFirst().actionsPolicies
		).isNull();
	}

	@ParameterizedTest
	@ValueSource(
			strings = {
					// Unset, so nothing is written
					"", "actionsPolicies {}",
					"actionsPolicies { [\"a\"] { requireLockfile = true } }",
					"actionsPolicies { [\"a\"] { allowedEvents { \"push\" } } }",
					// SPEC.md's exception for one workflow
					"actionsPolicies { [\"all\"] { allowedEvents { \"push\" }; excludeWorkflows { \".github/workflows/label.yaml\" } }; [\"labels\"] { allowedEvents { \"pull_request_target\" }; includeWorkflows { \".github/workflows/label.yaml\" } } }",
					"actionsPolicies { [\"a\"] { requireLockfile = true; includeWorkflows { \".github/workflows/[ab]?.yaml\" } } }",
					"visibility = \"private\"; actionsPolicies { [\"a\"] { enforcement = \"evaluate\"; allowedEvents { \"push\" } } }",
					"visibility = \"internal\"; actionsPolicies { [\"a\"] { enforcement = \"evaluate\"; allowedEvents { \"push\" } } }",
					"allowUnguardedPullRequestTarget = true; actionsPolicies { [\"a\"] { enforcement = \"evaluate\"; allowedEvents { \"push\" } } }" }
	)
	void theseActionsPoliciesLoad(String members, @TempDir Path tempDir)
			throws IOException {
		assertThat(PklConfigLoader.load(actionsPolicies(tempDir, members)))
				.isNotNull();
	}

	/** Each opens {@code pull_request_target} for a workflow. */
	@ParameterizedTest
	@ValueSource(
			strings = {
					"[\"a\"] { enforcement = \"evaluate\"; allowedEvents { \"push\" } }",
					"[\"a\"] { enforcement = \"disabled\"; allowedEvents { \"push\" } }",
					"[\"a\"] { allowedEvents { \"push\" }; includeWorkflows { \".github/workflows/a.yaml\" } }",
					"[\"a\"] { allowedEvents { \"push\" }; excludeWorkflows { \".github/workflows/a.yaml\" } }",
					"[\"a\"] { requireLockfile = true }; [\"b\"] { enforcement = \"evaluate\"; allowedEvents { \"push\" } }",
					// The excluded path has a policy, but none that blocks it
					"[\"a\"] { allowedEvents { \"push\" }; excludeWorkflows { \".github/workflows/a.yaml\" } }; [\"b\"] { enforcement = \"disabled\"; allowedEvents { \"push\" }; includeWorkflows { \".github/workflows/a.yaml\" } }",
					"[\"a\"] { allowedEvents { \"push\" }; excludeWorkflows { \".github/workflows/a.yaml\" } }; [\"b\"] { allowedEvents { \"push\" }; includeWorkflows { \".github/workflows/a.yaml\" }; excludeWorkflows { \".github/workflows/a.*\" } }" }
	)
	void aPolicyThatLiftsGitHubsBlockIsRefusedWithoutOne(
			String policies,
			@TempDir Path tempDir
	) throws IOException {
		assertThatThrownBy(
				() -> PklConfigLoader.load(
						actionsPolicies(
								tempDir,
								"actionsPolicies { " + policies + " }"
						)
				)
		).hasMessageContaining("pull_request_target")
				.hasMessageContaining("allowUnguardedPullRequestTarget");
	}

	@ParameterizedTest
	@ValueSource(
			strings = { "[\"a\"] {}", "[\"a\"] { allowedEvents {} }",
					"[\"a\"] { allowedEvents { \"moon\" } }",
					"[\" a\"] { requireLockfile = true }",
					"[\"\"] { requireLockfile = true }",
					"[\"a\"] { requireLockfile = true }; [\"A\"] { requireLockfile = true }",
					"[\"a\"] { requireLockfile = true; includeWorkflows { \"ci.yaml\" } }",
					"[\"a\"] { requireLockfile = true; excludeWorkflows { \"~ALL\" } }",
					"[\"a\"] { requireLockfile = true; includeWorkflows { \".github/workflows/{a,b}.yaml\" } }",
					"[\"a\"] { requireLockfile = true; includeWorkflows { \".github/workflows/{a,b}*\" } }" }
	)
	void whatGitHubRefusesOrIgnoresFailsToEvaluate(
			String policies,
			@TempDir Path tempDir
	) throws IOException {
		assertThatThrownBy(
				() -> PklConfigLoader.load(
						actionsPolicies(
								tempDir,
								"actionsPolicies { " + policies + " }"
						)
				)
		).isInstanceOf(RuntimeException.class);
	}

	/** SPEC.md's example, as an adopter would write it. */
	@Test
	void labelsLoadAndAreUnsetWithoutADeclaration(@TempDir Path tempDir)
			throws IOException {
		Path config = write(
				tempDir,
				"""
						local teamRepo: Repository = new {
						  labels {
						    ["bug"] { color = "d73a4a"; description = "Something isn't working" }
						    ["needs triage"] {}
						  }
						}

						users {
						  ["owner"] {
						    repositories {
						      new { name = "plain" }
						      (teamRepo) {
						        name = "website"
						        labels {
						          ["area/design"] { color = "#C5DEF5" }
						          ["bug"] { description = "" }
						        }
						      }
						    }
						  }
						}
						"""
		);

		var repositories = PklConfigLoader.load(config)
				.users()
				.get("owner").repositories;

		assertThat(repositories.get(0).labels).isNull();
		var labels = repositories.get(1).labels;
		assertThat(labels)
				.containsOnlyKeys("bug", "needs triage", "area/design");
		assertThat(labels.get("bug").color).isEqualTo("d73a4a");
		assertThat(labels.get("bug").description).isEmpty();
		assertThat(labels.get("needs triage")).isEqualTo(Desired.label());
		assertThat(labels.get("area/design").color).isEqualTo("#C5DEF5");
	}

	@ParameterizedTest
	@ValueSource(
			strings = { "color = \"red\"", "color = \"fff\"",
					"color = \"##d73a4\"", "color = \"d73a4a0\"" }
	)
	void aLabelColorThatIsNotSixDigitsFailsToEvaluate(
			String color,
			@TempDir Path tempDir
	) throws IOException {
		Path config = labels(tempDir, "[\"bug\"] { " + color + " }");

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining("[0-9a-fA-F]{6}");
	}

	/** GitHub counts characters, and an emoji is one. */
	@Test
	void aLabelDescriptionHasAtMostAHundredCharacters(@TempDir Path tempDir)
			throws IOException {
		String entry = "[\"bug\"] { description = \"%s\" }";
		String longest = "\uD83D\uDC1B".repeat(100);

		assertThat(
				PklConfigLoader.load(labels(tempDir, entry.formatted(longest)))
						.allRepositories()
		).hasSize(1);
		Path tooLong = labels(tempDir, entry.formatted(longest + "a"));
		assertThatThrownBy(() -> PklConfigLoader.load(tooLong))
				.hasMessageContaining("length <= 100");
	}

	@Test
	void labelNamesThatDifferOnlyInCaseFailToEvaluate(@TempDir Path tempDir)
			throws IOException {
		Path config = labels(tempDir, "[\"bug\"] {}\n[\"Bug\"] {}");

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining(
						"Label names \"bug\", \"Bug\" differ only in case"
				);
	}

	@Test
	void aTurkishIIsNoOtherCaseOfALabelName(@TempDir Path tempDir)
			throws IOException {
		Path config = labels(tempDir, "[\"hazir\"] {}\n[\"hazır\"] {}");

		assertThat(PklConfigLoader.load(config).allRepositories()).hasSize(1);
	}

	@ParameterizedTest
	@ValueSource(strings = { "", " ", " bug", "bug " })
	void aLabelNameThatIsEmptyOrPaddedFailsToEvaluate(
			String name,
			@TempDir Path tempDir
	) throws IOException {
		Path config = labels(tempDir, "[\"" + name + "\"] {}");

		assertThatThrownBy(
				() -> PklConfigLoader.load(config)
		).hasMessageContaining(
				"Label name \"" + name
						+ "\" must not be empty or have a space at either end"
		);
	}

	private static Path labels(Path dir, String entries) throws IOException {
		return write(dir, """
				users {
				  ["owner"] {
				    repositories {
				      new {
				        name = "repo"
				        labels {
				          %s
				        }
				      }
				    }
				  }
				}
				""".formatted(entries));
	}

	/** SPEC.md's example, as an adopter would write it. */
	@Test
	void deployKeysLoadAndAreUnsetWithoutADeclaration(@TempDir Path tempDir)
			throws IOException {
		Path config = write(tempDir, """
				users {
				  ["owner"] {
				    repositories {
				      new { name = "plain" }
				      new { name = "none"; deployKeys {} }
				      new {
				        name = "service"
				        deployKeys {
				          new {
				            title = "production server"
				            key = "%s ops@example.com"
				          }
				          new {
				            title = "release job"
				            key = "\\tecdsa-sha2-nistp256  AAAAE2Vj\\n"
				            readOnly = false
				          }
				        }
				      }
				    }
				  }
				}
				""".formatted(PUBLIC_KEY));

		var repositories = PklConfigLoader.load(config)
				.users()
				.get("owner").repositories;

		assertThat(repositories.get(0).deployKeys).isNull();
		assertThat(repositories.get(1).deployKeys).isEmpty();
		assertThat(repositories.get(2).deployKeys)
				.extracting(key -> key.title, key -> key.readOnly)
				.containsExactly(
						tuple("production server", true),
						tuple("release job", false)
				);
	}

	/**
	 * Pkl quotes the line an error is about, and with it a key somebody pasted
	 * there.
	 */
	@ParameterizedTest
	@ValueSource(
			strings = {
					"new { title = \"ci\"; key = \"-----BEGIN OPENSSH PRIVATE KEY-----\\nSENSITIVE\" }",
					"new { key = #\"-----BEGIN RSA PRIVATE KEY----- SENSITIVE\"#; title = \"ci\" }",
					"""
							new {
							  title = "ci"
							  key = \"\"\"
							    -----BEGIN PRIVATE KEY-----
							    SENSITIVE
							    \"\"\"
							}
							""",
					"new { title = \"ci\"; key = \"PuTTY-User-Key-File-3: SENSITIVE\" }" }
	)
	void aPrivateKeyIsRefusedAndNotShown(String entry, @TempDir Path tempDir) {
		assertThatThrownBy(
				() -> PklConfigLoader.load(deployKeys(tempDir, entry))
		).hasMessageContaining("Deploy key \"ci\" has a PRIVATE key")
				.satisfies(
						thrown -> assertThat(stackTrace(thrown))
								.doesNotContain("SENSITIVE")
				);
	}

	/** The body of a private key without its header, for one. */
	@ParameterizedTest
	@ValueSource(
			strings = { "", "SENSITIVE", "b3BlbnNzaC1rZXktdjEAAAAASENSITIVE",
					"ssh-ed25519", "ssh-ed25519 SENSITIVE",
					"ssh-ed25519 AAAAC3NzaSENSITIVE",
					"ssh-ed25519 AAAAC3Nz\\nssh-rsa AAAAC3NzSENSITIVE",
					"AAAAC3NzaC1lSENSITIVE===" }
	)
	void anythingElseThanAPublicKeyIsRefusedAndNotShown(
			String key,
			@TempDir Path tempDir
	) {
		assertThatThrownBy(
				() -> PklConfigLoader
						.load(
								deployKeys(
										tempDir,
										"new { title = \"ci\"; key = \"" + key
												+ "\" }"
								)
						)
		).hasMessageContaining("Deploy key \"ci\" has no SSH public key")
				.satisfies(
						thrown -> assertThat(stackTrace(thrown))
								.doesNotContain("SENSITIVE")
				);
	}

	@Test
	void oneKeyUnderTwoTitlesIsRefused(@TempDir Path tempDir) {
		assertThatThrownBy(() -> PklConfigLoader.load(deployKeys(tempDir, """
				new { title = "one"; key = "%1$s" }
				new { title = "two"; key = "%1$s with a comment" }
				""".formatted(PUBLIC_KEY)))).hasMessageContaining(
				"Deploy keys \"one\", \"two\" are the same key"
		);
	}

	private static final String PUBLIC_KEY = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIAEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEB";

	/** What a run that fails prints. */
	private static String stackTrace(Throwable thrown) {
		var text = new StringWriter();
		thrown.printStackTrace(new PrintWriter(text, true));
		return text.toString();
	}

	/** On one line, which Pkl quotes whole. */
	private static Path deployKeys(Path dir, String entries)
			throws IOException {
		return write(dir, """
				users {
				  ["owner"] {
				    repositories {
				      new {
				        name = "repo"
				        deployKeys { %s }
				      }
				    }
				  }
				}
				""".formatted(entries));
	}

	/** GitHub refuses all but the last, which says nothing. */
	@ParameterizedTest
	@ValueSource(
			strings = { "runnerType = \"labeled\"",
					"runnerType = \"labeled\"; runnerLabel = \" \"",
					"runnerType = \"standard\"; runnerLabel = \"linux\"",
					"runnerType = \"standard\"; runnerGroup = \"Builders\"",
					"runnerLabel = \"linux\"" }
	)
	void aDependabotRunnerThatCannotBeIsRefused(
			String runner,
			@TempDir Path tempDir
	) throws IOException {
		Path config = write(tempDir, """
				users { ["owner"] { repositories { new {
				  name = "repo"
				  dependabotRunner { %s }
				} } } }
				""".formatted(runner));

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining("runner");
	}

	@Test
	void aDependabotRunnerLoadsAndIsUnsetOtherwise(@TempDir Path tempDir)
			throws IOException {
		Path config = write(tempDir, """
				users { ["owner"] { repositories {
				  new { name = "plain" }
				  new {
				    name = "labeled"
				    dependabotRunner {
				      runnerType = "labeled"
				      runnerLabel = "linux"
				    }
				  }
				} } }
				""");

		var repositories = PklConfigLoader.load(config)
				.users()
				.get("owner").repositories;

		assertThat(repositories.getFirst().dependabotRunner).isNull();
		assertThat(repositories.getLast().dependabotRunner).isEqualTo(
				new Drifty.DependabotRunner(
						Drifty.DependabotRunnerType.LABELED,
						"linux",
						null
				)
		);
	}

	/** SPEC.md's example, as an adopter would write it. */
	@Test
	void anActionsPolicyLoadsAndLeavesTheRestUnset(@TempDir Path tempDir)
			throws IOException {
		Path config = write(tempDir, """
				users {
				  ["owner"] {
				    repositories {
				      new { name = "plain" }
				      new {
				        name = "policed"
				        actionsPermissions {
				          allowedActions = "selected"
				          shaPinningRequired = true
				          selectedActions { patternsAllowed { "acme/*" } }
				        }
				        forkPullRequestApproval = "all_external_contributors"
				        actionsAccessLevel = "organization"
				        privateForkPullRequestWorkflows {
				          runWorkflows = true
				          requireApproval = true
				        }
				      }
				    }
				  }
				}
				""");

		var repositories = PklConfigLoader.load(config)
				.users()
				.get("owner").repositories;

		var plain = repositories.getFirst();
		assertThat(plain.actionsPermissions.enabled).isNull();
		assertThat(plain.actionsPermissions.allowedActions).isNull();
		assertThat(plain.actionsPermissions.shaPinningRequired).isNull();
		assertThat(plain.actionsPermissions.selectedActions).isNull();
		assertThat(plain.forkPullRequestApproval).isNull();
		assertThat(plain.artifactAndLogRetentionDays).isNull();
		assertThat(plain.actionsAccessLevel).isNull();
		assertThat(plain.privateForkPullRequestWorkflows.runWorkflows).isNull();
		assertThat(plain.privateForkPullRequestWorkflows.sendWriteTokens)
				.isNull();
		assertThat(
				plain.privateForkPullRequestWorkflows.sendSecretsAndVariables
		).isNull();
		assertThat(plain.privateForkPullRequestWorkflows.requireApproval)
				.isNull();
		var policed = repositories.getLast();
		assertThat(policed.actionsPermissions.enabled).isNull();
		assertThat(policed.actionsAccessLevel)
				.isEqualTo(Drifty.ActionsAccessLevel.ORGANIZATION);
		var forks = policed.privateForkPullRequestWorkflows;
		assertThat(forks.runWorkflows).isTrue();
		assertThat(forks.requireApproval).isTrue();
		assertThat(forks.sendWriteTokens).isNull();
		var list = policed.actionsPermissions.selectedActions;
		assertThat(list.patternsAllowed).containsExactly("acme/*");
		assertThat(list.githubOwnedAllowed).isNull();
		assertThat(list.verifiedAllowed).isNull();
	}

	/**
	 * A push ruleset has no refs to condition on, so the schema refuses ref
	 * patterns on one; a repository target is an organization ruleset's, so a
	 * repository's mapping refuses it. Both fail at config eval, before any
	 * request GitHub would 422.
	 */
	@Test
	void pushRulesetWithRefPatterns_failsToEvaluate(@TempDir Path tempDir)
			throws IOException {
		Path config = write(
				tempDir,
				"""
						users {
						  ["owner"] {
						    repositories {
						      new {
						        name = "repo"
						        rulesets {
						          ["no-binaries"] { target = "push"; includePatterns { "~ALL" } }
						        }
						      }
						    }
						  }
						}
						"""
		);

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining("includePatterns");
	}

	@Test
	void workflowsFlagWithoutAWorkflow_failsToEvaluate(@TempDir Path tempDir)
			throws IOException {
		Path config = write(
				tempDir,
				"""
						users {
						  ["owner"] {
						    repositories {
						      new {
						        name = "repo"
						        rulesets { ["ci"] { doNotEnforceWorkflowsOnCreate = true } }
						      }
						    }
						  }
						}
						"""
		);

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining("doNotEnforceWorkflowsOnCreate");
	}

	@Test
	void repositoryTargetOnARepositoryRuleset_failsToEvaluate(
			@TempDir Path tempDir
	) throws IOException {
		Path config = write(tempDir, """
				users {
				  ["owner"] {
				    repositories {
				      new {
				        name = "repo"
				        rulesets { ["settings"] { target = "repository" } }
				      }
				    }
				  }
				}
				""");

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining("rulesets");
	}

	@Test
	void pushAndRepositoryTargets_load(@TempDir Path tempDir)
			throws IOException {
		Path config = write(
				tempDir,
				"""
						users {
						  ["owner"] {
						    repositories {
						      new {
						        name = "repo"
						        rulesets {
						          ["no-binaries"] { target = "push"; fileExtensionRestrictions { "*.exe" } }
						        }
						      }
						    }
						  }
						}
						organizations {
						  ["my-org"] {
						    rulesets {
						      ["no-binaries"] { target = "push"; repositoryNameInclude { "~ALL" }; maxFileSize = 5 }
						      ["settings"] { target = "repository"; repositoryNameInclude { "~ALL" } }
						    }
						  }
						}
						"""
		);

		DriftyConfig loaded = PklConfigLoader.load(config);

		assertThat(loaded.allRepositories().getFirst().rulesets)
				.extractingByKey("no-binaries")
				.extracting(r -> r.target)
				.isEqualTo(Drifty.RulesetTarget.PUSH);
		assertThat(loaded.organizations().get("my-org").rulesets)
				.extractingByKey("settings")
				.extracting(r -> r.target)
				.isEqualTo(Drifty.RulesetTarget.REPOSITORY);
	}

	private static String organizationRuleset(String conditions) {
		return """
				organizations { ["o"] { rulesets { ["main"] { %s } } } }
				""".formatted(conditions);
	}

	@ParameterizedTest
	@ValueSource(
			strings = { "", "noForcePushes = true",
					"repositoryNameExclude { \"sandbox\" }",
					"repositoryNameProtected = true" }
	)
	void anOrganizationRulesetHasToSayWhichRepositories(
			String conditions,
			@TempDir Path tempDir
	) throws IOException {
		Path config = write(tempDir, organizationRuleset(conditions));

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining("Organization ruleset \"main\"")
				.hasMessageContaining("does not say which repositories")
				.hasMessageContaining("repositoryNameInclude { \"~ALL\" }");
	}

	@ParameterizedTest
	@ValueSource(
			strings = { "repositories { \"api\" }",
					"repositoryNameInclude { \"~ALL\" }; repositoryNameExclude { \"x\" }",
					"repositoryPropertyInclude { new { name = \"tier\"; propertyValues { \"gold\" } } }",
					"repositoryPropertyExclude { new { name = \"tier\"; propertyValues { \"gold\" } } }" }
	)
	void anOrganizationRulesetTakesEachKindOfCondition(
			String conditions,
			@TempDir Path tempDir
	) throws IOException {
		assertThat(
				PklConfigLoader
						.load(write(tempDir, organizationRuleset(conditions)))
						.organizations()
						.get("o").rulesets
		).containsOnlyKeys("main");
	}

	@ParameterizedTest
	@ValueSource(
			strings = {
					"repositories { \"api\" }; repositoryNameInclude { \"~ALL\" }",
					"repositories { \"api\" }; repositoryNameProtected = true",
					"repositoryNameInclude { \"~ALL\" }; repositoryPropertyInclude { new { name = \"tier\"; propertyValues { \"gold\" } } }",
					"repositories { \"api\" }; repositoryPropertyExclude { new { name = \"tier\"; propertyValues { \"gold\" } } }" }
	)
	void anOrganizationRulesetTakesOneKindOfCondition(
			String conditions,
			@TempDir Path tempDir
	) throws IOException {
		Path config = write(tempDir, organizationRuleset(conditions));

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining("Organization ruleset \"main\"")
				.hasMessageContaining("more than one way");
	}

	@Test
	void aRepositoryIsAttachedToOneConfiguration(@TempDir Path tempDir)
			throws IOException {
		Path config = write(
				tempDir,
				"""
						organizations {
						  ["o"] = new Organization {
						    codeSecurityConfigurations {
						      ["base"] = new CodeSecurityConfiguration {
						        repositories { "Widget"; "own" }
						      }
						    }
						    githubCodeSecurityConfigurations {
						      ["GitHub recommended"] = new GitHubCodeSecurityConfiguration {
						        repositories { "widget"; "theirs" }
						      }
						    }
						  }
						}
						"""
		);

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining("but widget is listed in");
	}

	private static String defaults(String a, String b, String github) {
		return """
				organizations {
				  ["o"] = new Organization {
				    codeSecurityConfigurations {
				      ["a"] = new CodeSecurityConfiguration { defaultForNewRepos = "%s" }
				      ["b"] = new CodeSecurityConfiguration { defaultForNewRepos = "%s" }
				    }
				    %s
				  }
				}
				"""
				.formatted(
						a,
						b,
						github.isEmpty() ? ""
								: """
										githubCodeSecurityConfigurations {
										  ["GitHub recommended"] = new GitHubCodeSecurityConfiguration { %s }
										}
										"""
										.formatted(github)
				);
	}

	@ParameterizedTest
	@CsvSource(
		{ "all,all,'',public,a and b", "all,public,'',public,a and b",
				"private_and_internal,all,'',private_and_internal,a and b",
				"public,none,defaultForNewRepos = \"all\",public,a and GitHub recommended",
				"none,private_and_internal,defaultForNewRepos = \"private_and_internal\",private_and_internal,b and GitHub recommended" }
	)
	void aKindOfNewRepositoryGetsOneConfiguration(
			String a,
			String b,
			String github,
			String kind,
			String both,
			@TempDir Path tempDir
	) throws IOException {
		Path config = write(tempDir, defaults(a, b, github));

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining(
						"new " + kind + " repositories get " + both
				);
	}

	@ParameterizedTest
	@CsvSource(
		{ "none,none,''", "all,none,''", "public,private_and_internal,''",
				"public,none,defaultForNewRepos = \"private_and_internal\"",
				"all,none,defaultForNewRepos = \"none\"",
				"all,none,repositories { \"x\" }" }
	)
	void theseDefaultsForNewRepositoriesLoad(
			String a,
			String b,
			String github,
			@TempDir Path tempDir
	) throws IOException {
		assertThat(
				PklConfigLoader.load(write(tempDir, defaults(a, b, github)))
						.organizations()
						.get("o").codeSecurityConfigurations
		).containsOnlyKeys("a", "b");
	}

	@Test
	void whatIsLeftUnsetOfGitHubsConfigurationIsNull(@TempDir Path tempDir)
			throws IOException {
		var configurations = PklConfigLoader.load(write(tempDir, """
				organizations {
				  ["o"] = new Organization {
				    githubCodeSecurityConfigurations {
				      ["none"] = new GitHubCodeSecurityConfiguration {}
				      ["empty"] = new GitHubCodeSecurityConfiguration {
				        repositories {}
				      }
				    }
				  }
				}
				""")).organizations().get("o").githubCodeSecurityConfigurations;

		assertThat(configurations.get("none").defaultForNewRepos).isNull();
		assertThat(configurations.get("none").repositories).isNull();
		assertThat(configurations.get("empty").repositories).isEmpty();
	}

	private static String codeSecurityConfiguration(String members) {
		return """
				organizations {
				  ["o"] = new Organization {
				    codeSecurityConfigurations {
				      ["base"] = new CodeSecurityConfiguration { %s }
				    }
				  }
				}
				""".formatted(members);
	}

	@ParameterizedTest
	@ValueSource(
			strings = { "secretScanning = \"enabled\"",
					"secretScanningPushProtection = \"enabled\"",
					"secretScanningDelegatedBypass = \"enabled\"",
					"secretScanningValidityChecks = \"enabled\"",
					"secretScanningNonProviderPatterns = \"enabled\"",
					"secretScanningGenericSecrets = \"enabled\"",
					"secretScanningGenericSecretsPushProtection = \"enabled\"",
					"secretScanningDelegatedAlertDismissal = \"enabled\"",
					"secretScanningExtendedMetadata = \"enabled\"" }
	)
	void secretScanningNeedsAdvancedSecurityInAConfiguration(
			String setting,
			@TempDir Path tempDir
	) throws IOException {
		Path config = write(tempDir, codeSecurityConfiguration(setting));

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining("Code security configuration \"base\"")
				.hasMessageContaining(setting.split(" ")[0])
				.hasMessageContaining("advancedSecurity = \"enabled\"");
	}

	@Test
	void extendedMetadataNeedsValidityChecks(@TempDir Path tempDir)
			throws IOException {
		Path config = write(tempDir, codeSecurityConfiguration("""
				advancedSecurity = "enabled"
				secretScanningExtendedMetadata = "enabled"
				"""));

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining("Code security configuration \"base\"")
				.hasMessageContaining(
						"secretScanningValidityChecks = \"enabled\""
				);
	}

	@ParameterizedTest
	@ValueSource(
			strings = { "",
					"advancedSecurity = \"enabled\"; secretScanningValidityChecks = \"enabled\"; secretScanningExtendedMetadata = \"enabled\"",
					"secretScanningExtendedMetadata = \"disabled\"",
					"advancedSecurity = \"enabled\"; secretScanning = \"enabled\"",
					"advancedSecurity = \"secret_protection\"; secretScanning = \"enabled\"",
					"secretScanning = \"not_set\"; codeScanningDefaultSetup = \"enabled\"" }
	)
	void theseCodeSecurityConfigurationsLoad(
			String members,
			@TempDir Path tempDir
	) throws IOException {
		assertThat(
				PklConfigLoader.load(
						write(tempDir, codeSecurityConfiguration(members))
				).organizations().get("o").codeSecurityConfigurations
		).containsOnlyKeys("base");
	}

	@Test
	void customRolesLoadBesideStandardOnes(@TempDir Path tempDir)
			throws IOException {
		var repository = PklConfigLoader.load(write(tempDir, repository("""
				collaborators { ["a"] = "push" }
				collaboratorCustomRoles { ["b"] = "Security Reviewer" }
				teamCustomRoles { ["core"] = "release" }
				"""))).allRepositories().getFirst();

		assertThat(repository.collaborators).containsOnlyKeys("a");
		assertThat(repository.collaboratorCustomRoles)
				.containsEntry("b", "Security Reviewer");
		assertThat(repository.teamCustomRoles).containsEntry("core", "release");
	}

	/** What the refusal of a role in both lists says to do. */
	@Test
	void aListATemplateSetsCanBeWrittenAnew(@TempDir Path tempDir)
			throws IOException {
		var repository = PklConfigLoader.load(write(tempDir, """
				local template: Repository = new {
				  name = "r"
				  collaborators { ["a"] = "push"; ["b"] = "push" }
				  teamPermissions { ["core"] = "maintain"; ["docs"] = "push" }
				}

				organizations { ["o"] { repositories { (template) {
				  collaborators = new { ["b"] = "push" }
				  collaboratorCustomRoles { ["a"] = "x" }
				  teamPermissions = new { ["docs"] = "push" }
				  teamCustomRoles { ["core"] = "x" }
				} } } }
				""")).allRepositories().getFirst();

		assertThat(repository.collaborators).containsOnlyKeys("b");
		assertThat(repository.teamPermissions).containsOnlyKeys("docs");
	}

	@ParameterizedTest
	@CsvSource(
			delimiter = '|',
			value = { "collaborators { [\"a\"] = \"wirte\" } | wirte",
					"teamPermissions { [\"a\"] = \"security\" } | security",
					"collaboratorCustomRoles { [\"a\"] = \"Write\" } | is a standard role",
					"teamCustomRoles { [\"a\"] = \"admin\" } | is a standard role",
					"teamCustomRoles { [\"a\"] = \" x\" } | space at either end",
					"collaboratorCustomRoles { [\"a\"] = \"\" } | must not be empty",
					"collaboratorCustomRoles { [\"a\"] = \"x\"; [\"A\"] = \"x\" } | differ only in case",
					"collaborators { [\"a\"] = \"push\" } collaboratorCustomRoles { [\"A\"] = \"x\" } | \"A\" has a custom role and a standard one in collaborators",
					"teamPermissions { [\"a\"] = \"push\" } teamCustomRoles { [\"a\"] = \"x\" } | write `teamPermissions = new { ... }`" }
	)
	void aRoleInTheWrongPlaceFailsToEvaluate(
			String members,
			String message,
			@TempDir Path tempDir
	) throws IOException {
		Path config = write(tempDir, repository(members));

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining(message);
	}

	@Test
	void aLoginWithTwoRolesInATeamFailsToEvaluate(@TempDir Path tempDir)
			throws IOException {
		Path config = write(
				tempDir,
				"organizations { [\"o\"] { teams { [\"t\"] { members { \"bob\"; \"alice\" } maintainers { \"Alice\" } } } } }"
		);

		assertThatThrownBy(
				() -> PklConfigLoader.load(config)
		).hasMessageContaining(
				"\"Alice\" is among a team's members and its maintainers"
		);
	}

	/** GitHub answers 422 to a secret parent. */
	@ParameterizedTest
	@CsvSource(
			delimiter = '|',
			value = {
					"[\"child\"] { parent = \"p\"; privacy = \"secret\" } | \"child\" is declared secret but has a parent",
					"[\"child\"] { parent = \"P\" } [\"p\"] { privacy = \"secret\" } | \"p\" is declared secret but is the parent of \"child\"" }
	)
	void aSecretTeamWithAParentOrAChildFailsToEvaluate(
			String teams,
			String message,
			@TempDir Path tempDir
	) throws IOException {
		Path config = write(
				tempDir,
				"organizations { [\"o\"] { teams { " + teams + " } } }"
		);

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining(message);
	}

	@Test
	void aSecretTeamBesideAFamilyOfOthersEvaluates(@TempDir Path tempDir)
			throws IOException {
		Path config = write(
				tempDir,
				"organizations { [\"o\"] { teams { [\"s\"] { privacy = \"secret\" } [\"p\"] { privacy = \"closed\" } [\"c\"] { parent = \"p\" } } } }"
		);

		assertThat(PklConfigLoader.load(config).organizations().get("o").teams)
				.hasSize(3);
	}

	private static String repository(String members) {
		return "organizations { [\"o\"] { repositories { new { name = \"r\"; "
				+ members + " } } } }";
	}

	private static Path write(Path tempDir, String body) throws IOException {
		String schema = Path.of("config/drifty.pkl")
				.toAbsolutePath()
				.toUri()
				.toString();
		Path config = tempDir.resolve("drifty.pkl");
		Files.writeString(
				config,
				"amends \"%s\"\n\n%s".formatted(schema, body)
		);
		return config;
	}

	@ParameterizedTest
	@CsvSource(
			delimiter = '|',
			value = { "Organization | organizations { [\"a\"] {}; [\"A\"] {} }",
					"User         | users { [\"a\"] {}; [\"A\"] {} }",
					"Member       | organizations { [\"o\"] { members { [\"a\"] = \"admin\"; [\"A\"] = \"member\" } } }",
					"Team         | organizations { [\"o\"] { teams { [\"a\"] {}; [\"A\"] {} } } }",
					"Secret       | organizations { [\"o\"] { actionsSecrets { [\"a\"] {}; [\"A\"] {} } } }",
					"Variable     | organizations { [\"o\"] { actionsVariables { [\"a\"] { value = \"\" }; [\"A\"] { value = \"\" } } } }",
					"Repository   | organizations { [\"o\"] { repositories { new { name = \"a\" } new { name = \"A\" } } } }",
					"Repository   | organizations { [\"o\"] { copilotContentExclusion { rules { [\"a\"] { \"/x\" }; [\"A\"] { \"/y\" } } } } }",
					"Repository   | users { [\"o\"] { repositories { new { name = \"a\" } new { name = \"A\" } } } }",
					"Collaborator | REPO collaborators { [\"a\"] = \"pull\"; [\"A\"] = \"push\" } } } } }",
					"Team         | REPO teamPermissions { [\"a\"] = \"pull\"; [\"A\"] = \"push\" } } } } }",
					"Secret       | REPO actionsSecrets { \"a\" \"A\" } } } } }",
					"Secret       | REPO dependabotSecrets { \"a\" \"A\" } } } } }",
					"Secret       | REPO codespacesSecrets { \"a\" \"A\" } } } } }",
					"Secret       | REPO agentsSecrets { \"a\" \"A\" } } } } }",
					"Variable     | REPO agentsVariables { [\"a\"] = \"\"; [\"A\"] = \"\" } } } } }",
					"Variable     | REPO actionsVariables { [\"a\"] = \"\"; [\"A\"] = \"\" } } } } }",
					"Environment  | REPO environments { [\"a\"] {}; [\"A\"] {} } } } } }",
					"Secret       | REPO environments { [\"e\"] { secrets { \"a\" \"A\" } } } } } } }",
					"Variable     | REPO environments { [\"e\"] { variables { [\"a\"] = \"\"; [\"A\"] = \"\" } } } } } } }" }
	)
	void namesThatDifferOnlyInCaseFailToEvaluate(
			String kind,
			String entries,
			@TempDir Path tempDir
	) throws IOException {
		Path config = write(
				tempDir,
				entries.replace(
						"REPO",
						"users { [\"o\"] { repositories { new { name = \"r\" "
				)
		);

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining(
						kind + " names \"a\", \"A\" differ only in case"
				);
	}

	/** GitHub answers 409 and points at local_only. */
	@Test
	void anAllowListThatAllowsNothingFailsToEvaluate(@TempDir Path tempDir)
			throws IOException {
		Path config = repository(tempDir, """
				actionsPermissions {
				  allowedActions = "selected"
				  selectedActions {
				    githubOwnedAllowed = false
				    verifiedAllowed = false
				    patternsAllowed {}
				  }
				}
				""");

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining("allowedActions = \"local_only\"");
	}

	@ParameterizedTest
	@ValueSource(
			strings = { "", " ", "billing", "@example.com", "a@",
					"a b@example.com", "a@example.com, b@example.com" }
	)
	void aBillingEmailThatIsNoAddressIsRefused(
			String address,
			@TempDir Path tempDir
	) throws IOException {
		Path config = write(
				tempDir,
				"organizations { [\"o\"] { billingEmail = \"" + address
						+ "\" } }"
		);

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining(
						"billingEmail has to be one e-mail address"
				);
	}

	/** GitHub answers 422 to each. */
	@ParameterizedTest
	@ValueSource(
			strings = { "valueType = \"string\"; required = true",
					"valueType = \"multi_select\"; required = true; defaultValue = \"a\"",
					"valueType = \"string\"; defaultValue = \"a\"; requireExplicitValues = true" }
	)
	void aCustomPropertyGitHubRefusesFailsToEvaluate(
			String property,
			@TempDir Path tempDir
	) throws IOException {
		Path config = write(
				tempDir,
				"organizations { [\"o\"] { customProperties { [\"tier\"] { "
						+ property + " } } } }"
		);

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining("Type constraint");
	}

	@Test
	void aRequiredPropertyWithADefaultMayNeedExplicitValues(
			@TempDir Path tempDir
	) throws IOException {
		Path config = write(
				tempDir,
				"organizations { [\"o\"] { customProperties { [\"tier\"] { valueType = \"string\"; required = true; defaultValue = \"a\"; requireExplicitValues = true } } } }"
		);

		assertThat(
				PklConfigLoader.load(config)
						.organizations()
						.get("o").customProperties
						.get("tier").requireExplicitValues
		).isTrue();
	}

	/** Pkl adds to a default, so with one {@code push} came along unasked. */
	@ParameterizedTest
	@CsvSource(
			delimiter = '|',
			value = {
					// left out: GitHub's default
					" | push", "events = null | push",
					"events { 'pull_request' } | pull_request",
					"events { 'push'; 'pull_request' } | push, pull_request",
					"events = new { 'release' } | release",
					"events = new Listing { 'release' } | release" },
			quoteCharacter = '`'
	)
	void aWebhookGetsTheEventsTheConfigLists(
			String events,
			String expected,
			@TempDir Path dir
	) throws Exception {
		assertThat(webhookEvents(dir, """
				new { url = "https://example.com"; %s }
				""".formatted(events == null ? "" : events)))
				.isEqualTo(expected);
	}

	/** What GitHub makes of an empty list has not been tried. */
	@ParameterizedTest
	@ValueSource(
			strings = { "events {}", "events = new {}",
					"events { when (false) { 'release' } }" }
	)
	void aWebhookWithoutEventsIsRefused(String events, @TempDir Path dir) {
		assertThatThrownBy(() -> webhookEvents(dir, """
				new { url = "https://example.com"; %s }
				""".formatted(events))).hasMessageContaining("!isEmpty")
				.hasMessageContaining("events");
	}

	@Test
	void eventsAreAddedToThoseOfATemplate(@TempDir Path dir) throws Exception {
		assertThat(webhookEvents(dir, """
				(template) { events { "release" } }
				""")).isEqualTo("pull_request, release");
		assertThat(webhookEvents(dir, """
				(template) { events = new { "release" } }
				""")).isEqualTo("release");
	}

	private static String webhookEvents(Path dir, String webhook)
			throws Exception {
		Path config = dir.resolve("drifty.pkl");
		Files.writeString(
				config,
				"""
						amends "%s"

						local template: Webhook = new {
						  url = "https://example.com"
						  events { "pull_request" }
						}

						users {
						  ["ArloL"] {
						    repositories {
						      new {
						        name = "drifty"
						        webhooks { ["ci"] = %s }
						      }
						    }
						  }
						}
						""".formatted(
						Path.of("config/drifty.pkl").toAbsolutePath().toUri(),
						webhook.replace('\'', '"')
				)
		);
		return String.join(
				", ",
				PklTypes.webhookEvents(
						PklConfigLoader.load(config)
								.allRepositories()
								.getFirst().webhooks.get("ci")
				)
		);
	}

}
