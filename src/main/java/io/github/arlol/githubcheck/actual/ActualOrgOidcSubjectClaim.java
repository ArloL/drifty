package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * An organization's template for the {@code sub} claim of its workflows' OIDC
 * tokens. Each field is null when GitHub does not state it, and both are where
 * nobody has set a template.
 *
 * @param includeClaimKeys in the order they appear in the claim
 */
public record ActualOrgOidcSubjectClaim(
		@Nullable List<String> includeClaimKeys,
		@Nullable Boolean useImmutableSubject
) {

	public ActualOrgOidcSubjectClaim {
		includeClaimKeys = includeClaimKeys == null ? null
				: List.copyOf(includeClaimKeys);
	}

}
