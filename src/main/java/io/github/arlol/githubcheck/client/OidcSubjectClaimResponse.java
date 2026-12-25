package io.github.arlol.githubcheck.client;

import java.util.List;

import org.jspecify.annotations.Nullable;

@GitHubEndpoint(
		response = "GET /repos/{owner}/{repo}/actions/oidc/customization/sub",
		unmanaged = {
				"sub_claim_prefix — GitHub's own rendering of the other fields" }
)
public record OidcSubjectClaimResponse(
		@Nullable Boolean useDefault,
		@Nullable List<String> includeClaimKeys,
		@Nullable Boolean useImmutableSubject
) {

	public OidcSubjectClaimResponse {
		includeClaimKeys = includeClaimKeys == null ? null
				: List.copyOf(includeClaimKeys);
	}

}
