package io.github.arlol.githubcheck.actual;

import java.util.List;

import org.jspecify.annotations.Nullable;

/**
 * What the {@code sub} claim of a workflow's OIDC token contains.
 *
 * @param includeClaimKeys    in the order they appear in the claim, null when
 *                            GitHub names none
 * @param useImmutableSubject null when GitHub does not say, which is when the
 *                            organization's setting applies
 */
public record ActualOidcSubjectClaim(
		boolean useDefault,
		@Nullable List<String> includeClaimKeys,
		@Nullable Boolean useImmutableSubject
) {

	public ActualOidcSubjectClaim {
		includeClaimKeys = includeClaimKeys == null ? null
				: List.copyOf(includeClaimKeys);
	}

}
