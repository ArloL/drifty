package io.github.arlol.githubcheck.client;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;

@GitHubEndpoint(response = "GET /repos/{owner}/{repo}/pages")
public record PagesResponse(
		String url,
		Status status,
		String cname,
		@JsonProperty("custom_404") boolean custom404,
		String htmlUrl,
		// Absent in legacy Pages responses that predate the build_type field.
		PagesBuildType buildType,
		Source source,
		@JsonProperty("public") boolean isPublic,
		String pendingDomainUnverifiedAt,
		ProtectedDomainState protectedDomainState,
		// Absent when no HTTPS certificate is configured.
		HttpsCertificate httpsCertificate,
		// Not in the spec's list of required fields.
		Boolean httpsEnforced
) {

	public enum Status {
		@JsonProperty("built")
		BUILT, @JsonProperty("building")
		BUILDING, @JsonProperty("errored")
		ERRORED
	}

	public enum ProtectedDomainState {
		@JsonProperty("pending")
		PENDING, @JsonProperty("verified")
		VERIFIED, @JsonProperty("unverified")
		UNVERIFIED
	}

	public record Source(
			@JsonProperty(required = true) String branch,
			@JsonProperty(required = true) String path
	) {
	}

	public record HttpsCertificate(
			State state,
			String description,
			List<String> domains,
			String expiresAt
	) {

		public HttpsCertificate {
			domains = domains == null ? null : List.copyOf(domains);
		}

		public enum State {
			@JsonProperty("new")
			NEW, @JsonProperty("authorization_created")
			AUTHORIZATION_CREATED, @JsonProperty("authorization_pending")
			AUTHORIZATION_PENDING, @JsonProperty("authorized")
			AUTHORIZED, @JsonProperty("authorization_revoked")
			AUTHORIZATION_REVOKED, @JsonProperty("issued")
			ISSUED, @JsonProperty("uploaded")
			UPLOADED, @JsonProperty("approved")
			APPROVED, @JsonProperty("errored")
			ERRORED, @JsonProperty("bad_authz")
			BAD_AUTHZ, @JsonProperty("destroy_pending")
			DESTROY_PENDING, @JsonProperty("dns_changed")
			DNS_CHANGED
		}

	}

}
