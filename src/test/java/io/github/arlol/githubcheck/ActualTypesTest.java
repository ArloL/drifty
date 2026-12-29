package io.github.arlol.githubcheck;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;

import io.github.arlol.githubcheck.actual.ActualCodeSecurityConfiguration;
import io.github.arlol.githubcheck.actual.ActualCustomProperty;
import io.github.arlol.githubcheck.actual.ActualCustomPropertyValue;
import io.github.arlol.githubcheck.actual.ActualEnvironment;
import io.github.arlol.githubcheck.actual.ActualOrgActionsPermissions;
import io.github.arlol.githubcheck.actual.ActualOrganization;
import io.github.arlol.githubcheck.actual.ActualPages;
import io.github.arlol.githubcheck.actual.ActualRepository;
import io.github.arlol.githubcheck.actual.ActualRuleset;
import io.github.arlol.githubcheck.actual.ActualSecurityAndAnalysis;
import io.github.arlol.githubcheck.actual.ActualWorkflow;
import io.github.arlol.githubcheck.actual.RepositoryCondition;
import io.github.arlol.githubcheck.actual.StatusCheck;
import io.github.arlol.githubcheck.client.DependabotRunnerSettingsResponse;
import io.github.arlol.githubcheck.client.ActionsEnabledRepositories;
import io.github.arlol.githubcheck.client.AllowedActions;
import io.github.arlol.githubcheck.client.BranchPolicyType;
import io.github.arlol.githubcheck.client.BranchProtectionResponse;
import io.github.arlol.githubcheck.client.CodeSecurityConfigurationResponse;
import io.github.arlol.githubcheck.client.CollaboratorResponse;
import io.github.arlol.githubcheck.client.CustomPropertyResponse;
import io.github.arlol.githubcheck.client.CustomPropertyValueResponse;
import io.github.arlol.githubcheck.client.DeploymentBranchPolicyResponse;
import io.github.arlol.githubcheck.client.EnvironmentDetailsResponse;
import io.github.arlol.githubcheck.client.EnvironmentReviewerType;
import io.github.arlol.githubcheck.client.MergeCommitMessage;
import io.github.arlol.githubcheck.client.OrgActionsPermissionsResponse;
import io.github.arlol.githubcheck.client.OrganizationResponse;
import io.github.arlol.githubcheck.client.PagesBuildType;
import io.github.arlol.githubcheck.client.PagesResponse;
import io.github.arlol.githubcheck.client.Permissions;
import io.github.arlol.githubcheck.client.RepoTeamResponse;
import io.github.arlol.githubcheck.client.RepositoryDetailsResponse;
import io.github.arlol.githubcheck.client.RepositoryVisibility;
import io.github.arlol.githubcheck.client.Rule;
import io.github.arlol.githubcheck.client.RulePatternOperator;
import io.github.arlol.githubcheck.client.RulesetDetailsResponse;
import io.github.arlol.githubcheck.client.RulesetEnforcement;
import io.github.arlol.githubcheck.client.RulesetTarget;
import io.github.arlol.githubcheck.client.Secret;
import io.github.arlol.githubcheck.client.SquashMergeCommitTitle;
import io.github.arlol.githubcheck.client.WebhookResponse;
import io.github.arlol.githubcheck.client.WorkflowPermissions;
import io.github.arlol.githubcheck.client.WorkflowResponse;
import io.github.arlol.githubcheck.client.WorkflowState;

/**
 * ActualTypes is where all knowledge of GitHub's wire format now lives, so the
 * shapes it has to cope with are worth pinning here rather than being
 * rediscovered through whichever drift group happens to exercise them: rules
 * that carry their value in differently-named nested parameters, sections and
 * toggles GitHub omits instead of returning empty or disabled, the two shapes
 * required status checks come back in, nulls that stand for an empty string,
 * and a wait timer buried in a list of typed protection rules.
 */
class ActualTypesTest {

	private static final ObjectMapper MAPPER = new ObjectMapper()
			.setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
			.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
			.configure(
					DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
					false
			);

	// ─── Rulesets
	// ──────────────────────────────────────────────────────────

	@Test
	void readsEachPatternRuleFromItsOwnParameters() {
		ActualRuleset ruleset = ruleset(
				new Rule.CommitMessagePattern(patternParameters("^feat")),
				new Rule.CommitAuthorEmailPattern(
						patternParameters("@example")
				),
				new Rule.CommitterEmailPattern(patternParameters("@corp")),
				new Rule.BranchNamePattern(patternParameters("^release/")),
				new Rule.TagNamePattern(patternParameters("^v"))
		);

		assertThat(ruleset.commitMessagePattern())
				.isEqualTo(rulePattern("^feat"));
		assertThat(ruleset.commitAuthorEmailPattern())
				.isEqualTo(rulePattern("@example"));
		assertThat(ruleset.committerEmailPattern())
				.isEqualTo(rulePattern("@corp"));
		assertThat(ruleset.branchNamePattern())
				.isEqualTo(rulePattern("^release/"));
		assertThat(ruleset.tagNamePattern()).isEqualTo(rulePattern("^v"));
	}

