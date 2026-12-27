package io.github.arlol.githubcheck.drift;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.ParameterizedTest;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.CheckResult;
import io.github.arlol.githubcheck.actual.ActualBranchProtection;
import io.github.arlol.githubcheck.client.BranchProtectionResponse;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.RulesetDetailsResponse;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

@ExtendWith(LoopbackWireMock.class)
class BranchProtectionDriftGroupTest {

	private static ActualBranchProtection matchingResponse(String branch) {
		return ActualTypes.branchProtection(
				new BranchProtectionResponse(
						null,
						null,
						new BranchProtectionResponse.EnforceAdmins(null, false),
						new BranchProtectionResponse.RequiredLinearHistory(
								false
						),
						new BranchProtectionResponse.AllowForcePushes(false),
						null,
						null,
						null,
						new BranchProtectionResponse.RequiredStatusChecks(
								null,
								null,
								false,
								List.of(),
								null,
								null
						),
						null,
						null,
						branch,
						null,
						null,
						null,
						null
				)
		);
	}

	/**
	 * Builds a response whose review and conversation-resolution blocks the
	 * test controls; everything else matches {@link #matchingResponse}.
	 */
	private static ActualBranchProtection responseWithReviews(
			String branch,
			boolean conversationResolution,
			BranchProtectionResponse.RequiredPullRequestReviews reviews
	) {
		return ActualTypes.branchProtection(
				new BranchProtectionResponse(
						null,
						null,
						new BranchProtectionResponse.EnforceAdmins(null, false),
						new BranchProtectionResponse.RequiredLinearHistory(
								false
						),
						new BranchProtectionResponse.AllowForcePushes(false),
						null,
						null,
						new BranchProtectionResponse.RequiredConversationResolution(
								conversationResolution
						),
						new BranchProtectionResponse.RequiredStatusChecks(
								null,
								null,
								false,
								List.of(),
								null,
								null
						),
						reviews,
						null,
						branch,
						null,
						null,
						null,
						null
				)
		);
	}

	@Test
	void detectsConversationResolutionDrift() {
		var desired = Desired.repository("repo")
				.withBranchProtections(
						Map.of(
								"main",
								Desired.branchProtection()
										.withRequireConversationResolution(true)
						)
				);
		var group = new BranchProtectionDriftGroup(
				desired.branchProtections,
				Map.of("main", responseWithReviews("main", false, null)),
				Map.of(),
				Set.of(),
				null,
				new RepoRef("owner", "repo")
		);

		assertThat(messages(group)).containsExactly(
				"branch_protection.main.require_conversation_resolution: "
						+ "want=true got=false"
		);
	}

	@Test
	void noDrift_whenApprovingReviewCountMatches() {
		var desired = Desired.repository("repo")
				.withBranchProtections(
						Map.of(
								"main",
								Desired.branchProtection()
										.withRequiredApprovingReviewCount(2L)
										.withRequireLastPushApproval(true)
						)
				);
		var group = new BranchProtectionDriftGroup(
				desired.branchProtections,
				Map.of(
						"main",
						responseWithReviews(
								"main",
								false,
								new BranchProtectionResponse.RequiredPullRequestReviews(
										null,
										false,
										false,
										2,
										true
								)
						)
				),
				Map.of(),
				Set.of(),
				null,
				new RepoRef("owner", "repo")
		);

		assertThat(group.detect()).isEmpty();
	}

	@Test
	void detectsApprovingReviewCountAndLastPushApprovalDrift() {
		var desired = Desired.repository("repo")
				.withBranchProtections(
						Map.of(
								"main",
								Desired.branchProtection()
										.withRequiredApprovingReviewCount(2L)
										.withRequireLastPushApproval(true)
						)
				);
		var group = new BranchProtectionDriftGroup(
				desired.branchProtections,
				Map.of(
						"main",
						responseWithReviews(
								"main",
								false,
								new BranchProtectionResponse.RequiredPullRequestReviews(
										null,
										false,
										false,
										1,
										false
								)
						)
				),
				Map.of(),
				Set.of(),
				null,
				new RepoRef("owner", "repo")
		);

		assertThat(messages(group)).contains(
				"branch_protection.main.required_pull_request_reviews."
						+ "required_approving_review_count: want=2 got=1",
				"branch_protection.main.required_pull_request_reviews."
						+ "require_last_push_approval: want=true got=false"
		);
	}

