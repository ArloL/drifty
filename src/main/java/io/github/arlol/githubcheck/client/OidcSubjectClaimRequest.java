package io.github.arlol.githubcheck.client;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

import org.jspecify.annotations.Nullable;

/**
 * GitHub drops the stored keys where {@code include_claim_keys} is left out.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@GitHubEndpoint(
		request = "PUT /repos/{owner}/{repo}/actions/oidc/customization/sub"
)
public record OidcSubjectClaimRequest(
		boolean useDefault,
		@Nullable List<String> includeClaimKeys,
		@Nullable Boolean useImmutableSubject
) {

	public OidcSubjectClaimRequest {
		includeClaimKeys = includeClaimKeys == null ? null
				: List.copyOf(includeClaimKeys);
	}

}
