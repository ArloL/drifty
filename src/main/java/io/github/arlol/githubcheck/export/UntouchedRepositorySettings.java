package io.github.arlol.githubcheck.export;

import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * What GitHub answers for a repository nobody has configured, which an export
 * leaves out. The schema leaves these fields unset, so it cannot say. GitHub
 * documents no default. All 100 repositories of one account answered these on
 * 2026-12-26, forks, archived ones and those without issues included.
 */
final class UntouchedRepositorySettings {

	static final Drifty.IssueCreationPolicy ISSUE_CREATION_POLICY = Drifty.IssueCreationPolicy.ALL;
	static final boolean SPONSORSHIPS = false;

	private UntouchedRepositorySettings() {
	}

}
