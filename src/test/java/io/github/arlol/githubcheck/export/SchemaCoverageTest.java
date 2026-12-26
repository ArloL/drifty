package io.github.arlol.githubcheck.export;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import io.github.arlol.githubcheck.OrganizationState;
import io.github.arlol.githubcheck.RepositoryState;
import io.github.arlol.githubcheck.actual.ActualActionsCache;
import io.github.arlol.githubcheck.actual.ActualArtifactAndLogRetention;
import io.github.arlol.githubcheck.actual.ActualActionsPolicy;
import io.github.arlol.githubcheck.actual.ActualAiScan;
import io.github.arlol.githubcheck.actual.ActualAutolink;
import io.github.arlol.githubcheck.actual.ActualBranchProtection;
import io.github.arlol.githubcheck.actual.ActualCodeQuality;
import io.github.arlol.githubcheck.actual.ActualCodeScanningDefaultSetupOptions;
import io.github.arlol.githubcheck.actual.ActualBudget;
import io.github.arlol.githubcheck.actual.ActualCodeSecurityConfiguration;
import io.github.arlol.githubcheck.actual.ActualCollaborators;
import io.github.arlol.githubcheck.actual.ActualCopilotCodeReview;
import io.github.arlol.githubcheck.actual.ActualCustomProperty;
import io.github.arlol.githubcheck.actual.ActualGitHubCodeSecurityConfiguration;
import io.github.arlol.githubcheck.actual.ActualCustomPropertyValue;
import io.github.arlol.githubcheck.actual.ActualDependabotRepositoryAccess;
import io.github.arlol.githubcheck.actual.ActualDependabotRunner;
import io.github.arlol.githubcheck.actual.ActualDeployKey;
import io.github.arlol.githubcheck.actual.ActualEnvironment;
import io.github.arlol.githubcheck.actual.ActualIssueCreationPolicy;
import io.github.arlol.githubcheck.actual.ActualIssueField;
import io.github.arlol.githubcheck.actual.ActualIssueType;
import io.github.arlol.githubcheck.actual.ActualLabel;
import io.github.arlol.githubcheck.actual.ActualLargerRunner;
import io.github.arlol.githubcheck.actual.ActualOidcCustomProperties;
import io.github.arlol.githubcheck.actual.ActualOidcSubjectClaim;
import io.github.arlol.githubcheck.actual.ActualOrgActionsPermissions;
import io.github.arlol.githubcheck.actual.ActualPrivateRegistry;
import io.github.arlol.githubcheck.actual.ActualOrgImmutableReleases;
import io.github.arlol.githubcheck.actual.ActualOrgMember;
import io.github.arlol.githubcheck.actual.ActualOrgActionsPolicies;
import io.github.arlol.githubcheck.actual.ActualOrgOidcSubjectClaim;
import io.github.arlol.githubcheck.actual.ActualOrgOptIns;
import io.github.arlol.githubcheck.actual.ActualCopilotContentExclusion;
import io.github.arlol.githubcheck.actual.ActualOrgCopilotReviewEffort;
import io.github.arlol.githubcheck.actual.ActualOrgCopilotReviewPolicy;
import io.github.arlol.githubcheck.actual.ActualOrgSecret;
import io.github.arlol.githubcheck.actual.ActualOrgVariable;
import io.github.arlol.githubcheck.actual.ActualOrganization;
import io.github.arlol.githubcheck.actual.ActualPushProtectionPatterns;
import io.github.arlol.githubcheck.actual.ActualPages;
import io.github.arlol.githubcheck.actual.ActualPrivateForkPullRequestWorkflows;
import io.github.arlol.githubcheck.actual.ActualOrganizationRole;
import io.github.arlol.githubcheck.actual.ActualPullRequestLimit;
import io.github.arlol.githubcheck.actual.ActualRepository;
import io.github.arlol.githubcheck.actual.ActualRepositoryActionsPermissions;
import io.github.arlol.githubcheck.actual.ActualRepositoryAiScan;
import io.github.arlol.githubcheck.actual.ActualSelectedActions;
import io.github.arlol.githubcheck.actual.ActualRuleset;
import io.github.arlol.githubcheck.actual.ActualRunnerGroup;
import io.github.arlol.githubcheck.actual.ActualSecret;
import io.github.arlol.githubcheck.actual.ActualSecurityAndAnalysis;
import io.github.arlol.githubcheck.actual.ActualSecurityAndAnalysis.BypassReviewer;
import io.github.arlol.githubcheck.actual.ActualRepositorySelection;
import io.github.arlol.githubcheck.actual.ActualTeam;
import io.github.arlol.githubcheck.actual.ActualSponsorships;
import io.github.arlol.githubcheck.actual.ActualVariable;
import io.github.arlol.githubcheck.actual.ActualWebhook;
import io.github.arlol.githubcheck.actual.ActualWorkflow;
import io.github.arlol.githubcheck.actual.ActualWorkflowPermissions;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.actual.RepositoryCondition;
import io.github.arlol.githubcheck.actual.SshPublicKey;
import io.github.arlol.githubcheck.actual.StatusCheck;
import io.github.arlol.githubcheck.actual.UnavailableFeatures;

