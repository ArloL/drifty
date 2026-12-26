package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

/** How GitHub logs in to a private registry. */
public enum PrivateRegistryAuthType {

	@JsonProperty("token")
	TOKEN,

	@JsonProperty("username_password")
	USERNAME_PASSWORD,

	@JsonProperty("oidc_azure")
	OIDC_AZURE,

	@JsonProperty("oidc_aws")
	OIDC_AWS,

	@JsonProperty("oidc_jfrog")
	OIDC_JFROG,

	@JsonProperty("oidc_cloudsmith")
	OIDC_CLOUDSMITH,

	@JsonProperty("oidc_gcp")
	OIDC_GCP,

	@JsonProperty("anonymous")
	ANONYMOUS

}
