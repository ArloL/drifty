package io.github.arlol.githubcheck.actual;

/**
 * Who may open issues.
 *
 * @param repositoryId what the mutation that changes it names the repository by
 * @param policy       in the config's spelling, or in GitHub's where the config
 *                     has none for it
 */
public record ActualIssueCreationPolicy(
		String repositoryId,
		String policy
) {
}
