package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.actual.ActualOrgOidcSubjectClaim;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.OrgOidcSubjectClaim;
import io.github.arlol.githubcheck.client.OutcomeUnknownException;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * An organization's template for the {@code sub} claim, compared field by field
 * where the config declares one.
 * <p>
 * As with {@link OidcSubjectClaimDriftGroup}, a value nobody asked for locks
 * workflows out of a cloud. So one request carries both fields, the undeclared
 * one as GitHub has it; a refused one is not taken apart; and the template is
 * read again to see that nothing else moved. The report of a fix names the old
 * value too, since the trust policies on the other side may still have it.
 */
public class OrgOidcSubjectClaimDriftGroup
		extends DriftGroup<Drifty.OrgGroupName> {

	private static final String KEYS = "include_claim_keys";
	private static final String IMMUTABLE = "use_immutable_subject";

	/** GitHub's own form of the claim, spelled as a template. */
	private static final List<String> DEFAULT_KEYS = List.of("repo", "context");

	private final Drifty.OrgOidcSubjectClaim desired;
	private final @Nullable Reading<ActualOrgOidcSubjectClaim> actual;
	private final GitHubClient client;
	private final String org;

	/**
	 * @param actual null when the config declares neither field, so nobody
	 *               asked GitHub
	 */
	public OrgOidcSubjectClaimDriftGroup(
			Drifty.OrgOidcSubjectClaim desired,
			@Nullable Reading<ActualOrgOidcSubjectClaim> actual,
			GitHubClient client,
			String org
	) {
		this.desired = desired;
		this.actual = actual;
		this.client = client;
		this.org = org;
	}

	@Override
	public Drifty.OrgGroupName name() {
		return Drifty.OrgGroupName.ORG_OIDC_SUBJECT_CLAIM;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		return actual == null ? List.of()
				: actual.fold(this::compare, this::unavailable);
	}

	private List<DriftFix> unavailable(String reason) {
		var items = new ArrayList<DriftItem>();
		if (desired.includeClaimKeys != null) {
			items.add(
					new DriftItem.Unavailable(
							KEYS,
							desired.includeClaimKeys,
							reason
					)
			);
		}
		if (desired.useImmutableSubject != null) {
			items.add(
					new DriftItem.Unavailable(
							IMMUTABLE,
							desired.useImmutableSubject,
							reason
					)
			);
		}
		return List.of(DriftFix.reported(items, reason));
	}

	private List<DriftFix> compare(ActualOrgOidcSubjectClaim before) {
		var items = drift(before);
		return List.of(new DriftFix(items, () -> {
			return write(before, items);
		}));
	}

	private static FixResult unfixed(List<DriftItem> items, String problem) {
		return new FixResult(
				items.stream()
						.map(item -> new FixResult.Unfixed(item, problem))
						.toList()
		);
	}

	private List<DriftItem> drift(ActualOrgOidcSubjectClaim actual) {
		var items = new ArrayList<DriftItem>();
		var keys = desired.includeClaimKeys;
		if (keys != null && !keys.equals(actual.includeClaimKeys())) {
			items.add(
					new DriftItem.Replaced(
							KEYS,
							keys,
							actual.includeClaimKeys()
					)
			);
		}
		Boolean immutable = desired.useImmutableSubject;
		if (immutable != null
				&& !immutable.equals(actual.useImmutableSubject())) {
			items.add(
					new DriftItem.Replaced(
							IMMUTABLE,
							immutable,
							actual.useImmutableSubject()
					)
			);
		}
		return items;
	}

	/** A failure says why, and names the template GitHub had. */
	private FixResult write(
			ActualOrgOidcSubjectClaim before,
			List<DriftItem> items
	) {
		try {
			send(before);
		} catch (OutcomeUnknownException e) {
			return unfixed(items, unknown(before, e));
		}
		ActualOrgOidcSubjectClaim after;
		try {
			after = ActualTypes
					.orgOidcSubjectClaim(client.getOrgOidcSubjectClaim(org));
		} catch (GitHubApiException e) {
			return unfixed(items, unknown(before, e));
		}
		String problem = problem(before, after);
		return problem == null ? FixResult.success(
				stated(before, after)
		) : unfixed(items, problem + "; before the fix it was " + text(before));
	}

	/**
	 * @return what a first template states that the config does not, or null
	 */
	private @Nullable String stated(
			ActualOrgOidcSubjectClaim before,
			ActualOrgOidcSubjectClaim after
	) {
		String field = null;
		if (desired.includeClaimKeys == null
				&& before.includeClaimKeys() == null
				&& after.includeClaimKeys() != null) {
			field = KEYS + " " + after.includeClaimKeys();
		}
		if (desired.useImmutableSubject == null
				&& before.useImmutableSubject() == null
				&& after.useImmutableSubject() != null) {
			field = IMMUTABLE + " " + after.useImmutableSubject();
		}
		return field == null ? null : "GitHub now also states " + field;
	}

	private static String unknown(
			ActualOrgOidcSubjectClaim before,
			GitHubApiException e
	) {
		return e.getMessage()
				+ "; the template may have changed all the same: before the fix it was "
				+ text(before);
	}

	private void send(ActualOrgOidcSubjectClaim before) {
		client.updateOrgOidcSubjectClaim(
				org,
				new OrgOidcSubjectClaim(
						desired.includeClaimKeys != null
								? desired.includeClaimKeys
								: keysOf(before),
						desired.useImmutableSubject != null
								? desired.useImmutableSubject
								: before.useImmutableSubject()
				)
		);
	}

	private @Nullable String problem(
			ActualOrgOidcSubjectClaim before,
			ActualOrgOidcSubjectClaim after
	) {
		if (!drift(after).isEmpty()) {
			return "GitHub accepted the change but did not apply it: it still reports "
					+ text(after);
		}
		String moved = moved(before, after);
		return moved == null ? null
				: "GitHub took the change and also changed what the config leaves unset: "
						+ moved + "; check the workflows that log in with OIDC";
	}

	private static String text(ActualOrgOidcSubjectClaim claim) {
		return KEYS + " " + claim.includeClaimKeys() + ", " + IMMUTABLE + " "
				+ claim.useImmutableSubject();
	}

	/** @return what changed of the undeclared field, or null */
	private @Nullable String moved(
			ActualOrgOidcSubjectClaim before,
			ActualOrgOidcSubjectClaim after
	) {
		if (desired.includeClaimKeys == null && !Objects
				.equals(before.includeClaimKeys(), after.includeClaimKeys())
				&& !(before.includeClaimKeys() == null && defaultKeys(after))) {
			return KEYS + " from " + before.includeClaimKeys() + " to "
					+ after.includeClaimKeys();
		}
		if (desired.useImmutableSubject == null
				&& !Objects.equals(
						before.useImmutableSubject(),
						after.useImmutableSubject()
				)
				&& !(before.useImmutableSubject() == null
						&& Boolean.FALSE.equals(after.useImmutableSubject()))) {
			return IMMUTABLE + " from " + before.useImmutableSubject() + " to "
					+ after.useImmutableSubject();
		}
		return null;
	}

	/** GitHub answers 400 to an empty list (tried on 2026-12-26). */
	private static @Nullable List<String> keysOf(
			ActualOrgOidcSubjectClaim claim
	) {
		var keys = claim.includeClaimKeys();
		return keys == null || keys.isEmpty() ? null : keys;
	}

	/** A first template states what applied without one. */
	private static boolean defaultKeys(ActualOrgOidcSubjectClaim claim) {
		var keys = Objects
				.requireNonNullElse(claim.includeClaimKeys(), DEFAULT_KEYS);
		return keys.isEmpty() || keys.equals(DEFAULT_KEYS);
	}

}