import io.github.arlol.githubcheck.client.ActionsAccessLevel;
import io.github.arlol.githubcheck.client.ActionsEnabledRepositories;
import io.github.arlol.githubcheck.client.AllowedActions;
import io.github.arlol.githubcheck.client.ForkPullRequestApproval;
import io.github.arlol.githubcheck.client.IssueFieldDataType;
import io.github.arlol.githubcheck.client.IssueFieldVisibility;
import io.github.arlol.githubcheck.client.IssueTypeColor;
import io.github.arlol.githubcheck.client.MergeCommitMessage;
import io.github.arlol.githubcheck.client.MergeCommitTitle;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.RepositoryVisibility;
import io.github.arlol.githubcheck.client.SecretVisibility;
import io.github.arlol.githubcheck.client.SquashMergeCommitMessage;
import io.github.arlol.githubcheck.client.SquashMergeCommitTitle;
import io.github.arlol.githubcheck.client.WorkflowPermissions.DefaultWorkflowPermissions;
import io.github.arlol.githubcheck.client.WorkflowState;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Every field {@code Drifty.Organization}, {@code Drifty.Repository} and
 * {@code Drifty.Ruleset} declare has an exporter line — plus, for the nested
 * types already reachable from the Ruleset render without a disproportionate
 * new fixture: {@code Drifty.PullRequestRule}, {@code Drifty.MergeQueueRule},
 * {@code Drifty.WorkflowRule}, {@code Drifty.BypassActor},
 * {@code Drifty.StatusCheck}, {@code Drifty.CodeScanningTool},
 * {@code Drifty.RulePattern}, {@code Drifty.OrgRuleset} and
 * {@code Drifty.PropertyCondition}.
 * <p>
 * A field added to {@code config/drifty.pkl} that no exporter emits is absent
 * from every exported file, and nothing else notices: the field simply keeps
 * the schema's own default, {@code ExportRoundTripTest} loads that default
 * straight back, and the comparison agrees with itself. This is the export's
 * counterpart to {@code DriftPathNamespacingTest} — the one place that fails
 * instead of staying quiet.
 * <p>
 * Not covered: the other nested types a full export also touches —
 * {@code BranchProtection}, {@code Webhook}, {@code Team}, {@code Environment},
 * {@code CustomProperty}, {@code OrgSecret}, {@code OrgVariable},
 * {@code RunnerGroup}, {@code CodeSecurityConfiguration} and the org-level
 * {@code ActionsPermissions}/ {@code SelectedActions}. Each would need its own
 * dedicated all-drifted fixture routed through its own exporter, the way
 * {@code BranchProtectionExporterTest}, {@code WebhookExporterTest},
 * {@code TeamExporterTest} and {@code EnvironmentExporterTest} already assert
 * individual values but not "every field has a line". Extending this guard to
 * them is future work this class does not claim to have done.
 * <p>
 * This proves an exporter line exists for the field, nothing more: a fixture
 * whose value renders under the wrong name, or a line that writes the wrong
 * field's value, still makes the field name it copied from show up in the text
 * and would pass here. Catching a wrong value is each exporter's own unit
 * tests' job, not this one's.
 */
class SchemaCoverageTest {

	private static final SchemaDefaults DEFAULTS = SchemaDefaults
			.of(Path.of("config/drifty.pkl").toAbsolutePath().toString());

	private static final Set<String> NOT_EXPORTED = Set.of(
			// An export manages every group it could read, and the fixtures
			// below pass no failures — `managed` is emitted only to leave an
			// unreadable group alone (AccountExporter.addUnmanagedGroups),
			// which ExportRoundTripTest covers instead. Shared by
			// Organization and Repository.
			"managed"
	);

	@Test
	void everyOrganizationFieldIsEmittedForAnAllDriftedOrganization() {
		String exported = PklWriter.write(
				new PklNode.Obj(
						AccountExporter.organizationMembers(
								allDriftedOrganizationState(),
								List.of(),
								List.of(dummyRepositoryEntry()),
								DEFAULTS
						)
				)
		);

		assertEveryFieldAppears(Drifty.Organization.class, exported);
		assertEveryFieldAppears(
				Drifty.GitHubCodeSecurityConfiguration.class,
				exported
		);
		assertEveryFieldAppears(Drifty.PushProtectionPatterns.class, exported);
		assertEveryFieldAppears(Drifty.PrivateRegistry.class, exported);
		assertEveryFieldAppears(Drifty.Budget.class, exported);
		assertEveryFieldAppears(Drifty.LargerRunner.class, exported);
	}

