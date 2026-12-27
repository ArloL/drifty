package io.github.arlol.githubcheck.drift;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getAllServeEvents;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.CheckResult;
import io.github.arlol.githubcheck.actual.ActualEnvironment;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

@ExtendWith(LoopbackWireMock.class)
class EnvironmentConfigDriftGroupTest {

	private static final String POLICIES = "/repos/owner/repo/environments/production/deployment-branch-policies";

	/**
	 * Deployment branch policies are the one part of an environment
	 * {@code --fix} deletes, and nothing executed either side of it: the
	 * comparison ran, the fixes were built and thrown away. Deleting a policy
	 * is what takes deploy rights away from a branch, so "it was detected" is
	 * not the half worth testing.
	 * <p>
	 * Both patterns in one case on purpose. {@code policyRequest} splits
	 * {@code branch:main} on the colon and picks the type from the prefix, and
	 * a single-pattern fixture cannot tell a right answer from a type that is
	 * always BRANCH or a substring off by one.
	 */
	@Test
	void extraPoliciesAreDeletedAndMissingOnesCreatedWithTheirType(
			WireMockRuntimeInfo wm
	) {
		stubFor(post(urlEqualTo(POLICIES)).willReturn(okJson("""
				{"id": 99, "name": "main", "type": "branch"}
				""")));
		stubFor(
				delete(urlEqualTo(POLICIES + "/7"))
						.willReturn(aResponse().withStatus(204))
		);
		// The environment's own settings drift too — customBranchPolicies goes
		// on — and that fix runs in the same loop below.
		stubFor(
				put(urlEqualTo("/repos/owner/repo/environments/production"))
						.willReturn(okJson("{}"))
		);
		var desired = Desired.repository("repo")
				.withEnvironments(
						Map.of(
								"production",
								Desired.environment()
										.withCustomBranchPolicies(true)
										.withDeploymentBranchPatterns(
												List.of("main")
										)
										.withDeploymentTagPatterns(
												List.of("v*")
										)
						)
				);
		var actual = Map.of(
				"production",
				new ActualEnvironment(
						0,
						false,
						true,
						Set.of(),
						false,
						true,
						List.of(
								new ActualEnvironment.BranchPolicy(
										7L,
										"branch",
										"legacy"
								)
						)
				)
		);
		var group = new EnvironmentConfigDriftGroup(
				desired.environments,
				actual,
				false,
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				new RepoRef("owner", "repo")
		);

		var fixes = group.detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.extracting(DriftItem::path)
				.contains(
						"environment_config.production.branch_policies.branch:legacy",
						"environment_config.production.branch_policies.branch:main",
						"environment_config.production.branch_policies.tag:v*"
				);
		for (DriftFix fix : fixes) {
			assertThat(fix.fix().execute().unfixedItems()).isEmpty();
		}

		verify(deleteRequestedFor(urlEqualTo(POLICIES + "/7")));
		verify(
				postRequestedFor(urlEqualTo(POLICIES)).withRequestBody(
						equalToJson(
								"{\"name\": \"main\", \"type\": \"branch\"}"
						)
				)
		);
		verify(
				postRequestedFor(urlEqualTo(POLICIES)).withRequestBody(
						equalToJson("{\"name\": \"v*\", \"type\": \"tag\"}")
				)
		);
	}

	@Test
	void noDriftWhenConfigMatches() {
		var desired = Desired.repository("repo")
				.withEnvironments(
						Map.of(
								"production",
								Desired.environment().withWaitTimer(30)
						)
				);
		var actual = Map
				.of("production", new ActualEnvironment(30, false, false));
		var group = new EnvironmentConfigDriftGroup(
				desired.environments,
				actual,
				false,
				null,
				new RepoRef("owner", "repo")
		);

		var items = group.detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();

		assertThat(items).isEmpty();
	}

	@Test
	void detectsWaitTimerDrift() {
		var desired = Desired.repository("repo")
				.withEnvironments(
						Map.of(
								"production",
								Desired.environment().withWaitTimer(30)
						)
				);
		var actual = Map
				.of("production", new ActualEnvironment(10, false, false));
		var group = new EnvironmentConfigDriftGroup(
				desired.environments,
				actual,
				false,
				null,
				new RepoRef("owner", "repo")
		);

		var items = group.detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();

		assertThat(items).hasSize(1);
		assertThat(items.getFirst())
				.isInstanceOf(DriftItem.FieldMismatch.class);
		var drift = (DriftItem.FieldMismatch) items.getFirst();
		assertThat(drift.path())
				.isEqualTo("environment_config.production.wait_timer");
		assertThat(drift.wanted()).isEqualTo(30);
		assertThat(drift.got()).isEqualTo(10);
	}

