package io.github.arlol.githubcheck.client;

/** One Actions workflow, as {@code GET .../actions/workflows} lists it. */
@GitHubEndpoint(
		response = "GET /repos/{owner}/{repo}/actions/workflows/{workflow_id}",
		unmanaged = {
				"name — a workflow is named by its file, which is unique where the name is not",
				"deleted_at — the state already says deleted" }
)
public record WorkflowResponse(
		long id,
		String path,
		WorkflowState state
) {
}
