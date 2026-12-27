package io.github.arlol.githubcheck.client;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import com.fasterxml.jackson.databind.AnnotationIntrospector;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.introspect.Annotated;
import com.fasterxml.jackson.databind.introspect.AnnotatedMember;
import com.fasterxml.jackson.databind.introspect.JacksonAnnotationIntrospector;

/**
 * The mappers for GitHub's answers. Both refuse one without a primitive
 * component. Which components may be primitive or
 * {@code @JsonProperty(required = true)} is in {@code docs/wire-contract.md}.
 */
final class WireMapper {

	private WireMapper() {
	}

	/** For what drifty reads: it refuses an answer without a required field. */
	static ObjectMapper reading() {
		return with(new RequiredIsNotNull());
	}

	/**
	 * For requests, and for the answer to a write. GitHub has accepted that
	 * one, so a field it leaves out must not make the write a failed one.
	 */
	static ObjectMapper writing() {
		return with(new NothingIsRequired());
	}

	private static ObjectMapper with(AnnotationIntrospector annotations) {
		return new ObjectMapper()
				.setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
				.configure(
						DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
						false
				)
				.configure(
						DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
						true
				)
				.setAnnotationIntrospector(annotations);
	}

	/** Jackson itself takes a null for a required field that is there. */
	private static final class RequiredIsNotNull
			extends JacksonAnnotationIntrospector {

		private static final long serialVersionUID = 1L;

		@Override
		public JsonSetter.Value findSetterInfo(Annotated annotated) {
			JsonProperty property = _findAnnotation(
					annotated,
					JsonProperty.class
			);
			return property != null && property.required()
					? JsonSetter.Value.forValueNulls(Nulls.FAIL)
					: super.findSetterInfo(annotated);
		}

	}

	private static final class NothingIsRequired
			extends JacksonAnnotationIntrospector {

		private static final long serialVersionUID = 1L;

		@Override
		public @Nullable Boolean hasRequiredMarker(AnnotatedMember member) {
			return null;
		}

	}

}