	/**
	 * The name, negate flag and operator matter to what the rule actually does,
	 * so a translation that flattened them to the pattern text alone — what
	 * this read before {@code ActualRuleset.RulePattern} existed — would leave
	 * nothing for the export to write back but a note, and the fix that clears
	 * the resulting drift a full {@code PUT} rebuilds from the config alone.
	 */
	@Test
	void patternRuleCarriesNameNegateAndOperator() {
		ActualRuleset ruleset = ruleset(
				new Rule.CommitMessagePattern(
						new Rule.PatternParameters(
								"no-wip",
								true,
								RulePatternOperator.REGEX,
								"^wip:"
						)
				)
		);

		assertThat(ruleset.commitMessagePattern()).isEqualTo(
				new ActualRuleset.RulePattern("no-wip", true, "regex", "^wip:")
		);
	}

	/**
	 * GitHub omits {@code negate} rather than answering {@code false}, the same
	 * as {@code mode} on a secret scanning bypass reviewer.
	 */
	@Test
	void patternRuleNegateDefaultsToFalseWhenGitHubOmitsIt() {
		ActualRuleset ruleset = ruleset(
				new Rule.CommitMessagePattern(
						new Rule.PatternParameters(
								null,
								null,
								RulePatternOperator.CONTAINS,
								"wip"
						)
				)
		);

		assertThat(ruleset.commitMessagePattern().negate()).isFalse();
	}

	@Test
	void patternRulesAreNullWhenTheRuleIsAbsent() {
		ActualRuleset ruleset = ruleset();

		assertThat(ruleset.commitMessagePattern()).isNull();
		assertThat(ruleset.commitAuthorEmailPattern()).isNull();
		assertThat(ruleset.committerEmailPattern()).isNull();
		assertThat(ruleset.branchNamePattern()).isNull();
		assertThat(ruleset.tagNamePattern()).isNull();
	}

	@Test
	void patternRuleIsNullWhenPresentWithoutParameters() {
		ActualRuleset ruleset = ruleset(new Rule.CommitMessagePattern(null));

		assertThat(ruleset.commitMessagePattern()).isNull();
	}

	@Test
	void readsRequiredDeployments() {
		ActualRuleset ruleset = ruleset(
				new Rule.RequiredDeployments(
						new Rule.RequiredDeployments.Parameters(
								List.of("production", "staging")
						)
				)
		);

		assertThat(ruleset.requiredDeployments())
				.containsExactlyInAnyOrder("production", "staging");
	}

	@Test
	void requiredDeploymentsIsEmptyWhenParametersAreAbsent() {
		assertThat(
				ruleset(new Rule.RequiredDeployments(null))
						.requiredDeployments()
		).isEmpty();
	}

	@Test
	void aRulesetWithNoRulesHasEverythingOff() {
		var response = new RulesetDetailsResponse(
				7L,
				"empty",
				RulesetTarget.BRANCH,
				RulesetEnforcement.ACTIVE,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null
		);

		ActualRuleset ruleset = ActualTypes.ruleset(response);

		assertThat(ruleset.id()).isEqualTo(7L);
		assertThat(ruleset.name()).isEqualTo("empty");
		assertThat(ruleset.includePatterns()).isEmpty();
		assertThat(ruleset.creation()).isFalse();
		assertThat(ruleset.deletion()).isFalse();
		assertThat(ruleset.update()).isFalse();
		assertThat(ruleset.requiredSignatures()).isFalse();
		assertThat(ruleset.requiredLinearHistory()).isFalse();
		assertThat(ruleset.noForcePushes()).isFalse();
		assertThat(ruleset.requiredStatusChecks()).isEmpty();
		assertThat(ruleset.pullRequest()).isNull();
		assertThat(ruleset.target()).isEqualTo("branch");
		assertThat(ruleset.enforcement()).isEqualTo("active");
		assertThat(ruleset.mergeQueue()).isNull();
		assertThat(ruleset.workflows()).isEmpty();
		assertThat(ruleset.repositories()).isEqualTo(RepositoryCondition.NONE);
		assertThat(ruleset.requiredCodeScanningTools()).isEmpty();
		// Left out by GitHub, which is not the same as empty.
		assertThat(ruleset.bypassActors()).isNull();
	}

	@Test
	void readsBypassActors() {
		var response = new RulesetDetailsResponse(
				1L,
				"rs",
				RulesetTarget.BRANCH,
				RulesetEnforcement.ACTIVE,
				null,
				null,
				null,
				null,
				null,
				null,
				List.of(
						new RulesetDetailsResponse.BypassActor(
								5L,
								"Team",
								RulesetDetailsResponse.BypassActor.BypassMode.ALWAYS
						)
				),
				null,
				List.of()
		);

		assertThat(ActualTypes.ruleset(response).bypassActors()).singleElement()
				.hasToString("Team:5:always");
	}

	@Test
	void ruleset_tellsAnActorOfAnUnknownKindFromTheOthers() throws Exception {
		var ruleset = ActualTypes.ruleset(
				MAPPER.readValue(
						"""
								{"id": 1, "name": "r", "target": "branch",
								 "enforcement": "active", "rules": [],
								 "bypass_actors": [
								   {"actor_id": 5, "actor_type": "Team", "bypass_mode": "always"},
								   {"actor_id": 42, "actor_type": "EnterpriseRole", "bypass_mode": "exempt"},
								   {"bypass_mode": "always"}]}
								""",
						RulesetDetailsResponse.class
				)
		);

		assertThat(ruleset.bypassActors()).singleElement()
				.hasToString("Team:5:always");
		assertThat(ruleset.unknownBypassActors()).containsExactlyInAnyOrder(
				"EnterpriseRole:42:exempt",
				"an actor GitHub does not name"
		);
	}

