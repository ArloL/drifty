package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

import java.util.Optional;
import java.util.Set;

/**
 * Legacy branch protection as it exists on GitHub, flattened to the settings
 * drifty compares.
 * <p>
 * GitHub wraps most of these in {@code {"enabled": bool}} objects, splits
 * status checks across two shapes, and omits whole sections rather than
 * returning them empty. That is the client's business — see
 * {@code ActualTypes}; the comparison sees plain values, with the genuinely
 * optional sections as {@link Optional}.
 */
public record ActualBranchProtection(
		boolean enforceAdmins,
		boolean requiredLinearHistory,
		boolean allowForcePushes,
		boolean allowDeletions,
		boolean blockCreations,
		boolean lockBranch,
		boolean allowForkSyncing,
		boolean requireConversationResolution,
		boolean requiredSignatures,
		boolean strictStatusChecks,
		Set<StatusCheck> requiredStatusChecks,
		Optional<PullRequestReviews> pullRequestReviews,
		Optional<Restrictions> restrictions
) {

	/**
	 * The review requirements. The two actor sets name who may dismiss a review
	 * and who may push without one, each as logins, team slugs and app slugs.
	 * Dismissal restrictions that are present and empty mean nobody may
	 * dismiss; absent ones mean anyone with write access may.
	 */
	public record PullRequestReviews(
			boolean dismissStaleReviews,
			boolean requireCodeOwnerReviews,
			@Nullable Integer requiredApprovingReviewCount,
			@Nullable Boolean requireLastPushApproval,
			Optional<Actors> dismissalRestrictions,
			Actors bypassPullRequestAllowances
	) {
	}

	/**
	 * @param unnamed whether GitHub lists somebody it does not name, so that
	 *                the three sets are not all of it
	 */
	public record Actors(
			Set<String> users,
			Set<String> teams,
			Set<String> apps,
			boolean unnamed
	) {

		public static final Actors NONE = new Actors(
				Set.of(),
				Set.of(),
				Set.of()
		);

		public Actors {
			users = Set.copyOf(users);
			teams = Set.copyOf(teams);
			apps = Set.copyOf(apps);
		}

		public Actors(Set<String> users, Set<String> teams, Set<String> apps) {
			this(users, teams, apps, false);
		}

		public boolean isEmpty() {
			return users.isEmpty() && teams.isEmpty() && apps.isEmpty()
					&& !unnamed;
		}

	}

	/**
	 * Who may push. Present and empty means nobody may.
	 *
	 * @param unnamed as for {@link Actors}
	 */
	public record Restrictions(
			Set<String> users,
			Set<String> teams,
			Set<String> apps,
			boolean unnamed
	) {

		public Restrictions {
			users = Set.copyOf(users);
			teams = Set.copyOf(teams);
			apps = Set.copyOf(apps);
		}

		public Restrictions(
				Set<String> users,
				Set<String> teams,
				Set<String> apps
		) {
			this(users, teams, apps, false);
		}

		public boolean isEmpty() {
			return users.isEmpty() && teams.isEmpty() && apps.isEmpty()
					&& !unnamed;
		}

	}

	public ActualBranchProtection {
		requiredStatusChecks = Set.copyOf(requiredStatusChecks);
	}

	public ActualBranchProtection withRequiredStatusChecks(
			Set<StatusCheck> checks
	) {
		return new ActualBranchProtection(
				enforceAdmins,
				requiredLinearHistory,
				allowForcePushes,
				allowDeletions,
				blockCreations,
				lockBranch,
				allowForkSyncing,
				requireConversationResolution,
				requiredSignatures,
				strictStatusChecks,
				checks,
				pullRequestReviews,
				restrictions
		);
	}

}