	/**
	 * With nothing desired, GitHub reporting last-push approval as on is drift;
	 * reporting it as off or absent is not.
	 */
	@Test
	void unwantedLastPushApproval_isDriftOnlyWhenEnabled() {
		var desired = Desired.repository("repo")
				.withBranchProtections(
						Map.of(
								"main",
								Desired.branchProtection()
										.withDismissStaleReviews(true)
						)
				);

		var enabled = new BranchProtectionDriftGroup(
				desired.branchProtections,
				Map.of(
						"main",
						responseWithReviews(
								"main",
								false,
								new BranchProtectionResponse.RequiredPullRequestReviews(
										null,
										true,
										false,
										null,
										true
								)
						)
				),
				Map.of(),
				Set.of(),
				null,
				new RepoRef("owner", "repo")
		);
		assertThat(messages(enabled)).containsExactly(
				"branch_protection.main.required_pull_request_reviews."
						+ "require_last_push_approval: want=null got=true"
		);

		var absent = new BranchProtectionDriftGroup(
				desired.branchProtections,
				Map.of(
						"main",
						responseWithReviews(
								"main",
								false,
								new BranchProtectionResponse.RequiredPullRequestReviews(
										null,
										true,
										false,
										null,
										null
								)
						)
				),
				Map.of(),
				Set.of(),
				null,
				new RepoRef("owner", "repo")
		);
		assertThat(absent.detect()).isEmpty();
	}

	private static List<String> messages(BranchProtectionDriftGroup group) {
		return group.detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.map(DriftItem::message)
				.toList();
	}

	@Test
	void noDrift_whenBothEmpty() {
		var desired = Desired.repository("repo");
		var group = new BranchProtectionDriftGroup(
				desired.branchProtections,
				Map.of(),
				Map.of(),
				Set.of(),
				null,
				new RepoRef("owner", "repo")
		);

		assertThat(group.detect()).isEmpty();
	}