	// ─── Branch protection
	// ──────────────────────────────────────────────

	@Test
	void readsLegacyContextsStyleStatusChecks() {
		var protection = protectionWithStatusChecks(
				new BranchProtectionResponse.RequiredStatusChecks(
						null,
						null,
						false,
						List.of(),
						List.of("build", "test"),
						null
				)
		);

		assertThat(
				ActualTypes.branchProtection(protection).requiredStatusChecks()
		).containsExactlyInAnyOrder(
				new StatusCheck("build", null),
				new StatusCheck("test", null)
		);
	}

	@Test
	void checksStyleStatusChecksWinOverContexts() {
		var protection = protectionWithStatusChecks(
				new BranchProtectionResponse.RequiredStatusChecks(
						null,
						null,
						true,
						List.of(
								new BranchProtectionResponse.RequiredStatusChecks.StatusCheck(
										"build",
										42
								)
						),
						List.of("ignored"),
						null
				)
		);

		var actual = ActualTypes.branchProtection(protection);

		assertThat(actual.requiredStatusChecks())
				.containsExactly(new StatusCheck("build", 42));
		assertThat(actual.strictStatusChecks()).isTrue();
	}

	@Test
	void omittedSectionsReadAsDisabledRatherThanThrowing() {
		var protection = new BranchProtectionResponse(
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				"main",
				null,
				null,
				null,
				null
		);

		var actual = ActualTypes.branchProtection(protection);

		assertThat(actual.enforceAdmins()).isFalse();
		assertThat(actual.requiredLinearHistory()).isFalse();
		assertThat(actual.allowForcePushes()).isFalse();
		assertThat(actual.requireConversationResolution()).isFalse();
		assertThat(actual.strictStatusChecks()).isFalse();
		assertThat(actual.requiredStatusChecks()).isEmpty();
		assertThat(actual.pullRequestReviews()).isEmpty();
		assertThat(actual.restrictions()).isEmpty();
	}

	// ─── Repository
	// ──────────────────────────────────────────────────────────

	@Test
	void unsetDescriptionAndHomepageReadAsEmptyStrings() {
		// GitHub sends null for both; the config spells the same thing "".
		ActualRepository repo = repository("""
				{"description": null, "homepage": null, "topics": null}
				""");

		assertThat(repo.description()).isEmpty();
		assertThat(repo.homepage()).isEmpty();
		assertThat(repo.topics()).isEmpty();
	}

	@Test
	void organisationOwnershipComesFromTheOwnerType() {
		assertThat(repository("""
				{"owner": {"login": "acme", "type": "Organization"}}
				""").organizationOwned()).isTrue();
		assertThat(repository("""
				{"owner": {"login": "me", "type": "User"}}
				""").organizationOwned()).isFalse();
		assertThat(repository("{}").organizationOwned()).isFalse();
	}

	/** GitHub's spec makes both optional, so absent is not {@code false}. */
	@Test
	void pullRequestSettingsGitHubLeavesOutReadAsUnknown() {
		ActualRepository repo = repository("{}");

		assertThat(repo.hasPullRequests()).isNull();
		assertThat(repo.pullRequestCreationPolicy()).isNull();
	}

	@Test
	void readsTheManagedRepositorySettings() {
		ActualRepository repo = repository("""
				{
					"archived": true,
					"description": "A project",
					"homepage": "https://example.com",
					"visibility": "private",
					"default_branch": "trunk",
					"topics": ["java"],
					"has_discussions": true,
					"has_pull_requests": false,
					"pull_request_creation_policy": "collaborators_only",
					"allow_auto_merge": true,
					"squash_merge_commit_title": "PR_TITLE",
					"merge_commit_message": "BLANK"
				}
				""");

		assertThat(repo.archived()).isTrue();
		assertThat(repo.description()).isEqualTo("A project");
		assertThat(repo.homepage()).isEqualTo("https://example.com");
		assertThat(repo.visibility()).isEqualTo(RepositoryVisibility.PRIVATE);
		assertThat(repo.defaultBranch()).isEqualTo("trunk");
		assertThat(repo.topics()).containsExactly("java");
		assertThat(repo.hasDiscussions()).isTrue();
		assertThat(repo.hasPullRequests()).isFalse();
		assertThat(repo.pullRequestCreationPolicy())
				.isEqualTo("collaborators_only");
		assertThat(repo.allowAutoMerge()).isTrue();
		assertThat(repo.squashMergeCommitTitle())
				.isEqualTo(SquashMergeCommitTitle.PR_TITLE);
		assertThat(repo.mergeCommitMessage())
				.isEqualTo(MergeCommitMessage.BLANK);
	}

	// ─── Security and analysis
	// ──────────────────────────────────────────────────────────

	@Test
	void aMissingSecurityBlockReadsAsEverythingOff() {
		ActualSecurityAndAnalysis security = securityAndAnalysis("{}");

		assertThat(security.secretScanning()).isFalse();
		assertThat(security.secretScanningPushProtection()).isFalse();
		assertThat(security.secretScanningNonProviderPatterns()).isFalse();
		assertThat(security.secretScanningValidityChecks()).isFalse();
		assertThat(security.advancedSecurity()).isFalse();
		assertThat(security.secretScanningAiDetection()).isFalse();
		assertThat(security.secretScanningDelegatedAlertDismissal()).isFalse();
		assertThat(security.secretScanningDelegatedBypass()).isFalse();
		assertThat(security.bypassReviewers()).isEmpty();
	}

