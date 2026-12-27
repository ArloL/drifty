package io.github.arlol.githubcheck.client;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import org.jspecify.annotations.Nullable;

/** An organization's template for the {@code sub} claim. */
@JsonInclude(JsonInclude.Include.NON_NULL)
@GitHubEndpoint(
		request = "PUT /orgs/{org}/actions/oidc/customization/sub",
		response = "GET /orgs/{org}/actions/oidc/customization/sub"
)
public record OrgOidcSubjectClaim(
		@JsonProperty(required = true) @Nullable List<String> includeClaimKeys,
		@Nullable Boolean useImmutableSubject
) {

	/** An organization that has none. */
	public static final OrgOidcSubjectClaim NONE = new OrgOidcSubjectClaim(
			null,
			null
	);

	public OrgOidcSubjectClaim {
		includeClaimKeys = includeClaimKeys == null ? null
				: List.copyOf(includeClaimKeys);
	}

}
