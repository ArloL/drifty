package io.github.arlol.githubcheck.client;

import org.jspecify.annotations.Nullable;

import java.util.List;

/** Which workflows a repository's Actions policy is for. */
public record ActionsPolicyConditions(
		@Nullable WorkflowPath workflowPath
) {

	public static final String ALL_WORKFLOWS = "~ALL";

	public record WorkflowPath(
			List<String> include,
			List<String> exclude
	) {

		public WorkflowPath {
			include = include == null ? List.of() : List.copyOf(include);
			exclude = exclude == null ? List.of() : List.copyOf(exclude);
		}

	}

}
