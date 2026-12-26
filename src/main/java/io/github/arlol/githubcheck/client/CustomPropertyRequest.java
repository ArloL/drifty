package io.github.arlol.githubcheck.client;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

import org.jspecify.annotations.Nullable;

/**
 * Body of {@code PUT /orgs/{org}/properties/schema/{name}}. GitHub does not
 * document whether the PUT keeps or resets a field left out. So
 * {@code default_value}, {@code description} and {@code regex} are sent even
 * when null, and {@code require_explicit_values} whenever GitHub or the config
 * says something. The allowed values are only carried for the select types; the
 * other types reject them.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@GitHubEndpoint(
		request = "PUT /orgs/{org}/properties/schema/{custom_property_name}"
)
public record CustomPropertyRequest(
		String valueType,
		boolean required,
		@JsonInclude(JsonInclude.Include.ALWAYS) @Nullable Object defaultValue,
		@JsonInclude(JsonInclude.Include.ALWAYS) @Nullable String description,
		@Nullable List<String> allowedValues,
		@Nullable String valuesEditableBy,
		@JsonInclude(JsonInclude.Include.ALWAYS) @Nullable String regex,
		@Nullable Boolean requireExplicitValues
) {

	public CustomPropertyRequest {
		allowedValues = allowedValues == null ? null
				: List.copyOf(allowedValues);
	}

}
