package io.github.arlol.githubcheck.export;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import io.github.arlol.githubcheck.FetchFailures;
import io.github.arlol.githubcheck.OrganizationState;
import io.github.arlol.githubcheck.OrgOptInReads;
import io.github.arlol.githubcheck.actual.ActualAiScan;
import io.github.arlol.githubcheck.actual.ActualArtifactAndLogRetention;
import io.github.arlol.githubcheck.actual.ActualBudget;
import io.github.arlol.githubcheck.actual.ActualCodeSecurityConfiguration;
import io.github.arlol.githubcheck.actual.ActualIssueField;
import io.github.arlol.githubcheck.actual.ActualIssueType;
import io.github.arlol.githubcheck.actual.ActualOidcCustomProperties;
import io.github.arlol.githubcheck.actual.ActualOrgImmutableReleases;
import io.github.arlol.githubcheck.actual.ActualOrgOidcSubjectClaim;
import io.github.arlol.githubcheck.actual.ActualOrgActionsPolicies;
import io.github.arlol.githubcheck.actual.ActualOrgOptIns;
import io.github.arlol.githubcheck.actual.ActualCopilotContentExclusion;
import io.github.arlol.githubcheck.actual.ActualOrgCopilotReviewEffort;
import io.github.arlol.githubcheck.actual.ActualOrgCopilotReviewPolicy;
import io.github.arlol.githubcheck.actual.ActualPrivateForkPullRequestWorkflows;
import io.github.arlol.githubcheck.actual.ActualOrganizationRole;
import io.github.arlol.githubcheck.actual.ActualPullRequestLimit;
import io.github.arlol.githubcheck.actual.ActualRepositorySelection;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.ForkPullRequestApproval;
import io.github.arlol.githubcheck.client.IssueFieldDataType;
import io.github.arlol.githubcheck.client.IssueFieldVisibility;
import io.github.arlol.githubcheck.client.IssueTypeColor;
import io.github.arlol.githubcheck.actual.ActualCustomProperty;
import io.github.arlol.githubcheck.actual.ActualDependabotRepositoryAccess;
import io.github.arlol.githubcheck.actual.ActualOrgActionsPermissions;
import io.github.arlol.githubcheck.actual.ActualOrgMember;
import io.github.arlol.githubcheck.actual.ActualOrgSecret;
import io.github.arlol.githubcheck.actual.ActualOrgVariable;
import io.github.arlol.githubcheck.actual.ActualRunnerGroup;
import io.github.arlol.githubcheck.actual.ActualRuleset;
import io.github.arlol.githubcheck.actual.ActualSelectedActions;
import io.github.arlol.githubcheck.actual.ActualTeam;
import io.github.arlol.githubcheck.actual.ActualWebhook;
import io.github.arlol.githubcheck.actual.ActualWorkflowPermissions;
import io.github.arlol.githubcheck.actual.RepositoryCondition;
import io.github.arlol.githubcheck.client.ActionsEnabledRepositories;
import io.github.arlol.githubcheck.client.AllowedActions;
import io.github.arlol.githubcheck.client.SecretVisibility;
import io.github.arlol.githubcheck.client.WorkflowPermissions.DefaultWorkflowPermissions;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Actual;

class AccountExporterTest {

	private static final SchemaDefaults DEFAULTS = SchemaDefaults
			.of(Path.of("config/drifty.pkl").toAbsolutePath().toString());

	/** GitHub's defaults for a freshly created organization, nothing set. */
	private static OrganizationState defaultState(String login) {
		return new OrganizationState(
				login,
				Actual.organization(),
				new ActualOrgActionsPermissions(
						ActionsEnabledRepositories.ALL,
						AllowedActions.ALL,
						false,
						null
				),
				new ActualWorkflowPermissions(
						DefaultWorkflowPermissions.READ,
						false
				),
				List.of()
		);
	}

	/** {@code target}/{@code enforcement} at their schema default too. */
	private static ActualRuleset ruleset(String name, String target) {
		return new ActualRuleset(
				1L,
				name,
				target,
				"active",
				Set.of(),
				Set.of(),
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				Set.of(),
				null,
				Set.of(),
				Set.of(),
				null,
				null,
				null,
				null,
				null,
				null,
				Set.of(),
				null,
				Set.of(),
				Set.of(),
				null,
				Set.of(),
				null,
				Set.of(),
				null,
				null,
				null,
				false,
				Set.of(),
				List.of(),
				Set.of(),
				new RepositoryCondition(
						new RepositoryCondition.ByName(
								Set.of("~ALL"),
								Set.of(),
								false
						),
						null,
						null
				),
				null
		);
	}