	@Test
	void anOmittedToggleReadsAsOffNextToAnEnabledOne() {
		ActualSecurityAndAnalysis security = securityAndAnalysis("""
				{
					"security_and_analysis": {
						"secret_scanning": {"status": "enabled"},
						"advanced_security": {"status": "disabled"}
					}
				}
				""");

		assertThat(security.secretScanning()).isTrue();
		assertThat(security.advancedSecurity()).isFalse();
		assertThat(security.secretScanningPushProtection()).isFalse();
	}

	@Test
	void readsDelegatedBypassReviewers() {
		ActualSecurityAndAnalysis security = securityAndAnalysis(
				"""
						{
							"security_and_analysis": {
								"secret_scanning_delegated_bypass": {"status": "enabled"},
								"secret_scanning_delegated_bypass_options": {
									"reviewers": [
										{"reviewer_id": 7, "reviewer_type": "TEAM"},
										{"reviewer_id": 9, "reviewer_type": "ROLE", "mode": "EXEMPT"}
									]
								}
							}
						}
						"""
		);

		assertThat(security.secretScanningDelegatedBypass()).isTrue();
		assertThat(security.bypassReviewers()).containsExactly(
				new ActualSecurityAndAnalysis.BypassReviewer(
						"TEAM",
						7,
						"ALWAYS"
				),
				new ActualSecurityAndAnalysis.BypassReviewer(
						"ROLE",
						9,
						"EXEMPT"
				)
		);
	}

	// ─── Pages
	// ──────────────────────────────────────────────────────────

	@Test
	void pagesBuildTypeIsTheConfigsSpellingAndSourceIsOptional() {
		ActualPages legacy = ActualTypes.pages(
				pages(
						PagesBuildType.LEGACY,
						new PagesResponse.Source("gh-pages", "/docs"),
						true
				)
		);
		ActualPages workflow = ActualTypes
				.pages(pages(PagesBuildType.WORKFLOW, null, false));

		assertThat(legacy.buildType()).isEqualTo("legacy");
		assertThat(legacy.source())
				.contains(new ActualPages.Source("gh-pages", "/docs"));
		assertThat(legacy.httpsEnforced()).isTrue();
		assertThat(workflow.buildType()).isEqualTo("workflow");
		assertThat(workflow.source()).isEmpty();
		assertThat(workflow.httpsEnforced()).isFalse();
	}

	@ParameterizedTest
	@CsvSource(
			nullValues = "null",
			value = { "null, ''", "'', ''",
					"docs.example.com, docs.example.com",
					"Docs.Example.com., docs.example.com" }
	)
	void aSitesDomainHasOneSpelling(String cname, String expected) {
		assertThat(
				ActualTypes.pages(
						pages(PagesBuildType.WORKFLOW, null, true, cname)
				).cname()
		).isEqualTo(expected);
	}

	@Test
	void httpsMissingFromTheAnswerIsUnknown() {
		assertThat(
				ActualTypes.pages(pages(PagesBuildType.WORKFLOW, null, null))
						.httpsEnforced()
		).isNull();
	}

	@Test
	void aSiteThatPredatesBuildTypesHasNone() {
		assertThat(ActualTypes.pages(pages(null, null, true)).buildType())
				.isNull();
	}

	// ─── Environments
	// ──────────────────────────────────────────────────────────

	@Test
	void readsTheWaitTimerFromItsProtectionRule() {
		var response = new EnvironmentDetailsResponse(
				"production",
				List.of(
						new EnvironmentDetailsResponse.ProtectionRule(
								EnvironmentDetailsResponse.ProtectionRuleType.REQUIRED_REVIEWERS,
								null,
								true,
								List.of(
										new EnvironmentDetailsResponse.Reviewer(
												EnvironmentReviewerType.USER,
												new EnvironmentDetailsResponse.ReviewerEntity(
														1L,
														"alice",
														null
												)
										),
										new EnvironmentDetailsResponse.Reviewer(
												EnvironmentReviewerType.TEAM,
												new EnvironmentDetailsResponse.ReviewerEntity(
														2L,
														null,
														"ops"
												)
										)
								)
						),
						new EnvironmentDetailsResponse.ProtectionRule(
								EnvironmentDetailsResponse.ProtectionRuleType.WAIT_TIMER,
								30,
								null,
								null
						)
				),
				new EnvironmentDetailsResponse.DeploymentBranchPolicy(
						true,
						false
				),
				false
		);

		ActualEnvironment environment = ActualTypes.environment(response);

		assertThat(environment.waitTimer()).isEqualTo(30);
		assertThat(environment.preventSelfReview()).isTrue();
		assertThat(environment.adminsCanBypass()).isFalse();
		assertThat(environment.reviewers())
				.containsExactlyInAnyOrder("User:alice", "Team:ops");
		assertThat(environment.protectedBranches()).isTrue();
		assertThat(environment.customBranchPolicies()).isFalse();
		assertThat(environment.branchPolicies()).isEmpty();
	}

