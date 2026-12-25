package io.github.arlol.githubcheck.export;

import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * How code scanning default setup runs where it was only switched on, which an
 * export leaves out. The schema leaves these fields unset, so it cannot say.
 * <p>
 * Source: GitHub's answer after a PATCH with nothing but the state, recorded on
 * 2026-04-03.
 */
final class UntouchedCodeScanning {

	static final Drifty.CodeScanningQuerySuite QUERY_SUITE = Drifty.CodeScanningQuerySuite.DEFAULT;
	static final Drifty.CodeScanningThreatModel THREAT_MODEL = Drifty.CodeScanningThreatModel.REMOTE;
	static final Drifty.RepositoryCodeScanningRunnerType RUNNER_TYPE = Drifty.RepositoryCodeScanningRunnerType.STANDARD;

	private UntouchedCodeScanning() {
	}

}