	@Test
	void detectsDeploymentBranchPolicyDrift() {
		var desired = Desired.repository("repo")
				.withEnvironments(
						Map.of(
								"production",
								Desired.environment()
										.withProtectedBranches(true)
										.withCustomBranchPolicies(false)
						)
				);
		var actual = Map
				.of("production", new ActualEnvironment(0, false, true));
		var group = new EnvironmentConfigDriftGroup(
				desired.environments,
				actual,
				false,
				null,
				new RepoRef("owner", "repo")
		);

		var items = group.detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();

		assertThat(items).hasSize(2);
		assertThat(items).anyMatch(
				i -> i instanceof DriftItem.FieldMismatch
						&& ((DriftItem.FieldMismatch) i).path()
								.equals(
										"environment_config.production.deployment_branch_policy.protected_branches"
								)
		);
		assertThat(items).anyMatch(
				i -> i instanceof DriftItem.FieldMismatch
						&& ((DriftItem.FieldMismatch) i).path()
								.equals(
										"environment_config.production.deployment_branch_policy.custom_branch_policies"
								)
		);
	}

	@Test
	void detectsMissingEnvironment() {
		var desired = Desired.repository("repo")
				.withEnvironments(
						Map.of(
								"production",
								Desired.environment().withWaitTimer(30)
						)
				);
		var actual = Map.<String, ActualEnvironment>of();

		var group = new EnvironmentConfigDriftGroup(
				desired.environments,
				actual,
				false,
				null,
				new RepoRef("owner", "repo")
		);

		var items = group.detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();

		assertThat(items).hasSize(1);
		assertThat(items.getFirst())
				.isInstanceOf(DriftItem.SectionMissing.class);
		var drift = (DriftItem.SectionMissing) items.getFirst();
		assertThat(drift.path()).isEqualTo("environment_config.production");
	}

	private static List<DriftItem> items(EnvironmentConfigDriftGroup group) {
		return group.detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();
	}

	private static EnvironmentConfigDriftGroup group(
			Drifty.Environment wanted,
			ActualEnvironment actual
	) {
		return new EnvironmentConfigDriftGroup(
				Map.of("production", wanted),
				actual == null ? Map.of() : Map.of("production", actual),
				false,
				null,
				new RepoRef("owner", "repo")
		);
	}

	@Test
	void detectsReviewerDrift() {
		var wanted = Desired.environment()
				.withReviewerUsers(List.of("alice"))
				.withReviewerTeams(List.of("ops"))
				.withPreventSelfReview(true);
		var actual = new ActualEnvironment(
				0,
				false,
				true,
				Set.of("User:bob"),
				false,
				false,
				List.of()
		);

		assertThat(items(group(wanted, actual))).extracting(DriftItem::path)
				.containsExactlyInAnyOrder(
						"environment_config.production.prevent_self_review",
						"environment_config.production.reviewers"
				);
		assertThat(items(group(wanted, actual)))
				.filteredOn(i -> i.path().endsWith(".reviewers"))
				.singleElement()
				.satisfies(item -> {
					var drift = (DriftItem.SetDrift) item;
					assertThat(drift.missing()).extracting(Object::toString)
							.containsExactlyInAnyOrder(
									"User:alice",
									"Team:ops"
							);
					assertThat(drift.extra()).extracting(Object::toString)
							.containsExactly("User:bob");
				});
	}

	@Test
	void reviewersSomeoneAddedAreDriftAgainstAConfigThatNamesNone() {
		var actual = new ActualEnvironment(
				0,
				false,
				true,
				Set.of("User:bob"),
				false,
				false,
				List.of()
		);

		assertThat(items(group(Desired.environment(), actual)))
				.extracting(DriftItem::path)
				.containsExactly("environment_config.production.reviewers");
	}

	/**
	 * A plan without required reviewers answers 422 to {@code wait_timer},
	 * {@code prevent_self_review} and {@code reviewers} even at their defaults,
	 * so creating an environment that wants none of them must not send them
	 * (issue #288).
	 */
	@Test
	void creatingAnEnvironmentAtDefaultProtectionsSendsOnlyTheBranchPolicy(
			WireMockRuntimeInfo wm
	) {
		stubFor(
				put(urlEqualTo("/repos/owner/repo/environments/production"))
						.willReturn(okJson("{}"))
		);
		stubFor(post(urlEqualTo(POLICIES)).willReturn(okJson("""
				{"id": 1, "name": "main", "type": "branch"}
				""")));
		var group = new EnvironmentConfigDriftGroup(
				Map.of(
						"production",
						Desired.environment()
								.withCustomBranchPolicies(true)
								.withDeploymentBranchPatterns(List.of("main"))
				),
				Map.of(),
				false,
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				new RepoRef("owner", "repo")
		);

		for (DriftFix fix : group.detect()) {
			assertThat(fix.fix().execute().unfixedItems()).isEmpty();
		}

		verify(
				putRequestedFor(
						urlEqualTo("/repos/owner/repo/environments/production")
				).withRequestBody(equalToJson("""
						{
							"deployment_branch_policy": {
								"protected_branches": false,
								"custom_branch_policies": true
							}
						}
						"""))
		);
	}

