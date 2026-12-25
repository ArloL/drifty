package io.github.arlol.githubcheck.actual;

import io.github.arlol.githubcheck.client.WorkflowState;

/**
 * An Actions workflow with a file in {@code .github/workflows}, named by that
 * file the way the config names it. The state is the client's enum: the schema
 * has no word for it, since a config only says which workflows are off.
 */
public record ActualWorkflow(
		long id,
		String fileName,
		WorkflowState state
) {
}
