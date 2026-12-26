package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

public enum IssueTypeColor {
	@JsonProperty("gray")
	GRAY, @JsonProperty("blue")
	BLUE, @JsonProperty("green")
	GREEN, @JsonProperty("yellow")
	YELLOW, @JsonProperty("orange")
	ORANGE, @JsonProperty("red")
	RED, @JsonProperty("pink")
	PINK, @JsonProperty("purple")
	PURPLE
}
