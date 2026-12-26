package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

/** The kinds of package registry an organization can have a login for. */
public enum PrivateRegistryType {

	@JsonProperty("maven_repository")
	MAVEN_REPOSITORY,

	@JsonProperty("nuget_feed")
	NUGET_FEED,

	@JsonProperty("goproxy_server")
	GOPROXY_SERVER,

	@JsonProperty("npm_registry")
	NPM_REGISTRY,

	@JsonProperty("rubygems_server")
	RUBYGEMS_SERVER,

	@JsonProperty("cargo_registry")
	CARGO_REGISTRY,

	@JsonProperty("composer_repository")
	COMPOSER_REPOSITORY,

	@JsonProperty("docker_registry")
	DOCKER_REGISTRY,

	@JsonProperty("git_source")
	GIT_SOURCE,

	@JsonProperty("helm_registry")
	HELM_REGISTRY,

	@JsonProperty("hex_organization")
	HEX_ORGANIZATION,

	@JsonProperty("hex_repository")
	HEX_REPOSITORY,

	@JsonProperty("pub_repository")
	PUB_REPOSITORY,

	@JsonProperty("python_index")
	PYTHON_INDEX,

	@JsonProperty("terraform_registry")
	TERRAFORM_REGISTRY

}