	private static ActualTeam team(String slug) {
		return new ActualTeam(
				1L,
				slug,
				slug,
				"",
				"closed",
				"notifications_enabled",
				null,
				Set.of(),
				Set.of()
		);
	}

	/** Wraps a single entry the way a real file nests it under the key. */
	/**
	 * The organization half of issue #136 — see
	 * {@code RepositoryExporterTest.everyGroupWithAReadOfItsOwnSaysWhyItIsMissing}.
	 * One group was pinned by name below; a note dropped from any of the other
	 * ten changed nothing any assertion could see.
	 */
	@ParameterizedTest(name = "{0}")
	@EnumSource(Drifty.OrgGroupName.class)
	void everyGroupThatCanFailSaysWhyItIsMissing(Drifty.OrgGroupName group) {
		var failures = List.of(
				new FetchFailures.Failure(
						group.toString(),
						"the token cannot read it"
				)
		);

		String written = render(
				AccountExporter.organization(
						defaultState("acme"),
						failures,
						List.of(),
						DEFAULTS
				)
		);

		String note = "// " + group + ": the token cannot read it";
		assertThat(written).contains(note);
		// A check of the file does not read what the file does not declare.
		// Of the settings, only an unknown permission fails other than partly.
		if (OrgOptInReads.ALL.groups().contains(group)
				|| group == Drifty.OrgGroupName.ORG_SETTINGS) {
			assertThat(written).doesNotContain("managed {");
		} else {
			assertThat(written).contains("managed {");
		}
	}

	/** What a new organization on the Free plan answered on 2026-12-26. */
	@Test
	void whatNobodyHasChangedOfTheOptInSettingsIsLeftOut() {
		var untouched = new ActualOrgOptIns(
				Reading.of(
						ForkPullRequestApproval.Policy.FIRST_TIME_CONTRIBUTORS
				),
				Reading.of(
						new ActualOrgActionsPolicies(
								List.of(),
								Set.of("widget"),
								Set.of()
						)
				),
				Reading.of(new ActualArtifactAndLogRetention(90, 400)),
				Reading.of(
						new ActualPrivateForkPullRequestWorkflows(
								false,
								false,
								false,
								false
						)
				),
				Reading.of(
						new ActualRepositorySelection(
								ActionsEnabledRepositories.ALL,
								null
						)
				),
				Reading.of(new ActualAiScan(false, false)),
				Reading.of(
						new ActualOrgImmutableReleases(
								ActionsEnabledRepositories.NONE,
								null
						)
				),
				Reading.of(new ActualOrgOidcSubjectClaim(null, null)),
				Reading.of(
						new ActualOidcCustomProperties(List.of(), List.of())
				),
				Reading.of(7L),
				Reading.of(10L),
				Reading.of(List.of()),
				Reading.of(List.of()),
				Reading.of(List.of()),
				Reading.of(List.of()),
				Reading.of(new ActualDependabotRepositoryAccess(Map.of(), 0)),
				Reading.of(
						List.of(
								new ActualOrganizationRole(
										138L,
										"security_manager",
										List.of(),
										List.of()
								)
						)
				),
				Reading.of(new ActualPullRequestLimit.Cap(false, 1, false)),
				Reading.of(
						List.of(
								new ActualIssueType(
										1L,
										"Task",
										"A specific piece of work",
										IssueTypeColor.YELLOW,
										true
								),
								new ActualIssueType(
										2L,
										"Bug",
										"An unexpected problem or behavior",
										IssueTypeColor.RED,
										true
								),
								new ActualIssueType(
										3L,
										"Feature",
										"A request, idea, or new functionality",
										IssueTypeColor.BLUE,
										true
								)
						)
				),
				Reading.of(
						List.of(
								new ActualIssueField(
										1L,
										"Priority",
										"Current importance level assigned to this issue",
										IssueFieldDataType.SINGLE_SELECT,
										IssueFieldVisibility.ORGANIZATION_MEMBERS_ONLY,
										List.of(
												new ActualIssueField.Option(
														1L,
														"Urgent",
														"",
														IssueTypeColor.PINK
												),
												new ActualIssueField.Option(
														2L,
														"High",
														"",
														IssueTypeColor.RED
												),
												new ActualIssueField.Option(
														3L,
														"Medium",
														"",
														IssueTypeColor.YELLOW
												),
												new ActualIssueField.Option(
														4L,
														"Low",
														"",
														IssueTypeColor.GREEN
												)
										)
								),
								new ActualIssueField(
										2L,
										"Start date",
										"Date when work on issue will begin",
										IssueFieldDataType.DATE,
										IssueFieldVisibility.ORGANIZATION_MEMBERS_ONLY,
										List.of()
								),
								new ActualIssueField(
										3L,
										"Target date",
										"Expected completion date for this issue",
										IssueFieldDataType.DATE,
										IssueFieldVisibility.ORGANIZATION_MEMBERS_ONLY,
										List.of()
								),
								new ActualIssueField(
										4L,
										"Effort",
										"Relative level of effort for completing this issue",
										IssueFieldDataType.SINGLE_SELECT,
										IssueFieldVisibility.ORGANIZATION_MEMBERS_ONLY,
										List.of(
												new ActualIssueField.Option(
														5L,
														"High",
														"",
														IssueTypeColor.RED
												),
												new ActualIssueField.Option(
														6L,
														"Medium",
														"",
														IssueTypeColor.YELLOW
												),
												new ActualIssueField.Option(
														7L,
														"Low",
														"",
														IssueTypeColor.GREEN
												)
										)
								)
						)
				),
				Reading.of(
						new ActualOrgCopilotReviewPolicy(
								null,
								true,
								true,
								"organization"
						)
				),
				Reading.of(
						new ActualOrgCopilotReviewEffort(
								"inherit",
								"lite",
								List.of("lite"),
								true,
								"organization"
						)
				),
				Reading.of(
						new ActualRepositorySelection(
								ActionsEnabledRepositories.ALL,
								null
						)
				),
				Reading.of(
						new ActualCopilotContentExclusion(Map.of(), List.of())
				),
				Reading.of(List.of()),
				Reading.of(
						List.of(
								new ActualBudget(
										"a",
										"actions",
										"ProductPricing",
										"actions",
										"organization",
										null,
										0,
										true,
										true,
										Set.of("mona")
								)
						)
				),
				Reading.of(List.of())
		);

		assertThat(OrgOptInExporter.members(untouched, DEFAULTS, List.of()))
				.isEmpty();
	}

