package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

/**
 * The features GitHub does not offer one repository, each as the reason it does
 * not; {@code null} means offered, or that nothing said otherwise.
 * <p>
 * Each is learned from a different place, which is why none of them is a
 * boolean on the record its setting is read from: the wiki, auto-merge, the
 * rulesets and branch protection from the owning account's plan, the
 * {@code security_and_analysis} toggles from the repository's visibility, owner
 * and that section's presence, code scanning from what its own endpoint
 * answers, the fork approval, the settings for private repositories and the
 * limit on pull requests from the visibility, the end of immutable releases
 * from the repository's own answer.
 *
 * @param paidSettings            why {@code has_wiki} and
 *                                {@code allow_auto_merge} cannot be turned on
 * @param rulesets                why the repository can have no ruleset
 * @param securityAndAnalysis     why none of the eight toggles GitHub carries
 *                                under {@code security_and_analysis} can be
 *                                turned on
 * @param codeScanning            why code scanning default setup cannot be
 *                                turned on — GitHub's own words
 * @param branchProtection        why no branch can have a classic protection
 * @param forkPullRequestApproval why the approval for outsiders' pull requests
 *                                cannot be set
 * @param privateActions          why neither the sharing of the repository's
 *                                actions, nor the workflows of a fork's pull
 *                                request, nor a labeled runner for Dependabot
 *                                can be set
 * @param pullRequestLimit        why outsiders' open pull requests cannot be
 *                                limited
 * @param immutableReleasesOff    why immutable releases cannot be turned off —
 *                                the one setting here that is on
 */
public record UnavailableFeatures(
		@Nullable String paidSettings,
		@Nullable String rulesets,
		@Nullable String securityAndAnalysis,
		@Nullable String codeScanning,
		@Nullable String branchProtection,
		@Nullable String forkPullRequestApproval,
		@Nullable String privateActions,
		@Nullable String pullRequestLimit,
		@Nullable String immutableReleasesOff
) {

	public static final UnavailableFeatures NONE = new UnavailableFeatures(
			null,
			null,
			null,
			null,
			null,
			null,
			null,
			null,
			null
	);

}
