package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.actual.ActualOidcSubjectClaim;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.OutcomeUnknownException;
import io.github.arlol.githubcheck.client.OidcSubjectClaimRequest;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.drift.SettingTable.Setting;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * What the {@code sub} claim of a workflow's OIDC token contains, compared
 * field by field where the config declares one.
 * <p>
 * A cloud provider lets a workflow in by this claim, so a value nobody asked
 * for breaks its logins. The PUT drops the stored keys if it leaves them out,
 * so what the config leaves unset is sent as GitHub has it, and the settings
 * are read again to see that it stayed. For the same reason a refused request
 * is never taken apart. Keys GitHub ignored beside the default are the
 * exception and left out: sent back, they would take effect.
 */
public class OidcSubjectClaimDriftGroup extends DriftGroup<Drifty.GroupName> {

	private static final String USE_DEFAULT = "use_default";
	private static final String INCLUDE_CLAIM_KEYS = "include_claim_keys";
	private static final String USE_IMMUTABLE_SUBJECT = "use_immutable_subject";

	private static final String STAYS_IMMUTABLE = "GitHub accepted the change but did not apply it: it still reports true. It was seen to ignore useImmutableSubject = false for a repository that was created with it on; leave the field unset or declare true";

	private final Drifty.OidcSubjectClaim desired;
	private final @Nullable ActualOidcSubjectClaim actual;
	private final GitHubClient client;
	private final RepoRef ref;

	/**
	 * @param actual null when the config declares none of the fields: nobody
	 *               asked GitHub
	 */
	public OidcSubjectClaimDriftGroup(
			Drifty.OidcSubjectClaim desired,
			@Nullable ActualOidcSubjectClaim actual,
			GitHubClient client,
			RepoRef ref
	) {
		this.desired = desired;
		this.actual = actual;
		this.client = client;
		this.ref = ref;
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.OIDC_SUBJECT_CLAIM;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		if (actual == null) {
			return List.of();
		}
		var ignored = new AtomicBoolean();
		return new SettingTable<>(
				() -> new Claim(actual, desired.includeClaimKeys != null),
				claim -> {
					ActualOidcSubjectClaim after = send(claim, actual);
					ignored.set(
							Boolean.FALSE.equals(desired.useImmutableSubject)
									&& Boolean.TRUE
											.equals(after.useImmutableSubject())
					);
					return after;
				},
				actual,
				rows()
		).detectAllOrNothing()
				.stream()
				.map(
						fix -> new DriftFix(
								fix.items()
										.stream()
										.map(
												OidcSubjectClaimDriftGroup::replaced
										)
										.toList(),
								() -> named(fix.fix().execute(), ignored.get()),
								fix.actionable()
						)
				)
				.toList();
	}

	/** The report of a fix names the old value: GitHub no longer has it. */
	private static DriftItem replaced(DriftItem item) {
		return item instanceof DriftItem.FieldMismatch(var path, var wanted, var got)
				? new DriftItem.Replaced(path, wanted, got)
				: item;
	}

	private static FixResult named(FixResult result, boolean staysImmutable) {
		return new FixResult(
				result.unfixedItems()
						.stream()
						.map(
								unfixed -> new FixResult.Unfixed(
										replaced(unfixed.item()),
										staysImmutable && unfixed.item()
												.path()
												.equals(USE_IMMUTABLE_SUBJECT)
														? STAYS_IMMUTABLE
														: unfixed.reason(),
										unfixed.unavailable()
								)
						)
						.toList()
		);
	}

	private List<Setting<Claim, ActualOidcSubjectClaim>> rows() {
		var rows = new ArrayList<Setting<Claim, ActualOidcSubjectClaim>>();
		Boolean useDefault = desired.useDefault;
		if (useDefault != null) {
			rows.add(
					Setting.of(
							USE_DEFAULT,
							useDefault,
							ActualOidcSubjectClaim::useDefault,
							claim -> claim.useDefault = useDefault
					)
			);
		}
		List<String> keys = desired.includeClaimKeys;
		if (keys != null) {
			rows.add(
					Setting.of(
							INCLUDE_CLAIM_KEYS,
							List.copyOf(keys),
							ActualOidcSubjectClaim::includeClaimKeys,
							claim -> claim.includeClaimKeys = List.copyOf(keys)
					)
			);
		}
		Boolean immutable = desired.useImmutableSubject;
		if (immutable != null) {
			rows.add(
					Setting.of(
							USE_IMMUTABLE_SUBJECT,
							immutable,
							ActualOidcSubjectClaim::useImmutableSubject,
							claim -> claim.useImmutableSubject = immutable
					)
			);
		}
		return rows;
	}

	private ActualOidcSubjectClaim send(
			Claim claim,
			ActualOidcSubjectClaim before
	) {
		ActualOidcSubjectClaim after;
		boolean sent = false;
		try {
			client.updateOidcSubjectClaim(ref, claim.request());
			sent = true;
			after = ActualTypes
					.oidcSubjectClaim(client.getOidcSubjectClaim(ref));
		} catch (GitHubApiException e) {
			if (!sent && !(e instanceof OutcomeUnknownException)) {
				throw e;
			}
			throw new GitHubApiException(
					e.getMessage()
							+ "; the claim may have changed all the same: before the fix it was "
							+ text(before),
					e
			);
		}
		var moved = new ArrayList<String>();
		if (desired.useDefault == null) {
			moved(moved, USE_DEFAULT, before.useDefault(), after.useDefault());
		}
		// GitHub ignores the keys beside the default, and declaring only
		// useDefault = false asks for whatever takes the default's place.
		if (desired.includeClaimKeys == null && !before.useDefault()
				&& !after.useDefault()) {
			moved(
					moved,
					INCLUDE_CLAIM_KEYS,
					before.includeClaimKeys(),
					after.includeClaimKeys()
			);
		}
		if (desired.useImmutableSubject == null) {
			moved(
					moved,
					USE_IMMUTABLE_SUBJECT,
					before.useImmutableSubject(),
					after.useImmutableSubject()
			);
		}
		if (!moved.isEmpty()) {
			throw new GitHubApiException(
					"GitHub took the change and also changed what the config leaves unset: "
							+ String.join(", ", moved)
							+ "; before the fix it was " + text(before)
							+ "; check the workflows that log in with OIDC"
			);
		}
		return after;
	}

	private static String text(ActualOidcSubjectClaim claim) {
		return USE_DEFAULT + " " + claim.useDefault() + ", "
				+ INCLUDE_CLAIM_KEYS + " " + claim.includeClaimKeys() + ", "
				+ USE_IMMUTABLE_SUBJECT + " " + claim.useImmutableSubject();
	}

	private static void moved(
			List<String> moved,
			String field,
			@Nullable Object before,
			@Nullable Object after
	) {
		if (!Objects.equals(before, after)) {
			moved.add(field + " from " + before + " to " + after);
		}
	}

	/** The settings to PUT, starting from the ones GitHub has. */
	private static final class Claim {

		private boolean useDefault;
		private @Nullable List<String> includeClaimKeys;
		private @Nullable Boolean useImmutableSubject;

		private Claim(ActualOidcSubjectClaim from, boolean keysDeclared) {
			useDefault = from.useDefault();
			includeClaimKeys = from.useDefault() && !keysDeclared ? null
					: from.includeClaimKeys();
			useImmutableSubject = from.useImmutableSubject();
		}

		private OidcSubjectClaimRequest request() {
			return new OidcSubjectClaimRequest(
					useDefault,
					includeClaimKeys,
					useImmutableSubject
			);
		}

	}

}
