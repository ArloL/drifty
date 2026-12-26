package io.github.arlol.githubcheck.export;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import io.github.arlol.githubcheck.actual.ActualBranchProtection;
import io.github.arlol.githubcheck.actual.StatusCheck;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * A branch protection rule, as the config lines that differ from the schema's
 * defaults.
 * <p>
 * The schema is flat: {@code pullRequestReviews} and {@code restrictions} are
 * plain fields of {@code BranchProtection}, not nested objects, while
 * {@link ActualBranchProtection} keeps GitHub's own nesting with both sections
 * {@code Optional} — {@code BranchProtectionDriftGroup} tells an absent section
 * apart from an empty one, reporting a whole section missing rather than
 * comparing field by field. Every field inside the reviews section already
 * defaults to "not configured" (false, null, or an empty listing), which is
 * exactly what an absent section means, so substituting that default in for a
 * missing {@code Optional} reaches the same "nothing to compare" outcome
 * without a second code path.
 * <p>
 * The two actor restrictions are the exception: one that names nobody is not an
 * absent one, so {@code restrictPushes} and {@code restrictDismissals} are
 * written for it. One that names somebody says so by its lists.
 */
public final class BranchProtectionExporter {

	/** What an absent {@code pullRequestReviews} means: nothing configured. */
	private static final ActualBranchProtection.PullRequestReviews NO_PULL_REQUEST_REVIEWS = new ActualBranchProtection.PullRequestReviews(
			false,
			false,
			null,
			null,
			Optional.empty(),
			ActualBranchProtection.Actors.NONE
	);

	private BranchProtectionExporter() {
	}

	/**
	 * @param branchExists whether REST could be asked which app a check has
	 *                     that GraphQL names none for
	 */
	public static PklNode.Member entry(
			String pattern,
			ActualBranchProtection actual,
			boolean branchExists,
			Drifty.BranchProtection base
	) {
		var members = new ArrayList<>(
				Fields.members(
						Fields.field(
								"enforceAdmins",
								actual.enforceAdmins(),
								base.enforceAdmins
						),
						Fields.field(
								"requiredLinearHistory",
								actual.requiredLinearHistory(),
								base.requiredLinearHistory
						),
						Fields.field(
								"allowForcePushes",
								actual.allowForcePushes(),
								base.allowForcePushes
						),
						Fields.field(
								"allowDeletions",
								actual.allowDeletions(),
								base.allowDeletions
						),
						Fields.field(
								"blockCreations",
								actual.blockCreations(),
								base.blockCreations
						),
						Fields.field(
								"lockBranch",
								actual.lockBranch(),
								base.lockBranch
						),
						Fields.field(
								"allowForkSyncing",
								actual.allowForkSyncing(),
								base.allowForkSyncing
						),
						Fields.field(
								"requireConversationResolution",
								actual.requireConversationResolution(),
								base.requireConversationResolution
						),
						Fields.field(
								"requiredSignatures",
								actual.requiredSignatures(),
								base.requiredSignatures
						),
						Fields.field(
								"strictStatusChecks",
								actual.strictStatusChecks(),
								base.strictStatusChecks
						)
				)
		);
		Fields.objects(
				"requiredStatusChecks",
				statusChecks(actual.requiredStatusChecks(), branchExists)
		).ifPresent(members::add);

		members.addAll(
				pullRequestReviewsMembers(
						actual.pullRequestReviews()
								.orElse(NO_PULL_REQUEST_REVIEWS),
						base
				)
		);
		actual.restrictions()
				.ifPresent(
						restrictions -> members
								.addAll(restrictionsMembers(restrictions, base))
				);

		return new PklNode.Field(pattern, new PklNode.Obj(members));
	}

