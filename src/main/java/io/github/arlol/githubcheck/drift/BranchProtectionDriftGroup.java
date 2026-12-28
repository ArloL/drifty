package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.actual.ActualBranchProtection;
import io.github.arlol.githubcheck.actual.StatusCheck;
import io.github.arlol.githubcheck.client.BranchPattern;
import io.github.arlol.githubcheck.client.BranchProtectionRequest;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * A repository's classic branch protections, one per branch.
 * <p>
 * An extra protection is deleted: the config can recreate all of it. The
 * exception is one with what GitHub's REST API lacks ({@link BeyondRest}),
 * which no config can bring back.
 * <p>
 * Signed commits have an endpoint of their own, which exists only on a branch
 * that is already protected, so they are a fix of their own and follow the PUT
 * when the protection is new.
 * <p>
 * "Nobody may dismiss reviews" is reported and never written. GitHub answers it
 * as a dismissal restriction naming nobody, and reads the same document as a
 * request to lift the restriction.
 * <p>
 * The PUT replaces the whole protection, so it is not sent where it would drop
 * something it cannot carry: that restriction, or an actor GitHub does not
 * name. {@link #cannotWrite} holds both. Whether it keeps what REST lacks
 * nobody has tried on GitHub, so until then such a protection is not written at
 * all ({@link #KEPT_BY_WRITE}).
 * <p>
 * A rule for a pattern belongs to every branch it matches, and REST addresses
 * one branch. A PUT there leaves the rule alone and splits off a copy for the
 * branch, and a DELETE answers 204 and does nothing, so a branch only a pattern
 * rule protects gets neither. A branch with a rule of its own does: GitHub
 * gives that one precedence.
 * <p>
 * Nor does a branch that does not exist, whose rule GitHub still lists: REST
 * answers every request there with a 404.
 * <p>
 * GitHub binds a status check that names no app to the one that last reported
 * it. An app nobody declared is therefore not compared, and stays as it is.
 */
public class BranchProtectionDriftGroup extends DriftGroup<Drifty.GroupName> {

	/** What GitHub shows over GraphQL alone, so that no request can send it. */
	private enum BeyondRest {

		REQUIRED_DEPLOYMENTS("required deployments"),
		FORCE_PUSH_BYPASS("a list of who may bypass the force-push block");

		private final String label;

		BeyondRest(String label) {
			this.label = label;
		}

	}

	/**
	 * What GitHub is known to keep when a protection is written. One that was
	 * tried and stays goes in here, and no longer holds the write back.
	 */
	private static final Set<BeyondRest> KEPT_BY_WRITE = Set.of();

	/** How a request says that any app may report a check. */
	private static final int ANY_APP = -1;

	private static final String CANNOT_SAY_NOBODY = "GitHub's API cannot say that nobody may dismiss reviews";

	private static final String PATTERN_RULE = "a classic protection rule for a pattern, which GitHub's REST API cannot address, so drifty does not touch it. Use a ruleset instead, change the rule in the repository's settings on GitHub, or leave branch_protection out through managed";

	private static final String ABSENT = "the branch does not exist, so GitHub's REST API cannot ";

	private static final String ABSENT_EXTRA = "a classic protection rule for a branch that does not exist, which GitHub's REST API therefore cannot reach. Delete the rule in the repository's settings on GitHub";

	private static final String ABSENT_UNCOVERED = ABSENT
			+ "protect it. Create the branch, or take it out of the config";

	private static final String ABSENT_CHANGED = ABSENT
			+ "change its protection. Create the branch, or change the rule in the repository's settings on GitHub";

	private final Map<String, Drifty.BranchProtection> desired;
	private final Map<String, ActualBranchProtection> actual;
	private final Map<String, Set<String>> patternRules;
	private final Set<String> absentBranches;
	private final GitHubClient client;
	private final String owner;
	private final String repo;

	public BranchProtectionDriftGroup(
			Map<String, Drifty.BranchProtection> desired,
			Map<String, ActualBranchProtection> actual,
			Map<String, Set<String>> patternRules,
			Set<String> absentBranches,
			GitHubClient client,
			RepoRef ref
	) {
		this.desired = Map.copyOf(desired);
		this.actual = Map.copyOf(actual);
		this.patternRules = Map.copyOf(patternRules);
		this.absentBranches = Set.copyOf(absentBranches);
		this.client = client;
		this.owner = ref.owner();
		this.repo = ref.name();
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.BRANCH_PROTECTION;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		var fixes = new ArrayList<DriftFix>();

		var remainingActual = new HashMap<>(actual);

		for (var entry : desired.entrySet()) {
			String pattern = entry.getKey();
			Drifty.BranchProtection wanted = entry.getValue();
			ActualBranchProtection got = remainingActual.remove(pattern);

			if (got == null) {
				if (!BranchPattern.isPattern(pattern)) {
					unprotectedFixes(pattern, wanted).stream()
							.map(DriftFix::holdingDeletions)
							.forEach(fixes::add);
				} else if (!patternRules.containsKey(pattern)) {
					fixes.add(
							outOfReach(pattern, PATTERN_RULE).holdingDeletions()
					);
				}
				continue;
			}

			// An absent branch counts before what drifty cannot write.
			for (DriftFix fix : changedFixes(pattern, wanted, got)) {
				fixes.add(
						(absentBranches.contains(pattern)
								? DriftFix.failed(fix.items(), ABSENT_CHANGED)
								: fix).holdingDeletions().changingProtection()
				);
			}
		}

		var deletions = new ArrayList<DriftFix>();
		for (var extra : remainingActual.entrySet()) {
			String actualName = extra.getKey();
			if (absentBranches.contains(actualName)) {
				fixes.add(outOfReach(actualName, ABSENT_EXTRA));
				continue;
			}
			String kept = notRecreatable(extra.getValue().beyondRest());
			if (kept != null) {
				fixes.add(
						DriftFix.reported(
								new DriftItem.SectionExtra(
										actualName,
										null,
										kept
								),
								kept
						)
				);
				continue;
			}
			var item = new DriftItem.SectionExtra(actualName);
			deletions.add(new DriftFix(item, () -> {
				client.deleteBranchProtection(owner, repo, actualName);
				return FixResult.success();
			}));
		}

		for (var pattern : new TreeSet<>(patternRules.keySet())) {
			fixes.add(outOfReach(pattern, PATTERN_RULE));
		}

		return deletingLast(fixes, deletions);
	}

	private static DriftFix outOfReach(String path, String reason) {
		return DriftFix
				.reported(new DriftItem.OutOfReach(path, reason), reason);
	}

	/** The config names what GitHub does not have. */
	private static DriftFix noSuchBranch(String branch, String reason) {
		return DriftFix
				.failed(new DriftItem.OutOfReach(branch, reason), reason);
	}

	/** A declared branch that has no rule of its own. */
	private List<DriftFix> unprotectedFixes(
			String branch,
			Drifty.BranchProtection wanted
	) {
		boolean absent = absentBranches.contains(branch);
		String protectedBy = patternRules.entrySet()
				.stream()
				.filter(
						rule -> absent
								? BranchPattern.matches(rule.getKey(), branch)
								: rule.getValue().contains(branch)
				)
				.map(Map.Entry::getKey)
				.sorted()
				.collect(Collectors.joining(" and "));
		if (protectedBy.isEmpty()) {
			return absent ? List.of(noSuchBranch(branch, ABSENT_UNCOVERED))
					: missingFixes(branch, wanted);
		}
		String rule = " the rule for " + protectedBy + ", " + PATTERN_RULE;
		return List.of(
				absent ? noSuchBranch(
						branch,
						ABSENT + "protect it. If it is created, it falls under"
								+ rule
				) : outOfReach(branch, "protected only by" + rule)
		);
	}

	private List<DriftFix> missingFixes(
			String pattern,
			Drifty.BranchProtection wanted
	) {
		var fixes = new ArrayList<DriftFix>();
		fixes.add(
				new DriftFix(
						new DriftItem.SectionMissing(pattern),
						updateAction(
								List.of(new DriftItem.SectionMissing(pattern)),
								pattern,
								wanted,
								Set.of(),
								wanted.requiredSignatures
						)
				)
		);
		nobodyMayDismiss(pattern, wanted, null).ifPresent(fixes::add);
		return fixes;
	}

	private List<DriftFix> changedFixes(
			String pattern,
			Drifty.BranchProtection wanted,
			ActualBranchProtection got
	) {
		var fixes = new ArrayList<DriftFix>();
		var dismissal = got.pullRequestReviews()
				.flatMap(
						ActualBranchProtection.PullRequestReviews::dismissalRestrictions
				)
				.orElse(null);

		String loss = lostByWrite(got.beyondRest());
		List<DriftItem> items = compareProtection(pattern, wanted, got);
		if (!items.isEmpty()) {
			String refusal = cannotWrite(wanted, got, dismissal);
			if (refusal == null) {
				refusal = loss;
			}
			fixes.add(
					refusal != null ? DriftFix.reported(items, refusal)
							: new DriftFix(
									items,
									updateAction(
											items,
											pattern,
											wanted,
											got.requiredStatusChecks(),
											wanted.requiredSignatures
													&& got.requiredSignatures()
									)
							)
			);
		}

		ocompare(
				key(pattern, ".required_signatures"),
				wanted.requiredSignatures,
				got.requiredSignatures()
		).ifPresent(
				item -> fixes.add(
						loss != null ? DriftFix.reported(item, loss)
								: new DriftFix(
										item,
										signaturesAction(
												pattern,
												wanted.requiredSignatures
										)
								)
				)
		);

		nobodyMayDismiss(pattern, wanted, dismissal).ifPresent(fixes::add);
		for (String section : unnamedActors(got)) {
			fixes.add(
					DriftFix.reported(
							new DriftItem.SetDrift(
									key(pattern, "." + section),
									Set.of(),
									Set.of("an actor GitHub does not name")
							),
							"drifty can neither declare nor keep an actor GitHub does not name; remove it in the branch's settings on GitHub"
					)
			);
		}
		return fixes;
	}

	/** Why a deletion would lose something for good, or null. */
	private static @Nullable String notRecreatable(
			ActualBranchProtection.BeyondRest got
	) {
		if (got.unread() != null) {
			return "drifty cannot tell whether a config could recreate it: "
					+ notShown(Set.of(BeyondRest.values()), got.unread());
		}
		String lost = describe(got, Set.of());
		return lost == null ? null
				: "no config could recreate it: GitHub's REST API lacks " + lost
						+ "; delete it in the branch's settings on GitHub if you do not want it";
	}

	/** The same of a write to a protection the config declares. */
	private static @Nullable String lostByWrite(
			ActualBranchProtection.BeyondRest got
	) {
		if (got.unread() != null) {
			var open = EnumSet.allOf(BeyondRest.class);
			open.removeAll(KEPT_BY_WRITE);
			return open.isEmpty() ? null : notShown(open, got.unread());
		}
		String lost = describe(got, KEPT_BY_WRITE);
		return lost == null ? null
				: "GitHub's REST API lacks " + lost
						+ ", and drifty does not know whether a write keeps that; make the change in the branch's settings on GitHub";
	}

	private static String notShown(Set<BeyondRest> open, String reason) {
		return "GitHub did not show whether it has "
				+ open.stream()
						.sorted()
						.map(setting -> setting.label)
						.collect(Collectors.joining(" or "))
				+ ", which its REST API lacks: " + reason;
	}

	/** What {@code got} has of it, except {@code kept}, or null. */
	private static @Nullable String describe(
			ActualBranchProtection.BeyondRest got,
			Set<BeyondRest> kept
	) {
		var lost = new ArrayList<String>();
		if (got.requiresDeployments()
				&& !kept.contains(BeyondRest.REQUIRED_DEPLOYMENTS)) {
			var names = new TreeSet<>(got.deploymentEnvironments());
			lost.add(
					"its required deployments" + (names.isEmpty() ? ""
							: " (" + String.join(", ", names) + ")")
			);
		}
		if (got.forcePushBypassers() > 0
				&& !kept.contains(BeyondRest.FORCE_PUSH_BYPASS)) {
			lost.add(
					"its list of who may bypass the force-push block (entries: "
							+ got.forcePushBypassers() + ")"
			);
		}
		return lost.isEmpty() ? null : String.join(" and ", lost);
	}

	/** Why the PUT would drop something it cannot carry, or null. */
	private static @Nullable String cannotWrite(
			Drifty.BranchProtection wanted,
			ActualBranchProtection got,
			ActualBranchProtection.@Nullable Actors dismissal
	) {
		if (dismissal != null && !wantsDismissalRestrictions(wanted)
				&& (wanted.restrictDismissals || dismissal.isEmpty())) {
			return CANNOT_SAY_NOBODY
					+ ", so writing this could lift the branch's dismissal restriction; make the change in its settings on GitHub";
		}
		if (!unnamedActors(got).isEmpty()) {
			return "writing this would remove an actor GitHub does not name from the branch's "
					+ String.join(" and ", unnamedActors(got));
		}
		return null;
	}

	/** The sections of {@code got} listing somebody GitHub does not name. */
	private static List<String> unnamedActors(ActualBranchProtection got) {
		var sections = new ArrayList<String>();
		if (got.restrictions()
				.filter(ActualBranchProtection.Restrictions::unnamed)
				.isPresent()) {
			sections.add("restrictions");
		}
		got.pullRequestReviews().ifPresent(reviews -> {
			String prefix = "required_pull_request_reviews.";
			if (reviews.dismissalRestrictions()
					.filter(ActualBranchProtection.Actors::unnamed)
					.isPresent()) {
				sections.add(prefix + "dismissal_restrictions");
			}
			if (reviews.bypassPullRequestAllowances().unnamed()) {
				sections.add(prefix + "bypass_pull_request_allowances");
			}
		});
		return sections;
	}

	/**
	 * @param owesSignatures whether the branch has to require signed commits
	 *                       once this is done. The PUT has no field for them,
	 *                       so its answer says whether they still have to be
	 *                       switched on.
	 */
	private DriftFix.FixAction updateAction(
			List<DriftItem> items,
			String pattern,
			Drifty.BranchProtection wanted,
			Set<StatusCheck> actualChecks,
			boolean owesSignatures
	) {
		return () -> {
			var answer = client.updateBranchProtection(
					owner,
					repo,
					pattern,
					buildBranchProtectionRequest(wanted, actualChecks)
			);
			if (owesSignatures && !ActualTypes.branchProtection(answer)
					.requiredSignatures()) {
				try {
					client.enableRequiredSignatures(owner, repo, pattern);
				} catch (GitHubApiException e) {
					return FixResult.failed(
							items,
							"the protection was written, but does not require signed commits: "
									+ e.getMessage()
					);
				}
			}
			return FixResult.success();
		};
	}

	private DriftFix.FixAction signaturesAction(
			String pattern,
			boolean required
	) {
		return () -> {
			if (required) {
				client.enableRequiredSignatures(owner, repo, pattern);
			} else {
				client.disableRequiredSignatures(owner, repo, pattern);
			}
			return FixResult.success();
		};
	}

	/**
	 * The drift between a dismissal restriction that names nobody and none at
	 * all, in either direction. One that names somebody is compared by its
	 * lists.
	 */
	private static Optional<DriftFix> nobodyMayDismiss(
			String pattern,
			Drifty.BranchProtection wanted,
			ActualBranchProtection.@Nullable Actors got
	) {
		String path = key(
				pattern,
				".required_pull_request_reviews.dismissal_restrictions"
		);
		if (wantsNobodyToDismiss(wanted) && got == null) {
			return Optional.of(
					DriftFix.reported(
							new DriftItem.SectionMissing(path),
							CANNOT_SAY_NOBODY
									+ "; switch it on in the branch's settings on GitHub"
					)
			);
		}
		if (got != null && got.isEmpty() && !wanted.restrictDismissals
				&& !wantsDismissalRestrictions(wanted)) {
			return Optional.of(
					DriftFix.reported(
							new DriftItem.SectionExtra(path),
							"nobody may dismiss reviews, which drifty cannot restore and so does not lift; switch it off in the branch's settings on GitHub, or set restrictDismissals = true to keep it"
					)
			);
		}
		return Optional.empty();
	}

	private List<DriftItem> compareProtection(
			String pattern,
			Drifty.BranchProtection wanted,
			ActualBranchProtection got
	) {
		List<DriftItem> items = new ArrayList<>(
				combine(
						compare(
								key(pattern, ".enforce_admins"),
								wanted.enforceAdmins,
								got.enforceAdmins()
						),
						compare(
								key(pattern, ".required_linear_history"),
								wanted.requiredLinearHistory,
								got.requiredLinearHistory()
						),
						compare(
								key(pattern, ".allow_force_pushes"),
								wanted.allowForcePushes,
								got.allowForcePushes()
						),
						compare(
								key(pattern, ".allow_deletions"),
								wanted.allowDeletions,
								got.allowDeletions()
						),
						compare(
								key(pattern, ".block_creations"),
								wanted.blockCreations,
								got.blockCreations()
						),
						compare(
								key(pattern, ".lock_branch"),
								wanted.lockBranch,
								got.lockBranch()
						),
						compare(
								key(pattern, ".allow_fork_syncing"),
								wanted.allowForkSyncing,
								got.allowForkSyncing()
						),
						compare(
								key(
										pattern,
										".require_conversation_resolution"
								),
								wanted.requireConversationResolution,
								got.requireConversationResolution()
						),
						compare(
								key(pattern, ".required_status_checks.strict"),
								wanted.strictStatusChecks,
								got.strictStatusChecks()
						),
						compare(
								key(pattern, ".required_status_checks"),
								desiredStatusChecks(
										wanted,
										got.requiredStatusChecks()
								),
								got.requiredStatusChecks()
						)
				)
		);

		comparePullRequestReviews(
				pattern,
				wanted,
				got.pullRequestReviews().orElse(null),
				items
		);
		compareRestrictions(
				pattern,
				wanted,
				got.restrictions().orElse(null),
				items
		);

		return items;
	}

	private static void comparePullRequestReviews(
			String pattern,
			Drifty.BranchProtection wanted,
			ActualBranchProtection.@Nullable PullRequestReviews rpr,
			List<DriftItem> items
	) {
		String prefix = key(pattern, ".required_pull_request_reviews");
		if (rpr == null) {
			if (wantsPullRequestReviews(wanted)) {
				items.add(new DriftItem.SectionMissing(prefix));
			}
			return;
		}

		ocompare(
				prefix + ".dismiss_stale_reviews",
				wanted.dismissStaleReviews,
				rpr.dismissStaleReviews()
		).ifPresent(items::add);

		ocompare(
				prefix + ".require_code_owner_reviews",
				wanted.requireCodeOwnerReviews,
				rpr.requireCodeOwnerReviews()
		).ifPresent(items::add);

		compareApprovingReviewCount(prefix, wanted, rpr, items);
		compareLastPushApproval(prefix, wanted, rpr, items);
		compareActors(
				prefix + ".dismissal_restrictions",
				wanted.dismissalUsers,
				wanted.dismissalTeams,
				wanted.dismissalApps,
				rpr.dismissalRestrictions()
						.orElse(ActualBranchProtection.Actors.NONE),
				items
		);
		compareActors(
				prefix + ".bypass_pull_request_allowances",
				wanted.bypassPullRequestUsers,
				wanted.bypassPullRequestTeams,
				wanted.bypassPullRequestApps,
				rpr.bypassPullRequestAllowances(),
				items
		);
	}

	private static void compareActors(
			String prefix,
			List<String> users,
			List<String> teams,
			List<String> apps,
			ActualBranchProtection.Actors got,
			List<DriftItem> items
	) {
		items.addAll(
				combine(
						compareNames(prefix + ".users", users, got.users()),
						compareNames(prefix + ".teams", teams, got.teams()),
						compareNames(prefix + ".apps", apps, got.apps())
				)
		);
	}

	private static void compareApprovingReviewCount(
			String prefix,
			Drifty.BranchProtection wanted,
			ActualBranchProtection.PullRequestReviews rpr,
			List<DriftItem> items
	) {
		Integer wantCount = wanted.requiredApprovingReviewCount != null
				? wanted.requiredApprovingReviewCount.intValue()
				: null;
		Integer actualCount = rpr.requiredApprovingReviewCount();
		boolean drifted = wantCount == null ? actualCount != null
				: !wantCount.equals(actualCount);
		if (drifted) {
			items.add(
					new DriftItem.FieldMismatch(
							prefix + ".required_approving_review_count",
							wantCount,
							actualCount
					)
			);
		}
	}

	private static void compareLastPushApproval(
			String prefix,
			Drifty.BranchProtection wanted,
			ActualBranchProtection.PullRequestReviews rpr,
			List<DriftItem> items
	) {
		Boolean wantLastPush = wanted.requireLastPushApproval;
		Boolean actualLastPush = rpr.requireLastPushApproval();
		boolean drifted = wantLastPush == null
				? Boolean.TRUE.equals(actualLastPush)
				: !wantLastPush.equals(actualLastPush);
		if (drifted) {
			items.add(
					new DriftItem.FieldMismatch(
							prefix + ".require_last_push_approval",
							wantLastPush,
							actualLastPush
					)
			);
		}
	}

	private static void compareRestrictions(
			String pattern,
			Drifty.BranchProtection wanted,
			ActualBranchProtection.@Nullable Restrictions restrictions,
			List<DriftItem> items
	) {
		if (restrictions == null) {
			if (wantsRestrictions(wanted)) {
				items.add(
						new DriftItem.SectionMissing(
								key(pattern, ".restrictions")
						)
				);
			}
			return;
		}
		if (restrictions.isEmpty() && !wantsRestrictions(wanted)) {
			items.add(
					new DriftItem.SectionExtra(key(pattern, ".restrictions"))
			);
			return;
		}

		items.addAll(
				compareNames(
						key(pattern, ".restrictions.users"),
						wanted.users,
						restrictions.users()
				)
		);

		items.addAll(
				compareNames(
						key(pattern, ".restrictions.teams"),
						wanted.teams,
						restrictions.teams()
				)
		);

		items.addAll(
				compareNames(
						key(pattern, ".restrictions.apps"),
						wanted.apps,
						restrictions.apps()
				)
		);
	}

	private static boolean wantsPullRequestReviews(
			Drifty.BranchProtection wanted
	) {
		return wanted.dismissStaleReviews || wanted.requireCodeOwnerReviews
				|| wanted.requiredApprovingReviewCount != null
				|| wanted.requireLastPushApproval != null
				|| wantsDismissalRestrictions(wanted)
				|| wantsBypassAllowances(wanted);
	}

	private static boolean wantsDismissalRestrictions(
			Drifty.BranchProtection wanted
	) {
		return !wanted.dismissalUsers.isEmpty()
				|| !wanted.dismissalTeams.isEmpty()
				|| !wanted.dismissalApps.isEmpty();
	}

	private static boolean wantsNobodyToDismiss(
			Drifty.BranchProtection wanted
	) {
		return wanted.restrictDismissals && !wantsDismissalRestrictions(wanted);
	}

	private static boolean wantsBypassAllowances(
			Drifty.BranchProtection wanted
	) {
		return !wanted.bypassPullRequestUsers.isEmpty()
				|| !wanted.bypassPullRequestTeams.isEmpty()
				|| !wanted.bypassPullRequestApps.isEmpty();
	}

	private static boolean wantsRestrictions(Drifty.BranchProtection wanted) {
		return wanted.restrictPushes || !wanted.users.isEmpty()
				|| !wanted.teams.isEmpty() || !wanted.apps.isEmpty();
	}

	private static String key(String pattern, String suffix) {
		return pattern + suffix;
	}

	/**
	 * What the PUT says of each declared check. GitHub picks an app where it
	 * names none, and takes {@link #ANY_APP} for any. So a check whose app
	 * nobody declared keeps what GitHub has, and only a new one is left to it.
	 */
	private static List<StatusCheck> requestedChecks(
			Drifty.BranchProtection wanted,
			Set<StatusCheck> got
	) {
		var checks = new LinkedHashSet<StatusCheck>();
		for (var sc : wanted.requiredStatusChecks) {
			if (sc.appId != null) {
				checks.add(new StatusCheck(sc.context, sc.appId.intValue()));
				continue;
			}
			var kept = got.stream()
					.filter(check -> check.context().equals(sc.context))
					.map(
							check -> check.appId() != null ? check
									: new StatusCheck(sc.context, ANY_APP)
					)
					.toList();
			checks.addAll(
					kept.isEmpty() ? List.of(new StatusCheck(sc.context, null))
							: kept
			);
		}
		return List.copyOf(checks);
	}

	/** The same as GitHub answers it, where any app is null. */
	private static Set<StatusCheck> desiredStatusChecks(
			Drifty.BranchProtection wanted,
			Set<StatusCheck> got
	) {
		return requestedChecks(wanted, got).stream()
				.map(
						check -> Integer.valueOf(ANY_APP).equals(check.appId())
								? new StatusCheck(check.context(), null)
								: check
				)
				.collect(Collectors.toSet());
	}

	private static BranchProtectionRequest buildBranchProtectionRequest(
			Drifty.BranchProtection args,
			Set<StatusCheck> actualChecks
	) {
		var checks = requestedChecks(args, actualChecks).stream()
				.map(
						check -> new BranchProtectionRequest.RequiredStatusChecks.StatusCheck(
								check.context(),
								check.appId()
						)
				)
				.toList();

		BranchProtectionRequest.RequiredPullRequestReviews rpr = null;
		if (wantsPullRequestReviews(args)) {
			rpr = new BranchProtectionRequest.RequiredPullRequestReviews(
					args.dismissStaleReviews,
					args.requireCodeOwnerReviews,
					args.requiredApprovingReviewCount != null
							? args.requiredApprovingReviewCount.intValue()
							: null,
					args.requireLastPushApproval,
					wantsDismissalRestrictions(args)
							? new BranchProtectionRequest.Actors(
									args.dismissalUsers,
									args.dismissalTeams,
									args.dismissalApps
							)
							: null,
					wantsBypassAllowances(args)
							? new BranchProtectionRequest.Actors(
									args.bypassPullRequestUsers,
									args.bypassPullRequestTeams,
									args.bypassPullRequestApps
							)
							: null
			);
		}

		BranchProtectionRequest.Restrictions restrictions = null;
		if (wantsRestrictions(args)) {
			restrictions = new BranchProtectionRequest.Restrictions(
					args.users,
					args.teams,
					args.apps
			);
		}

		return new BranchProtectionRequest(
				new BranchProtectionRequest.RequiredStatusChecks(
						args.strictStatusChecks,
						checks
				),
				args.enforceAdmins,
				rpr,
				restrictions,
				args.requiredLinearHistory,
				args.allowForcePushes,
				args.allowDeletions,
				args.blockCreations,
				args.requireConversationResolution,
				args.lockBranch,
				args.allowForkSyncing
		);
	}

}