	@Test
	void detectsMissingBranchProtection() {
		var desired = Desired.repository("repo")
				.withBranchProtections(
						Map.of("main", Desired.branchProtection())
				);
		var group = new BranchProtectionDriftGroup(
				desired.branchProtections,
				Map.of(),
				Map.of(),
				Set.of(),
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
		assertThat(items.getFirst().message())
				.isEqualTo("branch_protection.main: missing");
	}

	@Test
	void detectsExtraBranchProtection() {
		var desired = Desired.repository("repo");
		var group = new BranchProtectionDriftGroup(
				desired.branchProtections,
				Map.of("main", matchingResponse("main")),
				Map.of(),
				Set.of(),
				null,
				new RepoRef("owner", "repo")
		);

		var items = group.detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();

		assertThat(items).hasSize(1);
		assertThat(items.getFirst()).isInstanceOf(DriftItem.SectionExtra.class);
		assertThat(items.getFirst().message())
				.isEqualTo("branch_protection.main: extra (should not exist)");
	}

	@Test
	void noDrift_whenBranchProtectionMatches() {
		var desired = Desired.repository("repo")
				.withBranchProtections(
						Map.of("main", Desired.branchProtection())
				);
		var group = new BranchProtectionDriftGroup(
				desired.branchProtections,
				Map.of("main", matchingResponse("main")),
				Map.of(),
				Set.of(),
				null,
				new RepoRef("owner", "repo")
		);

		assertThat(group.detect()).isEmpty();
	}

	@Test
	void detectsEnforceAdminsDrift() {
		var desired = Desired.repository("repo")
				.withBranchProtections(
						Map.of(
								"main",
								Desired.branchProtection()
										.withEnforceAdmins(true)
						)
				);
		var group = new BranchProtectionDriftGroup(
				desired.branchProtections,
				Map.of("main", matchingResponse("main")),
				Map.of(),
				Set.of(),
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
		assertThat(items.getFirst().message()).isEqualTo(
				"branch_protection.main.enforce_admins: want=true got=false"
		);
	}

	@Test
	void detectsMissingStatusCheck() {
		var check = Desired.statusCheck("ci");
		var desired = Desired.repository("repo")
				.withBranchProtections(
						Map.of(
								"main",
								Desired.branchProtection()
										.withRequiredStatusChecks(
												List.of(check)
										)
						)
				);
		var group = new BranchProtectionDriftGroup(
				desired.branchProtections,
				Map.of("main", matchingResponse("main")),
				Map.of(),
				Set.of(),
				null,
				new RepoRef("owner", "repo")
		);

		var items = group.detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();

		assertThat(items).hasSize(1);
		assertThat(items.getFirst()).isInstanceOf(DriftItem.SetDrift.class);
		var drift = (DriftItem.SetDrift) items.getFirst();
		assertThat(drift.path())
				.isEqualTo("branch_protection.main.required_status_checks");
		assertThat(drift.missing()).hasSize(1);
		assertThat(drift.extra()).isEmpty();
	}

	@Test
	void detectsMissingPullRequestReviews() {
		var desired = Desired.repository("repo")
				.withBranchProtections(
						Map.of(
								"main",
								Desired.branchProtection()
										.withRequiredApprovingReviewCount(1L)
						)
				);
		var group = new BranchProtectionDriftGroup(
				desired.branchProtections,
				Map.of("main", matchingResponse("main")),
				Map.of(),
				Set.of(),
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
		assertThat(items.getFirst().message()).isEqualTo(
				"branch_protection.main.required_pull_request_reviews: missing"
		);
	}

	@Test
	void detectsMissingBranchAndExtraBranch() {
		var desired = Desired.repository("repo")
				.withBranchProtections(
						Map.of("main", Desired.branchProtection())
				);
		var group = new BranchProtectionDriftGroup(
				desired.branchProtections,
				Map.of("release", matchingResponse("release")),
				Map.of(),
				Set.of(),
				null,
				new RepoRef("owner", "repo")
		);

		var items = group.detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();

		assertThat(items).hasSize(2);
		assertThat(items).anyMatch(i -> i instanceof DriftItem.SectionMissing);
		assertThat(items).anyMatch(i -> i instanceof DriftItem.SectionExtra);
	}

	private static List<DriftItem> items(BranchProtectionDriftGroup group) {
		return group.detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();
	}

	@Test
	void detectsTheBooleanSettingsTheProtectionGained() {
		var desired = Desired.withBranchProtection(
				Desired.repository("repo"),
				"main",
				Desired.branchProtection()
						.withAllowDeletions(true)
						.withBlockCreations(true)
						.withLockBranch(true)
						.withAllowForkSyncing(true)
						.withStrictStatusChecks(true)
		);
		var group = new BranchProtectionDriftGroup(
				desired.branchProtections,
				Map.of("main", matchingResponse("main")),
				Map.of(),
				Set.of(),
				null,
				new RepoRef("owner", "repo")
		);

		assertThat(items(group)).extracting(DriftItem::path)
				.containsExactlyInAnyOrder(
						"branch_protection.main.allow_deletions",
						"branch_protection.main.block_creations",
						"branch_protection.main.lock_branch",
						"branch_protection.main.allow_fork_syncing",
						"branch_protection.main.required_status_checks.strict"
				);
	}

	@Test
	void detectsDismissalRestrictionsAndBypassAllowances() {
		var desired = Desired.withBranchProtection(
				Desired.repository("repo"),
				"main",
				Desired.branchProtection()
						.withRequiredApprovingReviewCount(1L)
						.withDismissalUsers(List.of("alice"))
						.withBypassPullRequestTeams(List.of("release"))
		);
		var actual = responseWithReviews(
				"main",
				false,
				new BranchProtectionResponse.RequiredPullRequestReviews(
						null,
						false,
						false,
						1,
						false,
						new BranchProtectionResponse.Actors(
								List.of(),
								List.of(
										new BranchProtectionResponse.Restrictions.Team(
												1L,
												null,
												"Ops",
												"ops",
												null
										)
								),
								List.of()
						),
						null
				)
		);
		var group = new BranchProtectionDriftGroup(
				desired.branchProtections,
				Map.of("main", actual),
				Map.of(),
				Set.of(),
				null,
				new RepoRef("owner", "repo")
		);

		assertThat(items(group)).extracting(DriftItem::path)
				.containsExactlyInAnyOrder(
						"branch_protection.main.required_pull_request_reviews.dismissal_restrictions.users",
						"branch_protection.main.required_pull_request_reviews.dismissal_restrictions.teams",
						"branch_protection.main.required_pull_request_reviews.bypass_pull_request_allowances.teams"
				);
	}

	@Test
	void dismissalRestrictionsAloneAskForTheReviewsSection() {
		var desired = Desired.withBranchProtection(
				Desired.repository("repo"),
				"main",
				Desired.branchProtection().withDismissalTeams(List.of("ops"))
		);
		var group = new BranchProtectionDriftGroup(
				desired.branchProtections,
				Map.of("main", matchingResponse("main")),
				Map.of(),
				Set.of(),
				null,
				new RepoRef("owner", "repo")
		);

		assertThat(items(group)).singleElement()
				.isInstanceOf(DriftItem.SectionMissing.class)
				.extracting(DriftItem::path)
				.isEqualTo(
						"branch_protection.main.required_pull_request_reviews"
				);
	}

	private static ActualBranchProtection parsed(String json) {
		return ActualTypes
				.branchProtection(read(json, BranchProtectionResponse.class));
	}

	private static <T> T read(String json, Class<T> type) {
		try {
			return new ObjectMapper()
					.setPropertyNamingStrategy(
							PropertyNamingStrategies.SNAKE_CASE
					)
					.readValue(json, type);
		} catch (JsonProcessingException e) {
			throw new IllegalStateException(e);
		}
	}

	private static BranchProtectionDriftGroup group(
			Drifty.BranchProtection wanted,
			String actual
	) {
		return new BranchProtectionDriftGroup(
				Map.of("main", wanted),
				Map.of("main", parsed(actual)),
				Map.of(),
				Set.of(),
				null,
				new RepoRef("owner", "repo")
		);
	}

	@Test
	void requiredSignaturesAreComparedBothWays() {
		assertThat(
				messages(
						group(
								Desired.branchProtection()
										.withRequiredSignatures(true),
								"{}"
						)
				)
		).containsExactly(
				"branch_protection.main.required_signatures: want=true got=false"
		);
		assertThat(messages(group(Desired.branchProtection(), """
				{"required_signatures": {"enabled": true}}
				"""))).containsExactly(
				"branch_protection.main.required_signatures: want=false got=true"
		);
	}

	private static final String NOBODY_MAY_PUSH = """
			{"restrictions": {"users": [], "teams": [], "apps": []}}
			""";

	@Test
	void nobodyMayPushIsNotTheSameAsNoRestriction() {
		var nobody = Desired.branchProtection().withRestrictPushes(true);

		assertThat(messages(group(nobody, NOBODY_MAY_PUSH))).isEmpty();
		assertThat(messages(group(nobody, "{}"))).containsExactly(
				"branch_protection.main.restrictions: missing"
		);
		assertThat(
				messages(group(Desired.branchProtection(), NOBODY_MAY_PUSH))
		).containsExactly(
				"branch_protection.main.restrictions: extra (should not exist)"
		);
	}

	@Test
	void namingSomebodyStillRestrictsPushesOnItsOwn() {
		var alice = Desired.branchProtection().withUsers(List.of("alice"));

		assertThat(messages(group(alice, "{}"))).containsExactly(
				"branch_protection.main.restrictions: missing"
		);
		assertThat(messages(group(alice, NOBODY_MAY_PUSH))).containsExactly(
				"branch_protection.main.restrictions.users missing: [alice]"
		);
		assertThat(messages(group(alice, """
				{"restrictions": {"users": [{"login": "alice"}],
				                  "teams": [], "apps": []}}
				"""))).isEmpty();
	}

	private static final String DISMISSALS = "branch_protection.main.required_pull_request_reviews.dismissal_restrictions";

	private static final String NOBODY_MAY_DISMISS = """
			{"required_pull_request_reviews": {
			  "dismiss_stale_reviews": false,
			  "require_code_owner_reviews": false,
			  "dismissal_restrictions": {"users": [], "teams": [], "apps": []}
			}}
			""";

	/** Reported, and never offered as something {@code --fix} can clear. */
	@Test
	void nobodyMayDismissIsReportedAndNotOffered() {
		var nobody = Desired.branchProtection().withRestrictDismissals(true);

		assertThat(messages(group(nobody, NOBODY_MAY_DISMISS))).isEmpty();

		for (var group : List.of(
				group(nobody, "{}"),
				group(Desired.branchProtection(), NOBODY_MAY_DISMISS)
		)) {
			assertThat(group.detect()).singleElement().satisfies(fix -> {
				assertThat(fix.actionable()).isFalse();
				assertThat(fix.items()).extracting(DriftItem::path)
						.containsExactly(DISMISSALS);
				assertThat(fix.fix().execute().unfixedItems()).hasSize(1);
			});
		}
	}

	/** A protection still to be created says what creating it leaves out. */
	@Test
	void aMissingProtectionReportsTheDismissalItCannotCreate() {
		var group = new BranchProtectionDriftGroup(
				Map.of(
						"main",
						Desired.branchProtection().withRestrictDismissals(true)
				),
				Map.of(),
				Map.of(),
				Set.of(),
				null,
				new RepoRef("owner", "repo")
		);

		assertThat(messages(group)).containsExactlyInAnyOrder(
				"branch_protection.main: missing",
				DISMISSALS + ": missing"
		);
	}

	/**
	 * No config can declare an actor GitHub does not name, so it is reported,
	 * and no write is offered that would drop it.
	 */
	@Test
	void anActorGitHubDoesNotNameIsReportedAndNeverDropped() {
		String unnamed = "{\"users\": [{}], \"teams\": [], \"apps\": []}";
		String reviews = """
				{"required_pull_request_reviews": {
				  "dismiss_stale_reviews": false,
				  "require_code_owner_reviews": false,
				  "%s": %s}}
				""";
		var byPath = Map.of(
				"restrictions",
				"{\"restrictions\": " + unnamed + "}",
				"required_pull_request_reviews.dismissal_restrictions",
				reviews.formatted("dismissal_restrictions", unnamed),
				"required_pull_request_reviews.bypass_pull_request_allowances",
				reviews.formatted("bypass_pull_request_allowances", unnamed)
		);

		byPath.forEach((path, actual) -> {
			assertThat(messages(group(Desired.branchProtection(), actual)))
					.containsExactly(
							"branch_protection.main." + path
									+ " extra: [an actor GitHub does not name]"
					);
			assertThat(
					group(
							Desired.branchProtection().withEnforceAdmins(true),
							actual
					).detect()
			).hasSize(2)
					.noneMatch(DriftFix::actionable)
					.flatExtracting(fix -> fix.fix().execute().unfixedItems())
					.extracting(FixResult.Unfixed::outcome)
					.containsOnly(CheckResult.Outcome.LEFT_ALONE);
		});
	}

	/** What the config has wrong counts before what drifty cannot write. */
	@Test
	void anAbsentBranchIsAFailureWhateverItsRuleHolds() {
		for (String actual : List.of(
				"{}",
				NOBODY_MAY_DISMISS,
				"{\"restrictions\": {\"users\": [{}], \"teams\": [], \"apps\": []}}"
		)) {
			var fixes = declaring(
					"main",
					Map.of("main", parsed(actual)),
					Map.of(),
					Set.of("main")
			).detect();

			assertThat(fixes).noneMatch(DriftFix::actionable)
					.flatExtracting(fix -> fix.fix().execute().unfixedItems())
					.isNotEmpty()
					.allSatisfy(unfixed -> {
						assertThat(unfixed.reason())
								.startsWith("the branch does not exist");
						assertThat(unfixed.outcome())
								.isEqualTo(CheckResult.Outcome.FAILED);
					});
		}
	}

	@Test
	void anotherCaseIsTheSameActor() {
		var wanted = Desired.branchProtection()
				.withUsers(List.of("Alice"))
				.withTeams(List.of("Core"))
				.withApps(List.of("Bot"))
				.withDismissalUsers(List.of("Alice"))
				.withDismissalTeams(List.of("Core"))
				.withDismissalApps(List.of("Bot"))
				.withBypassPullRequestUsers(List.of("Alice"))
				.withBypassPullRequestTeams(List.of("Core"))
				.withBypassPullRequestApps(List.of("Bot"));
		String protection = """
				{"restrictions": %1$s,
				 "required_pull_request_reviews": {
				   "dismiss_stale_reviews": false,
				   "require_code_owner_reviews": false,
				   "dismissal_restrictions": %1$s,
				   "bypass_pull_request_allowances": %1$s}}
				""";

		assertThat(messages(group(wanted, protection.formatted("""
				{"users": [{"login": "alice"}],
				 "teams": [{"slug": "core"}],
				 "apps": [{"slug": "bot"}]}
				""")))).isEmpty();

		String reviews = "branch_protection.main.required_pull_request_reviews.";
		assertThat(messages(group(wanted, protection.formatted("""
				{"users": [{"login": "alice"}, {"login": "malice"}],
				 "teams": [{"slug": "core"}],
				 "apps": [{"slug": "bot"}]}
				""")))).containsExactlyInAnyOrder(
				"branch_protection.main.restrictions.users extra: [malice]",
				reviews + "dismissal_restrictions.users extra: [malice]",
				reviews + "bypass_pull_request_allowances.users extra: [malice]"
		);
	}

	@Test
	void anExtraProtectionStaysWhenAnUpdateFailed(WireMockRuntimeInfo wm) {
		stubFor(put(anyUrl()).willReturn(aResponse().withStatus(422)));
		stubFor(delete(anyUrl()).willReturn(aResponse().withStatus(204)));
		var group = new BranchProtectionDriftGroup(
				Map.of("main", Desired.branchProtection()),
				Map.of("old", matchingResponse("old")),
				Map.of(),
				Set.of(),
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				new RepoRef("owner", "repo")
		);

		var outcome = DriftFixer.applyFixes(Map.of(group, group.detect()));

		assertThat(outcome.fixed()).isEmpty();
		assertThat(outcome.unfixed()).hasSize(2);
		verify(0, deleteRequestedFor(anyUrl()));
	}

	/** GitHub has the rule for the pattern, declared or not. */
	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	void aPatternRuleThatIsThereHoldsNothingBack(
			boolean declared,
			WireMockRuntimeInfo wm
	) {
		stubFor(delete(anyUrl()).willReturn(aResponse().withStatus(204)));
		var group = new BranchProtectionDriftGroup(
				declared ? Map.of("release/*", Desired.branchProtection())
						: Map.of(),
				Map.of("old", matchingResponse("old")),
				Map.of("release/*", Set.of()),
				Set.of(),
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				new RepoRef("owner", "repo")
		);

		var outcome = DriftFixer.applyFixes(Map.of(group, group.detect()));

		assertThat(outcome.unfixed()).hasSize(1);
		assertThat(outcome.fixed()).extracting(DriftItem::path)
				.containsExactly("branch_protection.old");
	}

	/** The group's drifts, and those of a ruleset the config does not name. */
	private static Map<DriftGroup<Drifty.GroupName>, List<DriftFix>> besideAnExtraRuleset(
			BranchProtectionDriftGroup group,
			WireMockRuntimeInfo wm
	) {
		var rulesets = new RulesetDriftGroup(
				Map.of(),
				List.of(ActualTypes.ruleset(read("""
						{"id": 42, "name": "old", "target": "branch",
						 "enforcement": "active", "bypass_actors": [],
						 "rules": []}
						""", RulesetDetailsResponse.class))),
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				new RepoRef("owner", "repo")
		);
		var drifts = new LinkedHashMap<DriftGroup<Drifty.GroupName>, List<DriftFix>>();
		drifts.put(group, group.detect());
		drifts.put(rulesets, rulesets.detect());
		return drifts;
	}

	private static void assertAnExtraRulesetStays(
			BranchProtectionDriftGroup group,
			WireMockRuntimeInfo wm
	) {
		stubFor(delete(anyUrl()).willReturn(aResponse().withStatus(204)));

		var outcome = DriftFixer.applyFixes(besideAnExtraRuleset(group, wm));

		assertThat(outcome.fixed()).isEmpty();
		assertThat(outcome.unfixedItems()).extracting(DriftItem::path)
				.contains("rulesets.old");
		verify(0, deleteRequestedFor(anyUrl()));
	}

	private static BranchProtectionDriftGroup declaring(
			String branch,
			Map<String, ActualBranchProtection> actual,
			Map<String, Set<String>> patternRules,
			Set<String> absentBranches
	) {
		return new BranchProtectionDriftGroup(
				Map.of(
						branch,
						Desired.branchProtection().withEnforceAdmins(true)
				),
				actual,
				patternRules,
				absentBranches,
				null,
				new RepoRef("owner", "repo")
		);
	}

	@Test
	void anExtraRulesetStaysWhileABranchCannotBeProtected(
			WireMockRuntimeInfo wm
	) {
		assertAnExtraRulesetStays(
				declaring(
						"main",
						Map.of(),
						Map.of("ma*", Set.of("main")),
						Set.of()
				),
				wm
		);
		assertAnExtraRulesetStays(
				declaring("main", Map.of(), Map.of(), Set.of("main")),
				wm
		);
	}

	@Test
	void anExtraRulesetStaysWhileAChangeCanOnlyBeReported(
			WireMockRuntimeInfo wm
	) {
		assertAnExtraRulesetStays(
				declaring(
						"main",
						Map.of("main", parsed("{}")),
						Map.of(),
						Set.of("main")
				),
				wm
		);
		assertAnExtraRulesetStays(group(Desired.branchProtection(), """
				{"restrictions": {"users": [{}], "teams": [], "apps": []}}
				"""), wm);
		assertAnExtraRulesetStays(
				group(
						Desired.branchProtection().withRestrictDismissals(true),
						"{}"
				),
				wm
		);
	}

	@Test
	void aDeletionThatHasToWaitIsNotOffered(WireMockRuntimeInfo wm) {
		var unwritable = declaring("release/*", Map.of(), Map.of(), Set.of());
		var writable = declaring("main", Map.of(), Map.of(), Set.of());

		assertThat(DriftFixer.fixPreview(besideAnExtraRuleset(unwritable, wm)))
				.isEmpty();
		assertThat(DriftFixer.fixPreview(besideAnExtraRuleset(writable, wm)))
				.containsExactly("branch_protection", "rulesets");
	}

}
