package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * GitHub answers {@code organization_members_only} and wants the same thing
 * written as {@code restricted}.
 */
public enum IssueFieldVisibility {
	@JsonProperty("organization_members_only")
	ORGANIZATION_MEMBERS_ONLY, @JsonProperty("restricted")
	RESTRICTED, @JsonProperty("all")
	ALL
}