	/**
	 * {@code archived} is exported as a field only when it differs from its
	 * schema default of {@code false} — and once it does, every other field
	 * this exporter covers is skipped in favour of a single note (see
	 * {@code RepositoryExporter}'s class comment). The two states below are
	 * mutually exclusive shapes of the same repository, so their outputs are
	 * concatenated before checking field names rather than exported from one
	 * fixture that cannot exist.
	 */
	@Test
	void everyRepositoryFieldIsEmittedForAnAllDriftedRepository() {
		String notArchived = PklWriter.write(
				RepositoryExporter.entry(
						allDriftedRepositoryState(RepositoryVisibility.PRIVATE),
						List.of(),
						DEFAULTS
				)
		);
		// Only a public repository has a block of pull_request_target.
		String unguarded = PklWriter.write(
				RepositoryExporter.entry(
						allDriftedRepositoryState(RepositoryVisibility.PUBLIC),
						List.of(),
						DEFAULTS
				)
		);
		String archived = PklWriter.write(
				RepositoryExporter
						.entry(archivedRepositoryState(), List.of(), DEFAULTS)
		);

		assertEveryFieldAppears(
				Drifty.Repository.class,
				notArchived + unguarded + archived
		);
		assertEveryFieldAppears(
				Drifty.RepositoryActionsPermissions.class,
				notArchived
		);
		assertEveryFieldAppears(
				Drifty.RepositorySelectedActions.class,
				notArchived
		);
		assertEveryFieldAppears(
				Drifty.PrivateForkPullRequestWorkflows.class,
				notArchived
		);
		assertEveryFieldAppears(
				Drifty.RepositoryCodeScanningDefaultSetupOptions.class,
				notArchived
		);
		assertEveryFieldAppears(Drifty.ActionsPolicy.class, notArchived);
		assertEveryFieldAppears(Drifty.Autolink.class, notArchived);
		assertEveryFieldAppears(Drifty.Label.class, notArchived);
		assertEveryFieldAppears(Drifty.OidcSubjectClaim.class, notArchived);
		assertEveryFieldAppears(Drifty.ActionsCache.class, notArchived);
		assertEveryFieldAppears(Drifty.PullRequestLimit.class, notArchived);
		assertEveryFieldAppears(Drifty.DeployKey.class, notArchived);
		assertEveryFieldAppears(Drifty.DependabotRunner.class, notArchived);
		assertEveryFieldAppears(Drifty.CopilotCodeReview.class, notArchived);
		assertEveryFieldAppears(Drifty.CodeQuality.class, notArchived);
		assertEveryFieldAppears(Drifty.Pages.class, notArchived);
	}

	/**
	 * Covers {@code Drifty.Ruleset} itself plus the nested rule types its
	 * render already reaches — {@code pullRequest}, {@code mergeQueue},
	 * {@code workflows}, {@code bypassActors}, {@code requiredStatusChecks} and
	 * {@code requiredCodeScanning} — against the same rendered text, rather
	 * than one assertion per nested type against its own fixture.
	 */
	@Test
	void everyRulesetFieldIsEmittedForAnAllDriftedRuleset() {
		PklNode.Field field = (PklNode.Field) RulesetExporter
				.entry(allDriftedRuleset(), DEFAULTS, false);
		String exported = PklWriter.write(field.value());

		assertEveryFieldAppears(Drifty.Ruleset.class, exported);
		assertEveryFieldAppears(Drifty.PullRequestRule.class, exported);
		assertEveryFieldAppears(Drifty.MergeQueueRule.class, exported);
		assertEveryFieldAppears(Drifty.WorkflowRule.class, exported);
		assertEveryFieldAppears(Drifty.BypassActor.class, exported);
		assertEveryFieldAppears(Drifty.StatusCheck.class, exported);
		assertEveryFieldAppears(Drifty.CodeScanningTool.class, exported);
		assertEveryFieldAppears(Drifty.RulePattern.class, exported);
	}

	/**
	 * {@code Drifty.OrgRuleset}'s own repository-selection fields, plus
	 * {@code Drifty.PropertyCondition} which two of them nest — reached by
	 * rendering the same all-drifted ruleset with {@code orgScope = true} and
	 * non-default selection values, rather than a fresh fixture.
	 * {@code getFields()} on a subclass also returns its superclass's public
	 * fields, so this incidentally re-checks every {@code Ruleset} field too;
	 * that duplication is harmless.
	 */
	@Test
	void everyOrgRulesetFieldIsEmittedForAnAllDriftedOrgRuleset() {
		PklNode.Field field = (PklNode.Field) RulesetExporter
				.entry(allDriftedOrgRuleset(), DEFAULTS, true);
		String exported = PklWriter.write(field.value());

		assertEveryFieldAppears(Drifty.OrgRuleset.class, exported);
		assertEveryFieldAppears(Drifty.PropertyCondition.class, exported);
	}