	@Test
	void branchPoliciesKeepTheirIdAndRenderAsTypeAndName() {
		ActualEnvironment environment = ActualTypes.environment(
				new EnvironmentDetailsResponse(
						"production",
						null,
						new EnvironmentDetailsResponse.DeploymentBranchPolicy(
								false,
								true
						),
						true
				),
				List.of(
						new DeploymentBranchPolicyResponse(
								7L,
								"release/*",
								BranchPolicyType.BRANCH
						),
						new DeploymentBranchPolicyResponse(
								8L,
								"v*",
								BranchPolicyType.TAG
						)
				)
		);

		assertThat(environment.customBranchPolicies()).isTrue();
		assertThat(environment.branchPolicies())
				.extracting(ActualEnvironment.BranchPolicy::id)
				.containsExactly(7L, 8L);
		assertThat(environment.branchPolicies()).extracting(Object::toString)
				.containsExactly("branch:release/*", "tag:v*");
	}

	@Test
	void anUnprotectedEnvironmentHasNoWaitAndNoPolicy() {
		ActualEnvironment environment = ActualTypes.environment(
				new EnvironmentDetailsResponse("production", null, null, null)
		);

		assertThat(environment.waitTimer()).isZero();
		assertThat(environment.adminsCanBypass()).isNull();
		assertThat(environment.protectedBranches()).isFalse();
		assertThat(environment.customBranchPolicies()).isFalse();
	}

	// ─── What a repository cannot have
	// ──────────────────────────────────────────────────────────

	@Test
	void aPublicRepositoryHasEverySecurityToggle() {
		assertThat(
				ActualTypes.securityAndAnalysisUnavailable(
						details(
								"""
										{"visibility": "public", "owner": {"login": "me", "type": "User"}}
										"""
						)
				)
		).isNull();
	}

	/**
	 * Issue #202: a personal account's private repository reads its secret
	 * scanning as off, and no write can turn it on.
	 */
	@Test
	void aPersonalAccountsPrivateRepositoryHasNone() {
		assertThat(
				ActualTypes.securityAndAnalysisUnavailable(
						details(
								"""
										{
										  "visibility": "private",
										  "owner": {"login": "me", "type": "User"},
										  "security_and_analysis": {"secret_scanning": {"status": "disabled"}}
										}
										"""
						)
				)
		).contains("only to organizations");
	}

	@Test
	void anOrganizationsPrivateRepositoryWithoutTheSectionHasNone() {
		assertThat(
				ActualTypes.securityAndAnalysisUnavailable(
						details(
								"""
										{"visibility": "private", "owner": {"login": "org", "type": "Organization"}}
										"""
						)
				)
		).contains("no security_and_analysis");
	}

	@Test
	void anOrganizationsPrivateRepositoryWithTheSectionMayHaveThem() {
		assertThat(
				ActualTypes.securityAndAnalysisUnavailable(
						details(
								"""
										{
										  "visibility": "private",
										  "owner": {"login": "org", "type": "Organization"},
										  "security_and_analysis": {"secret_scanning": {"status": "disabled"}}
										}
										"""
						)
				)
		).isNull();
	}

	// ─── Secrets and workflow permissions
	// ──────────────────────────────────────────────────────────

	@Test
	void secretsKeepTheirNameAndUpdateTimestamp() {
		var secret = ActualTypes.secret(
				new Secret(
						"TOKEN",
						"2023-01-01T00:00:00Z",
						"2024-01-01T00:00:00Z"
				)
		);

		assertThat(secret.name()).isEqualTo("TOKEN");
		assertThat(secret.updatedAt()).isEqualTo("2024-01-01T00:00:00Z");
	}

	@Test
	void readsWorkflowPermissions() {
		var permissions = ActualTypes.workflowPermissions(
				new WorkflowPermissions(
						WorkflowPermissions.DefaultWorkflowPermissions.READ,
						true
				)
		);

		assertThat(permissions.defaultWorkflowPermissions())
				.isEqualTo(WorkflowPermissions.DefaultWorkflowPermissions.READ);
		assertThat(permissions.canApprovePullRequestReviews()).isTrue();
	}

	// ─── Fixtures
	// ──────────────────────────────────────────────────────────

	private static ActualRepository repository(String detailsJson) {
		return ActualTypes.repository(details(detailsJson));
	}

	private static ActualSecurityAndAnalysis securityAndAnalysis(
			String detailsJson
	) {
		return ActualTypes.securityAndAnalysis(details(detailsJson));
	}

	private static RepositoryDetailsResponse details(String json) {
		try {
			// GitHub names the default branch in every answer.
			return MAPPER.readValue(
					json.replaceFirst(
							"\\{",
							"{\"default_branch\": \"main\""
									+ (json.strip().equals("{}") ? "" : ",")
					),
					RepositoryDetailsResponse.class
			);
		} catch (Exception e) {
			throw new RuntimeException(e);
		}
	}

	private static PagesResponse pages(
			PagesBuildType buildType,
			PagesResponse.Source source,
			Boolean httpsEnforced
	) {
		return pages(buildType, source, httpsEnforced, null);
	}

	private static PagesResponse pages(
			PagesBuildType buildType,
			PagesResponse.Source source,
			Boolean httpsEnforced,
			String cname
	) {
		return new PagesResponse(
				null,
				PagesResponse.Status.BUILT,
				cname,
				false,
				null,
				buildType,
				source,
				true,
				null,
				null,
				null,
				httpsEnforced
		);
	}

