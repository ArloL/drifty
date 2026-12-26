package io.github.arlol.githubcheck.actual;

import java.util.List;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.client.IssueFieldDataType;
import io.github.arlol.githubcheck.client.IssueFieldVisibility;
import io.github.arlol.githubcheck.client.IssueTypeColor;

/**
 * A field an organization has for its issues.
 *
 * @param description empty where there is none
 * @param options     in the order people see; empty for a field without any
 */
public record ActualIssueField(
		long id,
		String name,
		String description,
		IssueFieldDataType dataType,
		@Nullable IssueFieldVisibility visibility,
		List<Option> options
) {

	public ActualIssueField {
		options = List.copyOf(options);
	}

	/** @param description empty where there is none */
	public record Option(
			long id,
			String name,
			String description,
			@Nullable IssueTypeColor color
	) {
	}

}
