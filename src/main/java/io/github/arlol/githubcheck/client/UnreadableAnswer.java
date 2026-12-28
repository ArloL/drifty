package io.github.arlol.githubcheck.client;

import java.util.stream.Collectors;

import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonMappingException;

/**
 * What the report says when drifty cannot read an answer of GitHub's: the
 * request without its query, the field, and Jackson's reason.
 */
final class UnreadableAnswer {

	private UnreadableAnswer() {
	}

	/** @param request the method and the path */
	static UnreadableAnswerException to(String request, Throwable problem) {
		return new UnreadableAnswerException(
				message(request, reason(problem)),
				problem
		);
	}

	static UnreadableAnswerException to(String request, String problem) {
		return new UnreadableAnswerException(message(request, problem));
	}

	private static String message(String request, String problem) {
		return "drifty cannot read GitHub's answer to " + request + ": "
				+ problem;
	}

	private static String reason(Throwable problem) {
		// Jackson's own words quote the answer here.
		if (problem instanceof JsonParseException
				|| problem.getCause() instanceof JsonParseException) {
			return "it is not valid JSON";
		}
		if (problem instanceof JsonMappingException mapping
				&& !mapping.getPath().isEmpty()) {
			return field(mapping) + ": " + words(mapping);
		}
		return problem instanceof JsonProcessingException json ? words(json)
				: String.valueOf(problem.getMessage());
	}

	/** Of a record that takes no null, Jackson names only the exception. */
	private static String words(JsonProcessingException problem) {
		return problem.getCause() instanceof NullPointerException
				? "a value in it is null"
				: problem.getOriginalMessage();
	}

	private static String field(JsonMappingException mapping) {
		return mapping.getPath()
				.stream()
				.map(
						step -> step.getFieldName() == null
								? "[" + step.getIndex() + "]"
								: "." + step.getFieldName()
				)
				.collect(Collectors.joining())
				.replaceFirst("^\\.", "");
	}

}