	private static ActualRuleset ruleset(Rule... rules) {
		return ActualTypes.ruleset(
				new RulesetDetailsResponse(
						1L,
						"rs",
						RulesetTarget.BRANCH,
						RulesetEnforcement.ACTIVE,
						null,
						null,
						null,
						null,
						null,
						null,
						List.of(),
						null,
						List.of(rules)
				)
		);
	}

	private static Rule.PatternParameters patternParameters(String pattern) {
		return new Rule.PatternParameters(
				null,
				false,
				RulePatternOperator.STARTS_WITH,
				pattern
		);
	}

	private static ActualRuleset.RulePattern rulePattern(String pattern) {
		return new ActualRuleset.RulePattern(
				null,
				false,
				"starts_with",
				pattern
		);
	}

	private static BranchProtectionResponse protectionWithStatusChecks(
			BranchProtectionResponse.RequiredStatusChecks checks
	) {
		return new BranchProtectionResponse(
				null,
				null,
				new BranchProtectionResponse.EnforceAdmins(null, false),
				new BranchProtectionResponse.RequiredLinearHistory(false),
				new BranchProtectionResponse.AllowForcePushes(false),
				null,
				null,
				null,
				checks,
				null,
				null,
				"main",
				null,
				null,
				null,
				null
		);
	}

	@Test
	void organization_normalisesNullsAndMissingFlags() {
		var response = new OrganizationResponse(
				"my-org",
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				"read",
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				"main",
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null
		);

		ActualOrganization actual = ActualTypes.organization(response);

		assertThat(actual.description()).isEmpty();
		assertThat(actual.displayName()).isEmpty();
		assertThat(actual.websiteUrl()).isEmpty();
		assertThat(actual.secretScanningPushProtectionCustomLink()).isEmpty();
		assertThat(actual.billingEmail()).isNull();
		assertThat(actual.membersCanCreatePages()).isFalse();
		assertThat(actual.defaultRepositoryBranch()).isEqualTo("main");
	}

	@Test
	void orgActionsPermissions_keepsSelectedActionsOnlyWhenSelected() {
		var response = new OrgActionsPermissionsResponse(
				ActionsEnabledRepositories.ALL,
				AllowedActions.ALL,
				false
		);

		ActualOrgActionsPermissions actual = ActualTypes
				.orgActionsPermissions(response, null, List.of());

		assertThat(actual.selectedActions()).isNull();
		assertThat(actual.shaPinningRequired()).isFalse();
	}

	@Test
	void orgActionsPermissions_doesNotTakeThePinningForOffWhileActionsIs() {
		assertThat(
				ActualTypes
						.orgActionsPermissions(
								new OrgActionsPermissionsResponse(
										ActionsEnabledRepositories.NONE,
										null,
										false
								),
								null,
								List.of()
						)
						.shaPinningRequired()
		).isNull();
	}

	/**
	 * {@code default_value} and a repository's {@code value} are a string or a
	 * list depending on the property type, and each has its own field on the
	 * actual side; a null description reads as {@code ""}.
	 */
	@Test
	void customPropertyDefaultsAndValuesSplitByShape() throws Exception {
		var multi = MAPPER.readValue(
				"""
						{"property_name": "tags", "source_type": "organization", "value_type": "multi_select",
						 "required": false, "default_value": ["a", "b"], "description": null,
						 "allowed_values": ["a", "b", "c"], "values_editable_by": "org_and_repo_actors"}
						""",
				CustomPropertyResponse.class
		);
		var single = MAPPER.readValue(
				"""
						{"property_name": "tier", "source_type": "organization", "value_type": "string",
						 "required": true, "default_value": "gold", "description": "the tier",
						 "values_editable_by": "org_actors"}
						""",
				CustomPropertyResponse.class
		);

		assertThat(ActualTypes.customProperty(multi)).isEqualTo(
				new ActualCustomProperty(
						"tags",
						"multi_select",
						false,
						null,
						List.of("a", "b"),
						"",
						List.of("a", "b", "c"),
						"org_and_repo_actors",
						null,
						null
				)
		);
		assertThat(ActualTypes.customProperty(single)).isEqualTo(
				new ActualCustomProperty(
						"tier",
						"string",
						true,
						"gold",
						List.of(),
						"the tier",
						List.of(),
						"org_actors",
						null,
						null
				)
		);

		var value = MAPPER.readValue("""
				{"property_name": "tags", "value": ["x"]}
				""", CustomPropertyValueResponse.class);
		assertThat(ActualTypes.customPropertyValue(value)).isEqualTo(
				new ActualCustomPropertyValue("tags", null, List.of("x"))
		);
		var unset = MAPPER.readValue("""
				{"property_name": "tier", "value": null}
				""", CustomPropertyValueResponse.class);
		assertThat(ActualTypes.customPropertyValue(unset)).isEqualTo(
				new ActualCustomPropertyValue("tier", null, List.of())
		);
	}

	@Test
	void dependabotRunner_readsABlankGroupAsNone() {
		var response = new DependabotRunnerSettingsResponse(
				"labeled",
				List.of("linux"),
				" "
		);

		assertThat(ActualTypes.dependabotRunner(response).runnerGroup())
				.isNull();
	}

