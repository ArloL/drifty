package io.github.arlol.githubcheck.actual;

/**
 * Whether a repository shows a Sponsor button.
 *
 * @param repositoryId what the mutation that changes it names the repository by
 */
public record ActualSponsorships(
		String repositoryId,
		boolean enabled
) {
}