	/** The class knows nothing of what a schema makes of the field. */
	@Test
	void thePolicyIsHeldAgainstTheDefaultOfTheOrganizationsField(
			@TempDir Path dir
	) throws Exception {
		String field = "actionsPermissions: ActionsPermissions = new {}";
		String original = Files.readString(Path.of("config/drifty.pkl"));
		assertThat(original).containsOnlyOnce(field);
		Path schema = Files.writeString(
				dir.resolve("schema.pkl"),
				original.replace(
						field,
						"actionsPermissions: ActionsPermissions = new { allowedActions = \"local_only\" }"
				)
		);

		assertThat(
				render(
						AccountExporter.organization(
								defaultState("acme"),
								List.of(),
								List.of(),
								SchemaDefaults.of(schema.toString())
						)
				)
		).contains("allowedActions = \"all\"");
	}

	/** Left out, the check would not compare who may run Actions. */
	@Test
	void aSelectionOfNoRepositoryIsWritten() {
		var base = defaultState("acme");
		var state = new OrganizationState(
				base.login(),
				base.settings(),
				new ActualOrgActionsPermissions(
						ActionsEnabledRepositories.SELECTED,
						AllowedActions.ALL,
						false,
						null
				),
				base.workflowPermissions(),
				List.of()
		);

		assertThat(
				render(
						AccountExporter.organization(
								state,
								List.of(),
								List.of(),
								DEFAULTS
						)
				)
		).isEqualTo("""
				organizations {
				  ["acme"] {
				    actionsPermissions {
				      enabledRepositories = "selected"
				      selectedRepositories = new Listing {}
				    }
				  }
				}
				""");
	}

	private static String render(PklNode.Member entry) {
		var outer = new PklNode.Obj(
				List.of(
						new PklNode.Field(
								"organizations",
								new PklNode.Mapping(List.of(entry))
						)
				)
		);
		return PklWriter.write(outer);
	}

	@Test
	void anUntouchedOrganizationExportsAnEmptyEntry() {
		var entry = AccountExporter.organization(
				defaultState("acme"),
				List.of(),
				List.of(),
				DEFAULTS
		);

		assertThat(render(entry)).isEqualTo("""
				organizations {
				  ["acme"] {}
				}
				""");
	}