	@Test
	void everyOrgActionsPolicyFieldIsEmitted() {
		String exported = PklWriter.write(
				new PklNode.Obj(
						AccountExporter.organizationMembers(
								allDriftedOrganizationState(),
								List.of(),
								List.of(dummyRepositoryEntry()),
								DEFAULTS
						)
				)
		);

		assertEveryFieldAppears(Drifty.OrgActionsPolicy.class, exported);
		assertEveryFieldAppears(Drifty.ActionsPolicyActor.class, exported);
	}

	/** GitHub would take none with more than one kind of condition. */
	private static ActualActionsPolicy orgActionsPolicy(
			RepositoryCondition repositories
	) {
		return new ActualActionsPolicy(
				1L,
				repositories.describe(),
				"evaluate",
				List.of(".github/workflows/ci.yaml"),
				List.of(".github/workflows/x*"),
				List.of("push"),
				true,
				List.of(new ActualActionsPolicy.Actor(5, "RepositoryRole")),
				List.of(),
				repositories,
				Set.of()
		);
	}

	private static void assertEveryFieldAppears(
			Class<?> type,
			String exported
	) {
		assertThat(fieldNames(type))
				.filteredOn(name -> !NOT_EXPORTED.contains(name))
				.allSatisfy(
						name -> assertThat(rendersField(exported, name))
								.as(
										"expected '%s = ' or '%s {' in:%n%s",
										name,
										name,
										exported
								)
								.isTrue()
				);
	}

	/**
	 * A rendered field is exactly {@code name = value} or {@code name { … }} —
	 * see {@link PklWriter#writeField} — so checking for either shape, rather
	 * than a bare substring, is what a reviewer's four counterexamples needed:
	 * {@code contains(name)} let a deleted {@code members} exporter line pass
	 * because {@code "members"} is a substring of fourteen
	 * {@code membersCanXxx} field names, and the same held for {@code update}
	 * inside {@code updateAllowsFetchAndMerge}, {@code secretScanning} inside
	 * {@code secretScanningPushProtection}, and
	 * {@code secretScanningDelegatedBypass} inside
	 * {@code secretScanningDelegatedBypassReviewers}. None of those four are a
	 * substring of the other's rendered shape once the {@code " = "} or
	 * {@code " {"} suffix is required.
	 */
	private static boolean rendersField(String exported, String name) {
		return exported.contains(name + " = ")
				|| exported.contains(name + " {");
	}

	private static List<String> fieldNames(Class<?> type) {
		return Arrays.stream(type.getFields()).map(Field::getName).toList();
	}

	// ─── Organization fixture ────────────────────────────────────────────

	private static ActualPushProtectionPatterns.Pattern pushProtectionPattern(
			String type
	) {
		return new ActualPushProtectionPatterns.Pattern(
				type,
				null,
				"1",
				"not-set",
				"enabled"
		);
	}

	/** One for each login with all its fields, which no login has alone. */
	private static ActualBudget budget(String type, String scope) {
		return new ActualBudget(
				type,
				type,
				type,
				"actions",
				scope,
				"widget",
				1,
				false,
				true,
				Set.of("mona")
		);
	}

	private static List<ActualPrivateRegistry> allDriftedPrivateRegistries() {
		return Stream.of(Drifty.PrivateRegistryAuthType.values())
				.map(authType -> allDriftedPrivateRegistry(authType.toString()))
				.toList();
	}

	private static ActualPrivateRegistry allDriftedPrivateRegistry(
			String authType
	) {
		var login = Stream
				.of(
						"tenantId",
						"clientId",
						"awsRegion",
						"accountId",
						"roleName",
						"domain",
						"domainOwner",
						"jfrogOidcProviderName",
						"audience",
						"identityMappingName",
						"namespace",
						"serviceSlug",
						"apiHost",
						"workloadIdentityProvider",
						"serviceAccount"
				)
				.filter(field -> goesWith(authType, field))
				.collect(
						Collectors
								.toMap(field -> field, field -> "some " + field)
				);
		return new ActualPrivateRegistry(
				"NPM_REGISTRY_" + authType,
				"2024-01-01T00:00:00Z",
				"npm_registry",
				authType,
				"https://npm.example.com/" + authType,
				goesWith(authType, "username") ? "ci" : null,
				true,
				SecretVisibility.SELECTED,
				List.of("widget"),
				List.of(),
				login
		);
	}

	private static boolean goesWith(String authType, String field) {
		return ActualPrivateRegistry.wrong(authType, Set.of(field)).isEmpty();
	}