	/**
	 * Leaving a default out only works while GitHub's value is the default too:
	 * an omitted field is left as it is, so a reviewer someone added would
	 * survive every fix.
	 */
	@Test
	void protectionsSomeoneAddedAreSentAtTheirDefaultToRemoveThem(
			WireMockRuntimeInfo wm
	) {
		stubFor(
				put(urlEqualTo("/repos/owner/repo/environments/production"))
						.willReturn(okJson("{}"))
		);
		var actual = new ActualEnvironment(
				5,
				true,
				true,
				Set.of("User:bob"),
				false,
				false,
				List.of()
		);
		var group = new EnvironmentConfigDriftGroup(
				Map.of("production", Desired.environment()),
				Map.of("production", actual),
				false,
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				new RepoRef("owner", "repo")
		);

		assertThat(group.detect().getFirst().fix().execute().unfixedItems())
				.isEmpty();

		verify(
				putRequestedFor(
						urlEqualTo("/repos/owner/repo/environments/production")
				).withRequestBody(equalToJson("""
						{
							"wait_timer": 0,
							"prevent_self_review": false,
							"reviewers": [],
							"deployment_branch_policy": null
						}
						"""))
		);
	}

	private static ActualEnvironment bypass(Boolean adminsCanBypass) {
		return new ActualEnvironment(
				10,
				false,
				adminsCanBypass,
				Set.of(),
				false,
				false,
				List.of()
		);
	}

	private static void fixProduction(
			WireMockRuntimeInfo wm,
			Drifty.Environment wanted,
			Map<String, ActualEnvironment> actual,
			String body
	) {
		stubFor(
				put(urlEqualTo("/repos/owner/repo/environments/production"))
						.willReturn(okJson("{}"))
		);
		var group = new EnvironmentConfigDriftGroup(
				Map.of("production", wanted),
				actual,
				false,
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				new RepoRef("owner", "repo")
		);

		assertThat(group.detect().getFirst().fix().execute().unfixedItems())
				.isEmpty();

		verify(
				putRequestedFor(
						urlEqualTo("/repos/owner/repo/environments/production")
				).withRequestBody(equalToJson(body))
		);
	}

	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	void aDeclaredBypassIsComparedAndSent(
			boolean wanted,
			WireMockRuntimeInfo wm
	) {
		var environment = Desired.environment()
				.withWaitTimer(10)
				.withAdminsCanBypass(wanted);

		assertThat(items(group(environment, bypass(wanted)))).isEmpty();
		assertThat(items(group(environment, bypass(!wanted)))).containsExactly(
				new DriftItem.FieldMismatch(
						"environment_config.production.admins_can_bypass",
						wanted,
						!wanted
				)
		);
		// A declared protection GitHub does not confirm is not in force.
		assertThat(items(group(environment, bypass(null)))).hasSize(1);
		fixProduction(
				wm,
				environment,
				Map.of("production", bypass(!wanted)),
				"""
						{"wait_timer": 10, "can_admins_bypass": %s,
						 "deployment_branch_policy": null}
						""".formatted(wanted)
		);
	}

	@Test
	void aNewEnvironmentIsCreatedWithTheDeclaredBypass(WireMockRuntimeInfo wm) {
		fixProduction(
				wm,
				Desired.environment().withAdminsCanBypass(false),
				Map.of(),
				"""
						{"can_admins_bypass": false,
						 "deployment_branch_policy": null}
						"""
		);
	}

	private static ActualEnvironment rules(
			int waitTimer,
			boolean preventSelfReview,
			Set<String> reviewers
	) {
		return new ActualEnvironment(
				waitTimer,
				preventSelfReview,
				true,
				reviewers,
				false,
				false,
				List.of()
		);
	}

	/**
	 * The plan that refuses the rules at their defaults takes these two, on an
	 * environment that exists as well.
	 */
	@Test
	void aChangeWhereThereAreNoRulesSendsNone(WireMockRuntimeInfo wm) {
		var none = Map.of("production", rules(0, false, Set.of()));
		fixProduction(
				wm,
				Desired.environment().withProtectedBranches(true),
				none,
				"""
						{"deployment_branch_policy": {
							"protected_branches": true,
							"custom_branch_policies": false
						}}
						"""
		);
		fixProduction(
				wm,
				Desired.environment().withAdminsCanBypass(false),
				none,
				"""
						{"can_admins_bypass": false,
						 "deployment_branch_policy": null}
						"""
		);
	}

	/** Each on its own, since one must not hang on another being there. */
	@Test
	void aRuleTheConfigWantsGoneIsSentAtItsDefault(WireMockRuntimeInfo wm) {
		fixProduction(
				wm,
				Desired.environment(),
				Map.of("production", rules(5, false, Set.of())),
				"""
						{"wait_timer": 0, "deployment_branch_policy": null}
						"""
		);
		fixProduction(
				wm,
				Desired.environment(),
				Map.of("production", rules(0, false, Set.of("User:bob"))),
				"""
						{"reviewers": [], "deployment_branch_policy": null}
						"""
		);
		stubFor(
				get(urlEqualTo("/users/bob"))
						.willReturn(okJson("{\"id\": 42, \"login\": \"bob\"}"))
		);
		fixProduction(
				wm,
				Desired.environment().withReviewerUsers(List.of("bob")),
				Map.of("production", rules(0, true, Set.of("User:bob"))),
				"""
						{"prevent_self_review": false,
						 "reviewers": [{"type": "User", "id": 42}],
						 "deployment_branch_policy": null}
						"""
		);
	}