	/** Without the list in the file, a check does not compare it. */
	@Test
	void anAllowListIsWrittenWholeEvenAtTheSchemaDefaults() {
		var base = defaultState("acme");
		var state = new OrganizationState(
				base.login(),
				base.settings(),
				new ActualOrgActionsPermissions(
						ActionsEnabledRepositories.ALL,
						AllowedActions.SELECTED,
						false,
						new ActualSelectedActions(true, false, List.of())
				),
				base.workflowPermissions(),
				List.of()
		);

		var entry = AccountExporter
				.organization(state, List.of(), List.of(), DEFAULTS);

		assertThat(render(entry)).isEqualTo("""
				organizations {
				  ["acme"] {
				    actionsPermissions {
				      allowedActions = "selected"
				      selectedActions {
				        githubOwnedAllowed = true
				        verifiedAllowed = false
				        patternsAllowed = new Listing {}
				      }
				    }
				  }
				}
				""");
	}

	@Test
	void aFailureBecomesANoteWhereTheGroupWouldSit() {
		var base = defaultState("acme");
		var state = new OrganizationState(
				base.login(),
				base.settings(),
				base.actionsPermissions(),
				base.workflowPermissions(),
				List.of(),
				List.of(),
				List.of(),
				List.of(
						new ActualCustomProperty(
								"priority",
								"string",
								true,
								null,
								List.of(),
								"",
								List.of(),
								"org_actors",
								null,
								null
						)
				),
				List.of(),
				List.of(),
				List.of(),
				List.of(new ActualOrgMember("alice", "admin")),
				List.of()
		);
		var failures = List.of(
				new FetchFailures.Failure(
						"org_teams",
						"the token cannot read teams"
				)
		);

		var entry = AccountExporter
				.organization(state, failures, List.of(), DEFAULTS);

		assertThat(render(entry)).isEqualTo(
				"""
						organizations {
						  ["acme"] {
						    // drifty could not export these groups in full; leaving them unmanaged is
						    // what makes this file checkable as written. The reason for each is noted
						    // below; drop a name once its reason no longer applies.
						    managed {
						      groups {
						        "org_teams"
						      }
						    }
						    customProperties {
						      ["priority"] {
						        valueType = "string"
						        required = true
						      }
						    }
						    // org_teams: the token cannot read teams
						    members {
						      ["alice"] = "admin"
						    }
						  }
						}
						"""
		);
	}

	@Test
	void aTeamAndARulesetNestUnderTheLogin() {
		var base = defaultState("acme");
		var state = new OrganizationState(
				base.login(),
				base.settings(),
				base.actionsPermissions(),
				base.workflowPermissions(),
				List.of(),
				List.of(),
				List.of(),
				List.of(),
				List.of(ruleset("main", "branch")),
				List.of(),
				List.of(team("platform")),
				List.of(),
				List.of()
		);

		var entry = AccountExporter
				.organization(state, List.of(), List.of(), DEFAULTS);

		assertThat(render(entry)).isEqualTo("""
				organizations {
				  ["acme"] {
				    rulesets {
				      ["main"] {
				        repositoryNameInclude = new Listing {
				          "~ALL"
				        }
				      }
				    }
				    teams {
				      ["platform"] {
				        name = "platform"
				      }
				    }
				  }
				}
				""");
	}

