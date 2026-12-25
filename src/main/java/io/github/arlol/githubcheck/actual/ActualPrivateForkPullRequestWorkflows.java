package io.github.arlol.githubcheck.actual;

/**
 * What pull requests from a fork may do with the workflows of a private or
 * internal repository.
 */
public record ActualPrivateForkPullRequestWorkflows(
		boolean runWorkflows,
		boolean sendWriteTokens,
		boolean sendSecretsAndVariables,
		boolean requireApproval
) {
}