	/** GitHub creates the environment, empty, and refuses its rules. */
	@Test
	void aRefusedCreateSaysThatTheEnvironmentMayExist(WireMockRuntimeInfo wm) {
		String existsNow = "GitHub may have created the environment all the same";
		stubFor(
				put(urlEqualTo("/repos/owner/repo/environments/production"))
						.willReturn(
								aResponse().withStatus(422)
										.withBody("the billing plan")
						)
		);
		var wanted = Desired.environment().withWaitTimer(5);

		assertThat(refusal(wm, wanted, Map.of())).contains("the billing plan")
				.contains(existsNow);
		assertThat(
				refusal(
						wm,
						wanted,
						Map.of("production", rules(0, false, Set.of()))
				)
		).contains("the billing plan").doesNotContain(existsNow);
		// Without the reviewer's id nothing is sent.
		assertThat(
				refusal(
						wm,
						wanted.withReviewerUsers(List.of("nobody")),
						Map.of()
				)
		).doesNotContain(existsNow);
	}

	private static String refusal(
			WireMockRuntimeInfo wm,
			Drifty.Environment wanted,
			Map<String, ActualEnvironment> actual
	) {
		var group = new EnvironmentConfigDriftGroup(
				Map.of("production", wanted),
				actual,
				false,
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				new RepoRef("owner", "repo")
		);
		return DriftFixer.applyFixes(Map.of(group, group.detect()))
				.unfixed()
				.getFirst()
				.reason();
	}

	/** GitHub keeps its value if the field is left out, and refuses null. */
	@Test
	void anUndeclaredBypassIsNeitherComparedNorSent(WireMockRuntimeInfo wm) {
		assertThat(
				items(
						group(
								Desired.environment().withWaitTimer(10),
								bypass(false)
						)
				)
		).isEmpty();
		fixProduction(
				wm,
				Desired.environment().withWaitTimer(20),
				Map.of("production", bypass(false)),
				"""
						{"wait_timer": 20, "deployment_branch_policy": null}
						"""
		);
	}

	@Test
	void branchPoliciesAreComparedOnlyUnderCustomPolicies() {
		var wanted = Desired.environment()
				.withCustomBranchPolicies(true)
				.withDeploymentBranchPatterns(List.of("release/*"))
				.withDeploymentTagPatterns(List.of("v*"));
		var actual = new ActualEnvironment(
				0,
				false,
				true,
				Set.of(),
				false,
				true,
				List.of(
						new ActualEnvironment.BranchPolicy(
								1,
								"branch",
								"release/*"
						),
						new ActualEnvironment.BranchPolicy(
								2,
								"branch",
								"hotfix/*"
						)
				)
		);

		assertThat(items(group(wanted, actual))).extracting(DriftItem::path)
				.containsExactlyInAnyOrder(
						"environment_config.production.branch_policies.tag:v*",
						"environment_config.production.branch_policies.branch:hotfix/*"
				);
		assertThat(items(group(wanted, actual)))
				.anyMatch(DriftItem.SectionMissing.class::isInstance)
				.anyMatch(DriftItem.SectionExtra.class::isInstance);

		var neither = new ActualEnvironment(0, false, false);
		assertThat(items(group(Desired.environment(), neither))).isEmpty();
	}

	@Test
	void aMissingEnvironmentWithPoliciesReportsEachPolicyMissingToo() {
		var wanted = Desired.environment()
				.withCustomBranchPolicies(true)
				.withDeploymentBranchPatterns(List.of("main"));

		assertThat(items(group(wanted, null))).extracting(DriftItem::path)
				.containsExactly(
						"environment_config.production",
						"environment_config.production.branch_policies.branch:main"
				);
	}

	@Test
	void extraEnvironmentsAreReportedAndNotDeleted() {
		var group = new EnvironmentConfigDriftGroup(
				Map.of(),
				Map.of("staging", new ActualEnvironment(0, false, false)),
				false,
				null,
				new RepoRef("owner", "repo")
		);

		var fixes = group.detect();
		assertThat(fixes).singleElement().satisfies(fix -> {
			assertThat(fix.items()).singleElement()
					.isInstanceOf(DriftItem.SectionExtra.class)
					.extracting(DriftItem::path)
					.isEqualTo("environment_config.staging");
			assertThat(fix.actionable()).isFalse();
			assertThat(fix.fix().execute().unfixedItems()).singleElement()
					.extracting(FixResult.Unfixed::reason)
					.asString()
					.contains("does not delete environments");
		});
	}

	@Test
	void githubPagesIsNotExtraWhileASiteAccountsForIt() {
		var group = new EnvironmentConfigDriftGroup(
				Map.of(),
				Map.of("github-pages", new ActualEnvironment(0, false, false)),
				true,
				null,
				new RepoRef("owner", "repo")
		);

		assertThat(items(group)).isEmpty();
	}