	private static OrganizationState allDriftedOrganizationState() {
		return new OrganizationState(
				"acme",
				allDriftedSettings(),
				allDriftedActionsPermissions(),
				new ActualWorkflowPermissions(
						DefaultWorkflowPermissions.WRITE,
						true
				),
				List.of(
						new ActualOrgSecret(
								"ci-token",
								"2024-01-01T00:00:00Z",
								SecretVisibility.SELECTED,
								List.of("widget")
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
				List.of(
						new ActualWebhook(
								1L,
								"https://example.com/hook",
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
								"priority",
								"string",
								true,
								null,
								List.of(),
								"",
								List.of(),
								"org_actors",
								null,
								true
						)
				),
				List.of(minimalRuleset("main", "branch")),
				null,
				List.of(
						new ActualCodeSecurityConfiguration(
								1L,
								"baseline",
								"",
								Map.of(),
								"enforced",
								false,
								null,
								null,
								null,
								Set.of(),
								"disabled",
								Set.of()
						)
				),
				List.of(
						new ActualGitHubCodeSecurityConfiguration(
								17L,
								"GitHub recommended",
								"public",
								Set.of("widget")
						)
				),
				new ActualPushProtectionPatterns(
						"1",
						List.of(pushProtectionPattern("A")),
						List.of(pushProtectionPattern("cp_1")),
						null
				),
				List.of(
						new ActualTeam(
								1L,
								"platform",
								"platform",
								"",
								"closed",
								"notifications_enabled",
								null,
								Set.of(),
								Set.of()
						)
				),
				List.of(new ActualOrgMember("alice", "admin")),
				List.of(
						new ActualRunnerGroup(
								1L,
								"custom",
								"all",
								false,
								false,
								false,
								Set.of(),
								List.of()
						)
				),
				List.of(),
				new ActualOrgOptIns(
						Reading.of(
								ForkPullRequestApproval.Policy.ALL_EXTERNAL_CONTRIBUTORS
						),
						Reading.of(
								new ActualOrgActionsPolicies(
										List.of(
												orgActionsPolicy(
														new RepositoryCondition(
																new RepositoryCondition.ByName(
																		Set.of(
																				"a*"
																		),
																		Set.of(
																				"ab"
																		),
																		true
																),
																null,
																null
														)
												),
												orgActionsPolicy(
														new RepositoryCondition(
																null,
																new RepositoryCondition.Selected(
																		Set.of(
																				"a"
																		),
																		Set.of()
																),
																null
														)
												),
												orgActionsPolicy(
														new RepositoryCondition(
																null,
																null,
																new RepositoryCondition.ByProperty(
																		Set.of(
																				new RepositoryCondition.Property(
																						"tier",
																						Set.of(
																								"one"
																						),
																						"custom"
																				)
																		),
																		Set.of(
																				new RepositoryCondition.Property(
																						"tier",
																						Set.of(
																								"two"
																						),
																						"custom"
																				)
																		)
																)
														)
												)
										),
										Set.of("widget"),
										Set.of()
								)
						),
						Reading.of(new ActualArtifactAndLogRetention(30, 90)),
						Reading.of(
								new ActualPrivateForkPullRequestWorkflows(
										true,
										true,
										true,
										true
								)
						),
						Reading.of(
								new ActualRepositorySelection(
										ActionsEnabledRepositories.SELECTED,
										List.of("widget")
								)
						),
						Reading.of(new ActualAiScan(true, false)),
						Reading.of(
								new ActualOrgImmutableReleases(
										ActionsEnabledRepositories.SELECTED,
										List.of("widget")
								)
						),
						Reading.of(
								new ActualOrgOidcSubjectClaim(
										List.of("repo", "actor"),
										true
								)
						),
						Reading.of(
								new ActualOidcCustomProperties(
										List.of("tier"),
										List.of()
								)
						),
						Reading.of(30L),
						Reading.of(20L),
						Reading.of(
								List.of(
										new ActualOrgSecret(
												"NPM_TOKEN",
												"2024-01-01T00:00:00Z",
												SecretVisibility.SELECTED,
												List.of("widget")
										)
								)
						),
						Reading.of(
								List.of(
										new ActualOrgSecret(
												"NPM_TOKEN",
												"2024-01-01T00:00:00Z",
												SecretVisibility.SELECTED,
												List.of("widget")
										)
								)
						),
						Reading.of(
								List.of(
										new ActualOrgSecret(
												"NPM_TOKEN",
												"2024-01-01T00:00:00Z",
												SecretVisibility.SELECTED,
												List.of("widget")
										)
								)
						),
						Reading.of(
								List.of(
										new ActualOrgVariable(
												"NPM_TOKEN",
												"value",
												SecretVisibility.SELECTED,
												List.of("widget")
										)
								)
						),
						Reading.of(
								new ActualDependabotRepositoryAccess(
										Map.of("widget", 1L),
										0
								)
						),
						Reading.of(
								List.of(
										new ActualOrganizationRole(
												138L,
												"security_manager",
												List.of("security"),
												List.of()
										)
								)
						),
						Reading.of(
								new ActualPullRequestLimit.Cap(true, 5, true)
						),
						Reading.of(
								List.of(
										new ActualIssueType(
												1L,
												"Incident",
												"",
												null,
												true
										)
								)
						),
						Reading.of(
								List.of(
										new ActualIssueField(
												1L,
												"Severity",
												"How much is broken",
												IssueFieldDataType.SINGLE_SELECT,
												IssueFieldVisibility.ALL,
												List.of(
														new ActualIssueField.Option(
																1L,
																"Outage",
																"All is down",
																IssueTypeColor.RED
														)
												)
										)
								)
						),
						Reading.of(
								new ActualOrgCopilotReviewPolicy(
										false,
										false,
										true,
										"organization"
								)
						),
						Reading.of(
								new ActualOrgCopilotReviewEffort(
										"lite",
										"lite",
										List.of("lite"),
										true,
										"organization"
								)
						),
						Reading.of(
								new ActualRepositorySelection(
										ActionsEnabledRepositories.SELECTED,
										List.of("widget")
								)
						),
						Reading.of(
								new ActualCopilotContentExclusion(
										Map.of("widget", List.of("/a")),
										List.of()
								)
						),
						Reading.of(allDriftedPrivateRegistries()),
						Reading.of(
								List.of(
										budget("ProductPricing", "repository"),
										budget("SkuPricing", "user")
								)
						),
						Reading.of(
								List.of(
										new ActualLargerRunner(
												1L,
												"big",
												"Ready",
												"3",
												"custom",
												"1.2.0",
												"8-core",
												2L,
												"gpu",
												4L,
												true
										)
								)
						)
				),
				Set.of()
		);
	}

	/** Every field {@code OrganizationExporter} covers, off its default. */
	private static ActualOrganization allDriftedSettings() {
		return new ActualOrganization(
				"Acme Corp",
				"Widgets, Inc.",
				"https://acme.example",
				"Acme LLC",
				"info@acme.example",
				"Springfield",
				"acmecorp",
				false,
				false,
				"admin",
				false,
				false,
				false,
				true,
				false,
				false,
				false,
				true,
				true,
				true,
				"https://acme.example/leaked-secrets",
				"billing@acme.example",
				"develop",
				true,
				false,
				false,
				false,
				true,
				false,
				false,
				false,
				true
		);
	}

	private static ActualOrgActionsPermissions allDriftedActionsPermissions() {
		return new ActualOrgActionsPermissions(
				ActionsEnabledRepositories.SELECTED,
				AllowedActions.SELECTED,
				true,
				new ActualSelectedActions(false, true, List.of("api-*")),
				List.of("widget")
		);
	}

	private static PklNode dummyRepositoryEntry() {
		return new PklNode.Obj(
				List.of(Fields.required("name", "widget").orElseThrow())
		);
	}

	// ─── Repository fixture ──────────────────────────────────────────────

	private static RepositoryState allDriftedRepositoryState(
			RepositoryVisibility visibility
	) {
		return new RepositoryState(
				new RepoRef("acme", "widget"),
				allDriftedRepository(visibility),
				allDriftedSecurityAndAnalysis(),
				true,
				true,
				true,
				true,
				true,
				Map.of(
						"main",
						new ActualBranchProtection(
								true,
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
								Optional.empty(),
								Optional.empty()
						)
				),
				List.of(minimalRuleset("protect-main", "branch")),
				List.of(new ActualSecret("token", "2024-01-01T00:00:00Z")),
				Map.of("prod", new ActualEnvironment(10, false, true)),
				Map.of(),
				new ActualWorkflowPermissions(
						DefaultWorkflowPermissions.WRITE,
						true
				),
				Optional.of(
						new ActualPages(
								"legacy",
								Optional.of(
										new ActualPages.Source("main", "/docs")
								),
								false,
								"docs.example.com",
								null
						)
				),
				List.of(new ActualVariable("region", "eu")),
				Map.of(),
				List.of(
						new ActualWebhook(
								1L,
								"https://a.example.com/hook",
								"json",
								false,
								true,
								Set.of("push"),
								false,
								null
						)
				),
				List.of(
						new ActualCustomPropertyValue(
								"team",
								"platform",
								List.of()
						),
						new ActualCustomPropertyValue(
								"environments",
								null,
								List.of("staging", "production")
						)
				),
				new ActualCollaborators(
						Map.of(
								"alice",
								"admin",
								"bob",
								ActualCollaborators.unknownRole("security")
						),
						Map.of(
								"platform",
								"push",
								"sec",
								ActualCollaborators.unknownRole("security")
						)
				),
				List.of(
						new ActualWorkflow(
								1L,
								"legacy.yaml",
								WorkflowState.DISABLED_MANUALLY
						)
				),
				List.of(new ActualSecret("token", "2024-01-01T00:00:00Z")),
				UnavailableFeatures.NONE,
				new ActualRepositoryActionsPermissions(
						false,
						AllowedActions.SELECTED,
						true,
						new ActualSelectedActions(
								false,
								true,
								List.of("acme/*")
						)
				),
				ForkPullRequestApproval.Policy.ALL_EXTERNAL_CONTRIBUTORS,
				new ActualArtifactAndLogRetention(30, 90),
				ActionsAccessLevel.Level.ORGANIZATION,
				new ActualPrivateForkPullRequestWorkflows(
						true,
						true,
						true,
						true
				),
				List.of(
						new ActualAutolink(
								1L,
								"BUG-",
								"https://bugs.example.com/<num>",
								false
						)
				),
				List.of(new ActualLabel("old", "ededed", "Unused", true)),
				new ActualOidcSubjectClaim(false, List.of("repo"), true),
				new ActualActionsCache(30L, 20L, null),
				new ActualPullRequestLimit(
						new ActualPullRequestLimit.Cap(true, 5, true),
						List.of("alice")
				),
				List.of(
						new ActualDeployKey(
								1L,
								"ci",
								SshPublicKey.parse("ssh-ed25519 AAAA"),
								false,
								false,
								null,
								null,
								null
						)
				),
				List.of(new ActualSecret("token", "2024-01-01T00:00:00Z")),
				List.of(new ActualSecret("token", "2024-01-01T00:00:00Z")),
				List.of(new ActualVariable("region", "eu")),
				new ActualDependabotRunner(
						"labeled",
						List.of("linux"),
						"Builders"
				),
				new ActualCopilotCodeReview(
						"lite",
						List.of("lite"),
						"low",
						false,
						false,
						false
				),
				new ActualCodeQuality(
						"configured",
						"labeled",
						"quality",
						"on_push",
						null
				),
				new ActualIssueCreationPolicy("R_1", "collaborators_only"),
				new ActualSponsorships("R_1", true),
				Map.of(),
				Set.of(),
				new ActualCodeScanningDefaultSetupOptions(
						"extended",
						"remote_and_local",
						"labeled",
						"codeql"
				),
				List.of(
						new ActualActionsPolicy(
								1L,
								"ci",
								"evaluate",
								List.of(".github/workflows/ci.yaml"),
								List.of(".github/workflows/x*"),
								List.of("push"),
								true,
								List.of(
										new ActualActionsPolicy.Actor(
												1L,
												"User"
										)
								),
								List.of(),
								null,
								Set.of()
						)
				),
				Reading.of(new ActualRepositoryAiScan(true, true, true))
		);
	}

	/** Every {@code repositoryMembers} field, off its default. */
	private static ActualRepository allDriftedRepository(
			RepositoryVisibility visibility
	) {
		return new ActualRepository(
				false,
				true,
				"Widgets, Inc.",
				"https://example.com",
				visibility,
				"develop",
				List.of("alpha", "zebra"),
				false,
				false,
				false,
				true,
				false,
				"collaborators_only",
				true,
				false,
				true,
				false,
				false,
				false,
				true,
				true,
				true,
				SquashMergeCommitTitle.PR_TITLE,
				SquashMergeCommitMessage.PR_BODY,
				MergeCommitTitle.PR_TITLE,
				MergeCommitMessage.PR_BODY
		);
	}

	private static ActualSecurityAndAnalysis allDriftedSecurityAndAnalysis() {
		return new ActualSecurityAndAnalysis(
				false,
				false,
				true,
				true,
				true,
				true,
				true,
				true,
				true,
				List.of(new BypassReviewer("TEAM", 2L, "ALWAYS"))
		);
	}

	/** A repository whose only drifted field is {@code archived} itself. */
	private static RepositoryState archivedRepositoryState() {
		ActualRepository base = allDriftedRepository(
				RepositoryVisibility.PRIVATE
		);
		ActualRepository archived = new ActualRepository(
				true,
				base.organizationOwned(),
				base.description(),
				base.homepage(),
				base.visibility(),
				base.defaultBranch(),
				base.topics(),
				base.hasIssues(),
				base.hasProjects(),
				base.hasWiki(),
				base.hasDiscussions(),
				base.hasPullRequests(),
				base.pullRequestCreationPolicy(),
				base.isTemplate(),
				base.allowForking(),
				base.webCommitSignoffRequired(),
				base.allowMergeCommit(),
				base.allowSquashMerge(),
				base.allowRebaseMerge(),
				base.allowAutoMerge(),
				base.allowUpdateBranch(),
				base.deleteBranchOnMerge(),
				base.squashMergeCommitTitle(),
				base.squashMergeCommitMessage(),
				base.mergeCommitTitle(),
				base.mergeCommitMessage()
		);
		return new RepositoryState(
				new RepoRef("acme", "widget"),
				archived,
				allDriftedSecurityAndAnalysis(),
				true,
				true,
				true,
				true,
				true,
				Map.of(),
				List.of(),
				List.of(),
				Map.of(),
				Map.of(),
				new ActualWorkflowPermissions(
						DefaultWorkflowPermissions.WRITE,
						true
				),
				Optional.empty()
		);
	}

	// ─── Ruleset fixture ─────────────────────────────────────────────────

	/**
	 * Every field {@code Drifty.Ruleset} declares, off its schema default, with
	 * an empty repository selection — the shape a repository ruleset has, since
	 * it has no such conditions at all.
	 */
	private static ActualRuleset allDriftedRuleset() {
		return allDriftedRuleset(RepositoryCondition.NONE);
	}

	/**
	 * The same fixture with {@code Drifty.OrgRuleset}'s own fields also off
	 * their default, though GitHub never answers all of them at once.
	 */
	private static ActualRuleset allDriftedOrgRuleset() {
		var condition = new RepositoryCondition.Property(
				"team",
				Set.of("platform"),
				"system"
		);
		return allDriftedRuleset(
				new RepositoryCondition(
						new RepositoryCondition.ByName(
								Set.of("service-*"),
								Set.of("legacy-*"),
								true
						),
						new RepositoryCondition.Selected(
								Set.of("api"),
								Set.of()
						),
						new RepositoryCondition.ByProperty(
								Set.of(condition),
								Set.of(condition)
						)
				)
		);
	}

	/**
	 * Every field {@code Drifty.Ruleset} declares, off its schema default,
	 * including the nested {@code pullRequest}, {@code mergeQueue} and
	 * {@code requiredStatusChecks} sub-fields their own render reaches — see
	 * {@code everyRulesetFieldIsEmittedForAnAllDriftedRuleset}.
	 */
	private static ActualRuleset allDriftedRuleset(
			RepositoryCondition repositories
	) {
		return new ActualRuleset(
				1L,
				"protect-main",
				"tag",
				"evaluate",
				Set.of("refs/heads/main"),
				Set.of("refs/heads/release-*"),
				true,
				true,
				true,
				true,
				true,
				true,
				true,
				true,
				true,
				// appId non-null, unlike the schema's default of omitting
				// it, so StatusCheck.appId itself renders.
				Set.of(new StatusCheck("build", 15)),
				new ActualRuleset.PullRequest(
						1,
						true,
						true,
						true,
						false,
						true,
						Set.of("squash"),
						true,
						Set.of(new ActualRuleset.DismissalActor("Team", 3L)),
						Set.of(
								new ActualRuleset.RequiredReviewer(
										4L,
										Set.of("src/**"),
										1
								)
						)
				),
				Set.of(
						new ActualRuleset.CodeScanningTool(
								"codeql",
								"all",
								"critical"
						)
				),
				Set.of("production"),
				new ActualRuleset.RulePattern("no-wip", true, "regex", "^wip:"),
				new ActualRuleset.RulePattern(
						"corp-email",
						true,
						"ends_with",
						"@example.com"
				),
				new ActualRuleset.RulePattern(
						"corp-email",
						true,
						"ends_with",
						"@example.com"
				),
				new ActualRuleset.RulePattern(
						"release-branch",
						false,
						"starts_with",
						"release/"
				),
				new ActualRuleset.RulePattern(
						"version-tag",
						false,
						"starts_with",
						"v"
				),
				// Every field here differs from MergeQueueRule's default
				// (60, ALLGREEN, 5, 5, MERGE, 1, 5); an earlier draft of
				// this fixture matched the default on all seven, so
				// mergeQueue rendered as an empty block and none of its
				// field names ever appeared in the output.
				new ActualRuleset.MergeQueue(
						30,
						"HEADGREEN",
						10,
						10,
						"SQUASH",
						2,
						10
				),
				Set.of(
						new ActualRuleset.Workflow("a.yml", 42L, null, "abc123")
				),
				true,
				Set.of("secrets.yml"),
				Set.of("secrets.example.yml"),
				255,
				Set.of(".exe"),
				100,
				Set.of("assets/**"),
				"warnings",
				new ActualRuleset.CodeCoverage(2.5, 80.0),
				new ActualRuleset.CopilotCodeReview(true, true),
				true,
				Set.of(),
				List.of(new ActualRuleset.BypassActor("Team", 7L, "always")),
				Set.of(),
				repositories
		);
	}

	/**
	 * A ruleset with every field at its schema default except {@code target},
	 * for every repository. Used only to populate a collection whose own field
	 * coverage is not what the test is checking — {@code allDriftedRuleset} is.
	 */
	private static ActualRuleset minimalRuleset(String name, String target) {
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
				)
		);
	}

}
