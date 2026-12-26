package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

public enum HostedRunnerImageSource {
	@JsonProperty("github")
	GITHUB, @JsonProperty("partner")
	PARTNER, @JsonProperty("custom")
	CUSTOM
}