	@Test
	void githubPagesIsExtraWithoutASite() {
		var group = new EnvironmentConfigDriftGroup(
				Map.of(),
				Map.of("github-pages", new ActualEnvironment(0, false, false)),
				false,
				null,
				new RepoRef("owner", "repo")
		);

		assertThat(items(group)).extracting(DriftItem::path)
				.containsExactly("environment_config.github-pages");
	}

	@Test
	void aDeclaredGithubPagesEnvironmentIsComparedLikeAnyOther() {
		var group = new EnvironmentConfigDriftGroup(
				Map.of("github-pages", Desired.environment().withWaitTimer(30)),
				Map.of("github-pages", new ActualEnvironment(0, false, false)),
				true,
				null,
				new RepoRef("owner", "repo")
		);

		assertThat(items(group)).extracting(DriftItem::path)
				.containsExactly("environment_config.github-pages.wait_timer");
	}

	@Test
	void anotherCaseIsTheSameEnvironmentAndReviewer() {
		var wanted = Desired.environment()
				.withReviewerUsers(List.of("Alice"))
				.withReviewerTeams(List.of("Ops"));
		var group = new EnvironmentConfigDriftGroup(
				Map.of("Production", wanted),
				Map.of(
						"production",
						new ActualEnvironment(
								0,
								false,
								true,
								Set.of("User:alice", "User:malice", "Team:ops"),
								false,
								false,
								List.of()
						),
						"staging",
						new ActualEnvironment(
								0,
								false,
								true,
								Set.of(),
								false,
								false,
								List.of()
						)
				),
				false,
				null,
				new RepoRef("owner", "repo")
		);

		assertThat(items(group)).containsExactly(
				new DriftItem.SetDrift(
						"environment_config.Production.reviewers",
						Set.of(),
						Set.of("User:malice")
				),
				new DriftItem.SectionExtra("environment_config.staging")
		);
	}

	/** A permission, not a protection: kept, it would let more refs deploy. */
	@Test
	void anExtraPolicyGoesWhateverFailedInAnotherEnvironment(
			WireMockRuntimeInfo wm
	) {
		stubFor(
				post(urlEqualTo(POLICIES.replace("production", "staging")))
						.willReturn(aResponse().withStatus(422))
		);
		stubFor(
				delete(urlEqualTo(POLICIES + "/7"))
						.willReturn(aResponse().withStatus(204))
		);
		var wanted = Desired.environment()
				.withCustomBranchPolicies(true)
				.withDeploymentBranchPatterns(List.of("main"));
		var group = new EnvironmentConfigDriftGroup(
				Map.of("production", wanted, "staging", wanted),
				Map.of(
						"production",
						policies("legacy", "main"),
						"staging",
						policies()
				),
				false,
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				new RepoRef("owner", "repo")
		);

		var outcome = DriftFixer.applyFixes(Map.of(group, group.detect()));

		assertThat(outcome.unfixed()).hasSize(1);
		verify(deleteRequestedFor(urlEqualTo(POLICIES + "/7")));
	}

	/** Deleted first, it would leave a moment in which nothing may deploy. */
	@Test
	void aPolicyIsReplacedByCreatingTheNewOneFirst(WireMockRuntimeInfo wm) {
		stubFor(post(urlEqualTo(POLICIES)).willReturn(okJson("""
				{"id": 99, "name": "release/*", "type": "branch"}
				""")));
		stubFor(
				delete(urlEqualTo(POLICIES + "/7"))
						.willReturn(aResponse().withStatus(204))
		);

		assertThat(
				fixReports(
						wm,
						Desired.environment()
								.withCustomBranchPolicies(true)
								.withDeploymentBranchPatterns(
										List.of("release/*")
								),
						policies("main")
				)
		).containsExactly(
				".branch_policies.branch:release/*: FIXED",
				".branch_policies.branch:main: FIXED"
		);
		assertThat(getAllServeEvents().reversed())
				.extracting(event -> event.getRequest().getMethod().getName())
				.containsExactly("POST", "DELETE");
	}

	/** The declared one was to take its place. */
	@Test
	void aPolicyStaysWhereNoDeclaredOneIsLeftToDeploy(WireMockRuntimeInfo wm) {
		refusingRelease();

		assertThat(
				fixReports(wm, deploying("release/*"), policies("main"))
		).anyMatch(
				report -> report.startsWith(
						".branch_policies.branch:release/*: FAILED (HTTP 422"
				)
		)
				.contains(
						".branch_policies.branch:main: FAILED (not deleted, because branch:release/* could not be created: without either, nothing might be able to deploy to the environment)"
				);
		verify(0, deleteRequestedFor(urlEqualTo(POLICIES + "/7")));
	}

