package io.github.arlol.githubcheck.client;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;

import org.jspecify.annotations.Nullable;

/**
 * A custom property definition as {@code GET /orgs/{org}/properties/schema}
 * returns it. {@code default_value} is a string, or a list of strings for a
 * {@code multi_select} property, or null; Jackson leaves it as whichever it
 * finds and {@code ActualTypes} sorts it out. {@code source_type} says whether
 * the organization or its enterprise owns the definition.
 */
@GitHubEndpoint(response = "GET /orgs/{org}/properties/schema")
public record CustomPropertyResponse(
		@JsonProperty(required = true) String propertyName,
		String sourceType,
		@JsonProperty(required = true) String valueType,
		Boolean required,
		Object defaultValue,
		String description,
		List<String> allowedValues,
		String valuesEditableBy,
		@Nullable String regex,
		@Nullable Boolean requireExplicitValues
) {

	public CustomPropertyResponse {
		allowedValues = allowedValues == null ? null
				: List.copyOf(allowedValues);
	}

}
