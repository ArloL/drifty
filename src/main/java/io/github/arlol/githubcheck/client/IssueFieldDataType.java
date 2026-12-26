package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

public enum IssueFieldDataType {
	@JsonProperty("text")
	TEXT, @JsonProperty("number")
	NUMBER, @JsonProperty("date")
	DATE, @JsonProperty("single_select")
	SINGLE_SELECT, @JsonProperty("multi_select")
	MULTI_SELECT
}