	/** Kept, a {@code *} would let every ref deploy for good. */
	@Test
	void aPolicyGoesWhereAnotherDeclaredOneIsInPlace(WireMockRuntimeInfo wm) {
		refusingRelease();
		String gone = ".branch_policies.branch:*: FIXED";

		assertThat(
				fixReports(
						wm,
						deploying("main", "release/*"),
						policies("*", "main")
				)
		).as("on GitHub before").contains(gone);
		assertThat(
				fixReports(
						wm,
						deploying("release/*")
								.withDeploymentTagPatterns(List.of("v*")),
						policies("*")
				)
		).as("just created").contains(gone);
		verify(2, deleteRequestedFor(urlEqualTo(POLICIES + "/7")));
	}

	@Test
	void aPolicyGoesBesideADeclaredOneAlsoWithoutThePut(
			WireMockRuntimeInfo wm
	) {
		refusingRelease();
		planWithoutRules();
		var actual = new ActualEnvironment(
				0,
				false,
				false,
				Set.of(),
				false,
				true,
				policies("*", "main").branchPolicies()
		);
		var wanted = deploying("main").withAdminsCanBypass(true);

		assertThat(
				fixReports(wm, wanted.withReviewerUsers(List.of("bob")), actual)
		).as("held back")
				.anyMatch(
						report -> report.startsWith(
								".admins_can_bypass: FAILED (not written without reviewers"
						)
				)
				.contains(".branch_policies.branch:*: FIXED");

		stubFor(
				put(urlEqualTo(PRODUCTION)).atPriority(1)
						.willReturn(aResponse().withStatus(500))
		);
		assertThat(fixReports(wm, wanted, actual)).as("failed")
				.contains(".branch_policies.branch:*: FIXED");
	}

	/** Takes the tag {@code v*} and every deletion of policy 7. */
	private static void refusingRelease() {
		stubFor(
				post(urlEqualTo(POLICIES)).withRequestBody(containing("tag"))
						.willReturn(okJson("""
								{"id": 99, "name": "v*", "type": "tag"}
								"""))
		);
		stubFor(
				post(urlEqualTo(POLICIES))
						.withRequestBody(containing("release/*"))
						.willReturn(aResponse().withStatus(422))
		);
		stubFor(
				delete(urlEqualTo(POLICIES + "/7"))
						.willReturn(aResponse().withStatus(204))
		);
	}

	private static Drifty.Environment deploying(String... branches) {
		return Desired.environment()
				.withCustomBranchPolicies(true)
				.withDeploymentBranchPatterns(List.of(branches));
	}

	/** An environment with these branches as its policies, from id 7 on. */
	private static ActualEnvironment policies(String... branches) {
		var policies = new ArrayList<ActualEnvironment.BranchPolicy>();
		for (String branch : branches) {
			policies.add(
					new ActualEnvironment.BranchPolicy(
							7L + policies.size(),
							"branch",
							branch
					)
			);
		}
		return new ActualEnvironment(
				0,
				false,
				true,
				Set.of(),
				false,
				true,
				policies
		);
	}

	private static final String PRODUCTION = "/repos/owner/repo/environments/production";

	/**
	 * GitHub has the policy {@code legacy} there, and answers its DELETE 404.
	 */
	private static DriftFixer.FixOutcome deletingAPolicyThatIsGone(
			WireMockRuntimeInfo wm,
			Drifty.Environment wanted
	) {
		stubFor(
				delete(urlEqualTo(POLICIES + "/7"))
						.willReturn(aResponse().withStatus(404))
		);
		var legacy = new ActualEnvironment.BranchPolicy(7L, "branch", "legacy");
		var group = new EnvironmentConfigDriftGroup(
				Map.of("production", wanted),
				Map.of(
						"production",
						new ActualEnvironment(
								0,
								false,
								true,
								Set.of(),
								false,
								true,
								List.of(legacy)
						)
				),
				false,
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				new RepoRef("owner", "repo")
		);
		return DriftFixer.applyFixes(Map.of(group, group.detect()));
	}

	/** The PUT that leaves custom policies takes them along. */
	@Test
	void policiesGitHubHasDroppedAlreadyAreGoneAsWanted(
			WireMockRuntimeInfo wm
	) {
		stubFor(put(urlEqualTo(PRODUCTION)).willReturn(okJson("{}")));

		assertThat(
				deletingAPolicyThatIsGone(
						wm,
						Desired.environment().withProtectedBranches(true)
				).unfixed()
		).isEmpty();
	}

	/**
	 * GitHub answers 404 to a token that may not write as well, so unless that
	 * PUT left custom policies nothing says that the policy is gone.
	 */
	@Test
	void aPolicyNotFoundForNoReasonIsNotDeleted(WireMockRuntimeInfo wm) {
		stubFor(put(urlEqualTo(PRODUCTION)).willReturn(okJson("{}")));
		var custom = Desired.environment().withCustomBranchPolicies(true);

		// Without a PUT, and after one that keeps custom policies.
		for (var wanted : List.of(custom, custom.withWaitTimer(5))) {
			assertThat(deletingAPolicyThatIsGone(wm, wanted).unfixed())
					.filteredOn(
							unfixed -> unfixed.item()
									.path()
									.endsWith("branch:legacy")
					)
					.singleElement()
					.extracting(FixResult.Unfixed::reason)
					.asString()
					.startsWith("HTTP 404");
		}
	}

