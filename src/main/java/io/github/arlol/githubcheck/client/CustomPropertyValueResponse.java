package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * One entry of {@code GET /repos/{owner}/{repo}/properties/values}. The value
 * is a string, a list of strings for a {@code multi_select} property, or null
 * when the property has no value on this repository.
 */
@GitHubEndpoint(response = "GET /repos/{owner}/{repo}/properties/values")
public record CustomPropertyValueResponse(
		@JsonProperty(required = true) String propertyName,
		Object value
) {
}