	// ─── Code security configurations
	// ──────────────────────────────────────────────────────────

	/**
	 * The option objects arrive flattened: a missing runner object is
	 * {@code not_set} with no label, and a reviewer without a {@code mode} gets
	 * the schema's default.
	 */
	@Test
	void codeSecurityConfiguration_flattensTheOptionObjects() throws Exception {
		var withoutOptions = MAPPER.readValue("""
				{"id": 1, "name": "bare", "target_type": "organization"}
				""", CodeSecurityConfigurationResponse.class);
		var withOptions = MAPPER.readValue(
				"""
						{"id": 2, "name": "full", "target_type": "organization",
						 "secret_scanning_extended_metadata": "enabled",
						 "code_scanning_default_setup_options": {"runner_type": "labeled", "runner_label": "gpu"},
						 "secret_scanning_delegated_bypass_options": {"reviewers": [
						   {"reviewer_id": 5, "reviewer_type": "TEAM", "security_configuration_id": 2},
						   {"reviewer_id": 9, "reviewer_type": "ROLE", "mode": "EXEMPT"}]}}
						""",
				CodeSecurityConfigurationResponse.class
		);

		var bare = ActualTypes
				.codeSecurityConfiguration(withoutOptions, null, List.of());
		var full = ActualTypes
				.codeSecurityConfiguration(withOptions, null, List.of());

		var nobody = ActualTypes.codeSecurityConfiguration(MAPPER.readValue("""
				{"id": 3, "name": "nobody", "target_type": "organization",
				 "secret_scanning_delegated_bypass_options": {"reviewers": []}}
				""", CodeSecurityConfigurationResponse.class), null, List.of());

		assertThat(bare.settings())
				.containsEntry("secret_scanning_extended_metadata", "not_set");
		assertThat(full.settings())
				.containsEntry("secret_scanning_extended_metadata", "enabled");
		assertThat(bare.codeScanningRunnerType()).isEqualTo("not_set");
		assertThat(bare.codeScanningRunnerLabel()).isNull();
		assertThat(bare.secretScanningDelegatedBypassReviewers()).isNull();
		assertThat(nobody.secretScanningDelegatedBypassReviewers()).isEmpty();
		assertThat(full.codeScanningRunnerType()).isEqualTo("labeled");
		assertThat(full.codeScanningRunnerLabel()).isEqualTo("gpu");
		assertThat(full.secretScanningDelegatedBypassReviewers())
				.extracting(Object::toString)
				.containsExactlyInAnyOrder("TEAM:5:ALWAYS", "ROLE:9:EXEMPT");
	}

	/**
	 * The labeled dependency-submission runner is a plain boolean — a missing
	 * object reads as false — while {@code code_scanning_options} keeps the
	 * null that means GitHub has no value, both for a missing object and for a
	 * null field within one.
	 */
	@Test
	void codeSecurityConfiguration_readsTheTwoRemainingOptions()
			throws Exception {
		var bare = MAPPER.readValue("""
				{"id": 1, "name": "bare", "target_type": "organization"}
				""", CodeSecurityConfigurationResponse.class);
		var nulled = MAPPER.readValue(
				"""
						{"id": 2, "name": "nulled", "target_type": "organization",
						 "dependency_graph_autosubmit_action_options": {"labeled_runners": false},
						 "code_scanning_options": {"allow_advanced": null}}
						""",
				CodeSecurityConfigurationResponse.class
		);
		var set = MAPPER.readValue(
				"""
						{"id": 3, "name": "set", "target_type": "organization",
						 "dependency_graph_autosubmit_action_options": {"labeled_runners": true},
						 "code_scanning_options": {"allow_advanced": true}}
						""",
				CodeSecurityConfigurationResponse.class
		);

		assertThat(
				ActualTypes.codeSecurityConfiguration(bare, null, List.of())
		).returns(
				false,
				ActualCodeSecurityConfiguration::dependencyGraphAutosubmitLabeledRunners
		)
				.returns(
						null,
						ActualCodeSecurityConfiguration::codeScanningAllowAdvanced
				);
		assertThat(
				ActualTypes.codeSecurityConfiguration(nulled, null, List.of())
		).returns(
				false,
				ActualCodeSecurityConfiguration::dependencyGraphAutosubmitLabeledRunners
		)
				.returns(
						null,
						ActualCodeSecurityConfiguration::codeScanningAllowAdvanced
				);
		assertThat(
				ActualTypes.codeSecurityConfiguration(set, null, List.of())
		).returns(
				true,
				ActualCodeSecurityConfiguration::dependencyGraphAutosubmitLabeledRunners
		)
				.returns(
						true,
						ActualCodeSecurityConfiguration::codeScanningAllowAdvanced
				);
	}

	// ─── Collaborators
	// ──────────────────────────────────────────────────────────

	/**
	 * Issue #156: {@code affiliation=direct} lists the owner of a personal
	 * account's repository among its collaborators, as admin, so every one of
	 * them reported the owner as an extra collaborator nobody could remove — 43
	 * of 101 repositories in the run that found this, 36 of them drifting on
	 * nothing else. The grant is the ownership; it is not a collaborator to
	 * reconcile.
	 */
	@Test
	void theOwnerIsNotOneOfTheRepositorysCollaborators() {
		var owner = new CollaboratorResponse(
				"ArloL",
				"admin",
				new Permissions(true, true, true, true, true)
		);
		var other = new CollaboratorResponse(
				"octocat",
				"write",
				new Permissions(true, true, true, false, false)
		);

		var collaborators = ActualTypes
				.collaborators(List.of(owner, other), List.of(), "ArloL");

		assertThat(collaborators.users())
				.containsExactly(entry("octocat", "push"));
	}