	/**
	 * The four {@code wire(...)} conversions in {@link AccountExporter} are
	 * explicit switches over client enums with no {@code Drifty.*} equivalent
	 * to fall back on, so nothing else in the codebase constrains their
	 * strings. This covers {@code SELECTED} for enabled-repositories,
	 * allowed-actions and secret visibility, plus {@code ALL} for variable
	 * visibility and {@code READ} for workflow permissions — the branches
	 * {@link #anUntouchedOrganizationExportsAnEmptyEntry} cannot reach because
	 * every field there sits at its default.
	 */
	@Test
	void nonDefaultActionsEnumsAreSpelledCorrectly() {
		var base = defaultState("acme");
		var state = new OrganizationState(
				base.login(),
				base.settings(),
				new ActualOrgActionsPermissions(
						ActionsEnabledRepositories.SELECTED,
						AllowedActions.SELECTED,
						false,
						null,
						List.of("api")
				),
				new ActualWorkflowPermissions(
						DefaultWorkflowPermissions.WRITE,
						false
				),
				List.of(
						new ActualOrgSecret(
								"ci-token",
								"2024-01-01T00:00:00Z",
								SecretVisibility.SELECTED,
								List.of("api")
						)
				),
				List.of(
						new ActualOrgVariable(
								"region",
								"us-east-1",
								SecretVisibility.ALL,
								List.of()
						)
				),
				List.of(),
				List.of(),
				List.of(),
				List.of(),
				List.of(),
				List.of(),
				List.of()
		);

		var entry = AccountExporter
				.organization(state, List.of(), List.of(), DEFAULTS);

		assertThat(render(entry)).isEqualTo(
				"""
						organizations {
						  ["acme"] {
						    actionsPermissions {
						      enabledRepositories = "selected"
						      allowedActions = "selected"
						      selectedRepositories = new Listing {
						        "api"
						      }
						    }
						    defaultWorkflowPermissions = "write"
						    actionsSecrets {
						      ["ci-token"] {
						        visibility = "selected"
						        selectedRepositories = new Listing {
						          "api"
						        }
						      }
						      // secret values are never returned by GitHub; supply them through
						      // DRIFTY_GITHUB_SECRETS, see unknownSecrets above
						    }
						    actionsVariables {
						      ["region"] {
						        value = "us-east-1"
						        visibility = "all"
						      }
						    }
						  }
						}
						"""
		);
	}

	/**
	 * The three branches {@link #nonDefaultActionsEnumsAreSpelledCorrectly}
	 * cannot reach: {@code NONE} and {@code LOCAL_ONLY} render visibly, and
	 * {@code PRIVATE} is GitHub's own default for a secret, so it is only
	 * verified by the field it produces staying suppressed — a wrong spelling
	 * there would make it differ from the schema default and render a spurious
	 * {@code visibility} field instead.
	 */
	@Test
	void remainingActionsEnumBranchesAreSpelledCorrectly() {
		var base = defaultState("acme");
		var state = new OrganizationState(
				base.login(),
				base.settings(),
				new ActualOrgActionsPermissions(
						ActionsEnabledRepositories.NONE,
						AllowedActions.LOCAL_ONLY,
						false,
						null
				),
				base.workflowPermissions(),
				List.of(
						new ActualOrgSecret(
								"ci-token",
								"2024-01-01T00:00:00Z",
								SecretVisibility.PRIVATE,
								List.of()
						)
				),
				List.of(),
				List.of(),
				List.of(),
				List.of(),
				List.of(),
				List.of(),
				List.of(),
				List.of()
		);

		var entry = AccountExporter
				.organization(state, List.of(), List.of(), DEFAULTS);

		assertThat(render(entry)).isEqualTo(
				"""
						organizations {
						  ["acme"] {
						    actionsPermissions {
						      enabledRepositories = "none"
						      allowedActions = "local_only"
						    }
						    actionsSecrets {
						      ["ci-token"] {}
						      // secret values are never returned by GitHub; supply them through
						      // DRIFTY_GITHUB_SECRETS, see unknownSecrets above
						    }
						  }
						}
						"""
		);
	}