	// ─── Rules the plan does not have
	// ──────────────────────────────────────────

	private static final String RULE_REFUSED = "Failed to create the environment protection rule. Please ensure the billing plan supports the %s protection rule.";

	/** GitHub Free on a private repository, as recorded on 2026-12-26. */
	private static void planWithoutRules() {
		stubFor(
				put(urlEqualTo(PRODUCTION)).atPriority(4)
						.willReturn(okJson("{}"))
		);
		refusing(2, "wait_timer", RULE_REFUSED.formatted("wait timer"));
		refusing(1, "reviewers", RULE_REFUSED.formatted("required reviewers"));
	}

	private static void refusing(int priority, String field, String message) {
		stubFor(
				put(urlEqualTo(PRODUCTION)).atPriority(priority)
						.withRequestBody(containing("\"" + field + "\""))
						.willReturn(
								aResponse().withStatus(422)
										.withBody(
												"{\"message\": \"" + message
														+ "\"}"
										)
						)
		);
	}

	private static List<String> fixReports(
			WireMockRuntimeInfo wm,
			Drifty.Environment wanted,
			ActualEnvironment actual
	) {
		stubFor(
				get(urlEqualTo("/users/bob"))
						.willReturn(okJson("{\"id\": 42, \"login\": \"bob\"}"))
		);
		var group = new EnvironmentConfigDriftGroup(
				Map.of("production", wanted),
				actual == null ? Map.of() : Map.of("production", actual),
				false,
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				new RepoRef("owner", "repo")
		);
		return DriftFixer
				.fixReports(
						DriftFixer.applyFixes(Map.of(group, group.detect()))
				)
				.stream()
				.map(CheckResult.FixReport::message)
				.map(
						message -> message
								.replace("environment_config.production", "")
				)
				.toList();
	}

	@Test
	void onlyTheRulesThePlanRefusesAreUnavailable(WireMockRuntimeInfo wm) {
		planWithoutRules();
		var wanted = Desired.environment()
				.withWaitTimer(5)
				.withProtectedBranches(true)
				.withAdminsCanBypass(false);
		var untouched = rules(0, false, Set.of());

		assertThat(fixReports(wm, wanted, untouched)).satisfiesExactly(
				bypass -> assertThat(bypass)
						.isEqualTo(".admins_can_bypass: FIXED"),
				branches -> assertThat(branches).isEqualTo(
						".deployment_branch_policy.protected_branches: FIXED"
				),
				timer -> assertThat(timer)
						.startsWith(".wait_timer: UNAVAILABLE (")
						.contains("supports the wait timer")
		);
		verify(
				1,
				putRequestedFor(urlEqualTo(PRODUCTION))
						.withRequestBody(equalToJson("""
								{"can_admins_bypass": false,
								 "deployment_branch_policy": {
									"protected_branches": true,
									"custom_branch_policies": false
								}}
								"""))
		);

		// Self-review goes with the reviewers: GitHub refuses it without any.
		assertThat(
				fixReports(
						wm,
						wanted.withReviewerUsers(List.of("bob"))
								.withPreventSelfReview(true),
						untouched
				)
		).filteredOn(report -> !report.endsWith(": FIXED"))
				.satisfiesExactlyInAnyOrder(
						timer -> assertThat(timer)
								.startsWith(".wait_timer: UNAVAILABLE ("),
						self -> assertThat(self)
								.startsWith(
										".prevent_self_review: UNAVAILABLE ("
								)
								.contains("supports the required reviewers"),
						reviewers -> assertThat(reviewers)
								.startsWith(".reviewers: UNAVAILABLE (")
				);
	}

	@Test
	void aNewEnvironmentIsCreatedWithoutTheRulesThePlanRefuses(
			WireMockRuntimeInfo wm
	) {
		planWithoutRules();

		assertThat(
				fixReports(
						wm,
						Desired.environment()
								.withWaitTimer(5)
								.withReviewerUsers(List.of("bob"))
								.withAdminsCanBypass(false),
						null
				)
		).singleElement()
				.asString()
				.startsWith(
						": FAILED (the environment is created, but without reviewers, wait_timer: "
				)
				.contains("supports the wait timer");
		verify(
				putRequestedFor(urlEqualTo(PRODUCTION)).withRequestBody(
						equalToJson(
								"""
										{"can_admins_bypass": false, "deployment_branch_policy": null}
										"""
						)
				)
		);
	}

	/** The rule was to replace what the rest of the request takes away. */
	@Test
	void nothingIsLiftedWhereTheRuleIsRefused(WireMockRuntimeInfo wm) {
		planWithoutRules();
		var lifted = Map.of(
				".deployment_branch_policy.protected_branches",
				new ActualEnvironment(0, true, false),
				".deployment_branch_policy.custom_branch_policies",
				new ActualEnvironment(0, false, true),
				".admins_can_bypass",
				new ActualEnvironment(
						0,
						false,
						false,
						Set.of(),
						false,
						false,
						List.of()
				)
		);

		lifted.forEach((path, actual) -> {
			assertThat(
					fixReports(
							wm,
							Desired.environment()
									.withWaitTimer(5)
									.withAdminsCanBypass(true),
							actual
					)
			).as(path)
					.satisfiesExactlyInAnyOrder(
							timer -> assertThat(timer)
									.startsWith(".wait_timer: UNAVAILABLE ("),
							rest -> assertThat(rest).startsWith(
									path + ": FAILED (not written without wait_timer"
							)
					);
		});
		verify(3, putRequestedFor(urlEqualTo(PRODUCTION)));
	}