	/** A custom role's booleans are those of the role it extends. */
	@Test
	void aRoleTheBooleansCannotSpellGoesByItsName() {
		var triage = new Permissions(true, true, false, false, false);
		var collaborators = ActualTypes.collaborators(
				List.of(
						new CollaboratorResponse("alice", "moderate", triage),
						new CollaboratorResponse("bob", "security", triage),
						new CollaboratorResponse("carol", "triage", triage),
						new CollaboratorResponse("dave", "moderate", null)
				),
				List.of(
						team("core", "moderate", triage),
						team("sec", "security", triage),
						// The legacy value, which leaves triage out.
						team("ops", "pull", triage)
				),
				"acme"
		);

		assertThat(collaborators.users()).containsOnly(
				entry("alice", "moderate"),
				entry("bob", "role \"security\""),
				entry("carol", "triage"),
				entry("dave", "moderate")
		);
		assertThat(collaborators.teams()).containsOnly(
				entry("core", "moderate"),
				entry("sec", "role \"security\""),
				entry("ops", "triage")
		);
		assertThat(ActualTypes.unreadRoles(collaborators, true)).isEmpty();
		assertThat(
				ActualTypes.unreadRoles(collaborators, false)
		).containsExactly(
				"bob has the role \"security\", which a config cannot declare",
				"sec has the role \"security\", which a config cannot declare"
		);
	}

	/** What the schema refuses as a custom role stays out of the export. */
	@ParameterizedTest
	@ValueSource(strings = { "Write", "none", " security", "" })
	void aNameTheSchemaRefusesIsUnread(String name) {
		assertThat(
				ActualTypes.unreadRoles(
						ActualTypes.collaborators(
								List.of(
										new CollaboratorResponse(
												"bob",
												name,
												null
										)
								),
								List.of(),
								"acme"
						),
						true
				)
		).hasSize(1);
	}

	@Test
	void aTeamsOwnAnswerNamesItsRole() {
		var push = new Permissions(true, true, true, false, false);
		var listed = ActualTypes.collaborators(
				List.of(),
				List.of(
						team("core", "push", push),
						team("ops", "push", push),
						team("sec", "push", push)
				),
				"acme"
		);

		assertThat(
				ActualTypes
						.withTeamRoles(
								listed,
								Map.of(
										"Core",
										"security",
										"ops",
										"write",
										"gone",
										"security"
								)
						)
						.teams()
		).containsOnly(
				entry("core", "role \"security\""),
				entry("ops", "push"),
				entry("sec", "push")
		);
	}

	private static RepoTeamResponse team(
			String slug,
			String permission,
			Permissions permissions
	) {
		return new RepoTeamResponse(slug, permission, permissions, "direct");
	}

	/** The owner login the config spells is the config's, so casing varies. */
	@Test
	void theOwnerIsMatchedWithoutRegardForCase() {
		var owner = new CollaboratorResponse(
				"ArloL",
				"admin",
				new Permissions(true, true, true, true, true)
		);

		assertThat(
				ActualTypes.collaborators(List.of(owner), List.of(), "arlol")
						.users()
		).isEmpty();
	}

	/**
	 * Every entry here is one GitHub's listing really carries. An early
	 * workflow of {@code cli/cli} is still listed, switched off and with an
	 * empty path.
	 */
	@Test
	void onlyWorkflowsWithAFileInTheRepositoryAreKept() {
		var workflows = ActualTypes.workflows(
				List.of(
						new WorkflowResponse(
								1L,
								".github/workflows/main.yaml",
								WorkflowState.ACTIVE
						),
						new WorkflowResponse(
								2L,
								"dynamic/dependabot/dependabot-updates",
								WorkflowState.DISABLED_MANUALLY
						),
						new WorkflowResponse(
								3L,
								".github/workflows/gone.yaml",
								WorkflowState.DELETED
						),
						new WorkflowResponse(
								4L,
								"",
								WorkflowState.DISABLED_MANUALLY
						)
				)
		);

		assertThat(workflows).containsExactly(
				new ActualWorkflow(1L, "main.yaml", WorkflowState.ACTIVE)
		);
	}

	/** GitHub answers the one with a boolean, the other with a digit. */
	@ParameterizedTest
	@CsvSource(
		{ "true, 0, false", "false, 1, true", "false, 0, false",
				"true, 1, true" }
	)
	void webhook_readsActiveAndInsecureSsl(
			boolean active,
			String wire,
			boolean insecureSsl
	) throws Exception {
		var webhook = ActualTypes.webhook(
				MAPPER.readValue(
						"""
								{"id": 1, "name": "web", "active": %s, "events": ["push"],
								 "config": {"url": "https://example.com/", "insecure_ssl": "%s"}}
								"""
								.formatted(active, wire),
						WebhookResponse.class
				)
		);

		assertThat(webhook.active()).isEqualTo(active);
		assertThat(webhook.insecureSsl()).isEqualTo(insecureSsl);
	}

}