	/**
	 * Sorting ensures exported files are deterministic: a second export of the
	 * same account with unchanged settings must produce identical output, with
	 * entries appearing in sort order by their keys. This verifies both
	 * properties.
	 */
	@Test
	void allCollectionsAreSortedSoExportsAreDeterministic() {
		var base = defaultState("acme");
		var state = new OrganizationState(
				base.login(),
				base.settings(),
				base.actionsPermissions(),
				base.workflowPermissions(),
				List.of(
						new ActualOrgSecret(
								"z-secret",
								"2024-01-01T00:00:00Z",
								SecretVisibility.PRIVATE,
								List.of()
						),
						new ActualOrgSecret(
								"a-secret",
								"2024-01-01T00:00:00Z",
								SecretVisibility.PRIVATE,
								List.of()
						)
				),
				List.of(
						new ActualOrgVariable(
								"z-var",
								"value",
								SecretVisibility.PRIVATE,
								List.of()
						),
						new ActualOrgVariable(
								"a-var",
								"value",
								SecretVisibility.PRIVATE,
								List.of()
						)
				),
				List.of(
						new ActualWebhook(
								1L,
								"https://example.com/z",
								"json",
								false,
								true,
								Set.of("push"),
								false,
								"2024-01-01T00:00:00Z"
						),
						new ActualWebhook(
								2L,
								"https://example.com/a",
								"json",
								false,
								true,
								Set.of("push"),
								false,
								"2024-01-01T00:00:00Z"
						)
				),
				List.of(
						new ActualCustomProperty(
								"z-prop",
								"string",
								true,
								null,
								List.of(),
								"",
								List.of(),
								"org_actors",
								null,
								null
						),
						new ActualCustomProperty(
								"a-prop",
								"string",
								true,
								null,
								List.of(),
								"",
								List.of(),
								"org_actors",
								null,
								null
						)
				),
				List.of(
						ruleset("z-ruleset", "branch"),
						ruleset("a-ruleset", "branch")
				),
				List.of(
						new ActualCodeSecurityConfiguration(
								1L,
								"z-config",
								"",
								Map.of(),
								"active",
								false,
								null,
								null,
								null,
								Set.of(),
								"false",
								Set.of()
						),
						new ActualCodeSecurityConfiguration(
								2L,
								"a-config",
								"",
								Map.of(),
								"active",
								false,
								null,
								null,
								null,
								Set.of(),
								"false",
								Set.of()
						)
				),
				List.of(team("z-team"), team("a-team")),
				List.of(
						new ActualOrgMember("z-user", "member"),
						new ActualOrgMember("a-user", "admin")
				),
				List.of(
						new ActualRunnerGroup(
								1L,
								"z-group",
								"public",
								false,
								false,
								false,
								Set.of(),
								List.of()
						),
						new ActualRunnerGroup(
								2L,
								"a-group",
								"public",
								false,
								false,
								false,
								Set.of(),
								List.of()
						)
				)
		);

		var entry = AccountExporter
				.organization(state, List.of(), List.of(), DEFAULTS);
		var firstExport = render(entry);

		// Re-export the same state to verify the output is identical
		var secondExport = render(entry);
		assertThat(firstExport).isEqualTo(secondExport);

		// Verify entries appear in sorted order
		var aSecretPos = firstExport.indexOf("[\"a-secret\"]");
		var zSecretPos = firstExport.indexOf("[\"z-secret\"]");
		assertThat(aSecretPos).isGreaterThan(0);
		assertThat(aSecretPos).isLessThan(zSecretPos);

		var aVarPos = firstExport.indexOf("[\"a-var\"]");
		var zVarPos = firstExport.indexOf("[\"z-var\"]");
		assertThat(aVarPos).isGreaterThan(0);
		assertThat(aVarPos).isLessThan(zVarPos);

		var aWebhookPos = firstExport.indexOf("[\"example.com/a\"]");
		var zWebhookPos = firstExport.indexOf("[\"example.com/z\"]");
		assertThat(aWebhookPos).isGreaterThan(0);
		assertThat(aWebhookPos).isLessThan(zWebhookPos);

		var aPropPos = firstExport.indexOf("[\"a-prop\"]");
		var zPropPos = firstExport.indexOf("[\"z-prop\"]");
		assertThat(aPropPos).isGreaterThan(0);
		assertThat(aPropPos).isLessThan(zPropPos);

		var aRulesetPos = firstExport.indexOf("[\"a-ruleset\"]");
		var zRulesetPos = firstExport.indexOf("[\"z-ruleset\"]");
		assertThat(aRulesetPos).isGreaterThan(0);
		assertThat(aRulesetPos).isLessThan(zRulesetPos);

		var aConfigPos = firstExport.indexOf("[\"a-config\"]");
		var zConfigPos = firstExport.indexOf("[\"z-config\"]");
		assertThat(aConfigPos).isGreaterThan(0);
		assertThat(aConfigPos).isLessThan(zConfigPos);

		var aTeamPos = firstExport.indexOf("[\"a-team\"]");
		var zTeamPos = firstExport.indexOf("[\"z-team\"]");
		assertThat(aTeamPos).isGreaterThan(0);
		assertThat(aTeamPos).isLessThan(zTeamPos);

		var aUserPos = firstExport.indexOf("[\"a-user\"]");
		var zUserPos = firstExport.indexOf("[\"z-user\"]");
		assertThat(aUserPos).isGreaterThan(0);
		assertThat(aUserPos).isLessThan(zUserPos);

		var aGroupPos = firstExport.indexOf("[\"a-group\"]");
		var zGroupPos = firstExport.indexOf("[\"z-group\"]");
		assertThat(aGroupPos).isGreaterThan(0);
		assertThat(aGroupPos).isLessThan(zGroupPos);
	}

}