	@Test
	void whatIsRefusedForAnotherReasonFails(WireMockRuntimeInfo wm) {
		planWithoutRules();
		refusing(3, "can_admins_bypass", "No way");

		assertThat(
				fixReports(
						wm,
						Desired.environment()
								.withWaitTimer(5)
								.withAdminsCanBypass(false),
						rules(0, false, Set.of())
				)
		).satisfiesExactlyInAnyOrder(
				timer -> assertThat(timer)
						.startsWith(".wait_timer: UNAVAILABLE ("),
				bypass -> assertThat(bypass)
						.startsWith(".admins_can_bypass: FAILED (")
						.contains("No way")
		);
	}

	/** Which kind of policy is the tighter one, drifty cannot tell. */
	@Test
	void noKindOfBranchPolicyIsSwappedWhereTheRuleIsRefused(
			WireMockRuntimeInfo wm
	) {
		planWithoutRules();
		var reviewed = Desired.environment().withReviewerUsers(List.of("bob"));
		String held = ": FAILED (not written without reviewers, which GitHub refuses";

		assertThat(
				fixReports(
						wm,
						reviewed.withCustomBranchPolicies(true)
								.withDeploymentBranchPatterns(List.of("*")),
						new ActualEnvironment(0, true, false)
				)
		).satisfiesExactlyInAnyOrder(
				reviewers -> assertThat(reviewers)
						.startsWith(".reviewers: UNAVAILABLE ("),
				branches -> assertThat(branches).startsWith(
						".deployment_branch_policy.protected_branches" + held
				),
				custom -> assertThat(custom).startsWith(
						".deployment_branch_policy.custom_branch_policies"
								+ held
				),
				policy -> assertThat(policy)
						.startsWith(".branch_policies.branch:*" + held)
		);
		assertThat(
				fixReports(
						wm,
						reviewed.withProtectedBranches(true),
						new ActualEnvironment(0, false, true)
				)
		).noneMatch(report -> report.endsWith(": FIXED"));

		verify(2, putRequestedFor(urlEqualTo(PRODUCTION)));
		verify(0, postRequestedFor(urlEqualTo(POLICIES)));
	}

	/** The environment has custom policies, so GitHub would take a new one. */
	@Test
	void noPolicyIsAddedWhereThePutIsHeldBack(WireMockRuntimeInfo wm) {
		planWithoutRules();

		assertThat(
				fixReports(
						wm,
						Desired.environment()
								.withReviewerUsers(List.of("bob"))
								.withAdminsCanBypass(true)
								.withCustomBranchPolicies(true)
								.withDeploymentBranchPatterns(List.of("*")),
						new ActualEnvironment(
								0,
								false,
								false,
								Set.of(),
								false,
								true,
								List.of()
						)
				)
		).hasSize(3)
				.anyMatch(
						report -> report.startsWith(
								".branch_policies.branch:*: FAILED (not written without reviewers"
						)
				);
		verify(0, postRequestedFor(urlEqualTo(POLICIES)));
	}

	/** Deleted, they might leave custom policies on and none in it. */
	@Test
	void noPolicyIsDeletedWhereThePutIsNotWritten(WireMockRuntimeInfo wm) {
		var legacy = new ActualEnvironment(
				0,
				false,
				false,
				Set.of(),
				false,
				true,
				List.of(
						new ActualEnvironment.BranchPolicy(7L, "branch", "main")
				)
		);
		var reviewed = Desired.environment().withReviewerUsers(List.of("bob"));
		String kept = ".branch_policies.branch:main: FAILED (not deleted, because the environment's other settings were not written";
		var replaced = Desired.environment()
				.withAdminsCanBypass(true)
				.withCustomBranchPolicies(true)
				.withDeploymentBranchPatterns(List.of("release"));

		planWithoutRules();
		for (var wanted : List.of(
				reviewed,
				reviewed.withProtectedBranches(true),
				replaced.withReviewerUsers(List.of("bob"))
		)) {
			assertThat(fixReports(wm, wanted, legacy))
					.anyMatch(report -> report.startsWith(kept));
		}

		stubFor(
				put(urlEqualTo(PRODUCTION)).atPriority(1)
						.willReturn(aResponse().withStatus(500))
		);
		for (var wanted : List.of(Desired.environment(), replaced)) {
			assertThat(fixReports(wm, wanted, legacy))
					.anyMatch(report -> report.startsWith(kept));
		}

		verify(0, deleteRequestedFor(urlEqualTo(POLICIES + "/7")));
	}

}
