package io.github.arlol.githubcheck.client;

import org.jspecify.annotations.Nullable;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Which workflows an Actions policy is for and, for an organization's, which
 * repositories. GitHub takes one of the last three.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ActionsPolicyConditions(
		@Nullable WorkflowPath workflowPath,
		RulesetRequest.Conditions.@Nullable RepositoryName repositoryName,
		RulesetRequest.Conditions.@Nullable RepositoryId repositoryId,
		RulesetRequest.Conditions.@Nullable RepositoryProperty repositoryProperty
) {

	public static final String ALL_WORKFLOWS = "~ALL";

	/** Of a repository's own policy. */
	public ActionsPolicyConditions(@Nullable WorkflowPath workflowPath) {
		this(workflowPath, null, null, null);
	}

	public record WorkflowPath(
			@JsonProperty(required = true) List<String> include,
			List<String> exclude
	) {

		public WorkflowPath {
			include = include == null ? List.of() : List.copyOf(include);
			exclude = exclude == null ? List.of() : List.copyOf(exclude);
		}

	}

}