	private static List<PklNode.Member> pullRequestReviewsMembers(
			ActualBranchProtection.PullRequestReviews rpr,
			Drifty.BranchProtection base
	) {
		var dismissal = rpr.dismissalRestrictions()
				.orElse(ActualBranchProtection.Actors.NONE);
		boolean nobodyMayDismiss = rpr.dismissalRestrictions().isPresent()
				&& dismissal.isEmpty();
		return Fields.members(
				Fields.field(
						"requiredApprovingReviewCount",
						rpr.requiredApprovingReviewCount(),
						toInteger(base.requiredApprovingReviewCount)
				),
				Fields.field(
						"dismissStaleReviews",
						rpr.dismissStaleReviews(),
						base.dismissStaleReviews
				),
				Fields.field(
						"requireCodeOwnerReviews",
						rpr.requireCodeOwnerReviews(),
						base.requireCodeOwnerReviews
				),
				Fields.field(
						"requireLastPushApproval",
						rpr.requireLastPushApproval(),
						base.requireLastPushApproval
				),
				Fields.note(
						"restrictDismissals: --fix reports this setting and cannot turn it on",
						nobodyMayDismiss,
						base.restrictDismissals
				),
				Fields.field(
						"restrictDismissals",
						nobodyMayDismiss,
						base.restrictDismissals
				),
				unnamedNote("dismissal restrictions", dismissal.unnamed()),
				Fields.strings(
						"dismissalUsers",
						dismissal.users(),
						base.dismissalUsers
				),
				Fields.strings(
						"dismissalTeams",
						dismissal.teams(),
						base.dismissalTeams
				),
				Fields.strings(
						"dismissalApps",
						dismissal.apps(),
						base.dismissalApps
				),
				unnamedNote(
						"bypass allowances",
						rpr.bypassPullRequestAllowances().unnamed()
				),
				Fields.strings(
						"bypassPullRequestUsers",
						rpr.bypassPullRequestAllowances().users(),
						base.bypassPullRequestUsers
				),
				Fields.strings(
						"bypassPullRequestTeams",
						rpr.bypassPullRequestAllowances().teams(),
						base.bypassPullRequestTeams
				),
				Fields.strings(
						"bypassPullRequestApps",
						rpr.bypassPullRequestAllowances().apps(),
						base.bypassPullRequestApps
				)
		);
	}

	private static List<PklNode.Member> restrictionsMembers(
			ActualBranchProtection.Restrictions restrictions,
			Drifty.BranchProtection base
	) {
		return Fields.members(
				unnamedNote("restrictions", restrictions.unnamed()),
				Fields.field(
						"restrictPushes",
						restrictions.isEmpty(),
						base.restrictPushes
				),
				Fields.strings("users", restrictions.users(), base.users),
				Fields.strings("teams", restrictions.teams(), base.teams),
				Fields.strings("apps", restrictions.apps(), base.apps)
		);
	}

	private static Optional<PklNode.Member> unnamedNote(
			String section,
			boolean unnamed
	) {
		return Fields.note(
				section + ": GitHub lists an actor it does not name, which is reported and cannot be declared",
				unnamed,
				false
		);
	}

	/** The schema has no default for a nullable {@code Int}; null it stays. */
	private static @Nullable Integer toInteger(@Nullable Long value) {
		return value == null ? null : value.intValue();
	}

	private static List<PklNode> statusChecks(
			Set<StatusCheck> checks,
			boolean branchExists
	) {
		return checks.stream()
				.sorted(Comparator.comparing(StatusCheck::context))
				.<PklNode>map(check -> statusCheck(check, branchExists))
				.toList();
	}

	/** Unset leaves the app to GitHub, so any app has to be said: -1. */
	private static PklNode.Obj statusCheck(
			StatusCheck check,
			boolean branchExists
	) {
		var members = new ArrayList<PklNode.Member>();
		members.add(Fields.required("context", check.context()).orElseThrow());
		Integer appId = check.appId();
		if (appId != null || branchExists) {
			members.add(
					Fields.required(
							"appId",
							appId == null ? -1L : appId.longValue()
					).orElseThrow()
			);
		}
		return new PklNode.Obj(members);
	}

}
