package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import io.github.arlol.githubcheck.PklTypes;
import io.github.arlol.githubcheck.actual.ActualSecurityAndAnalysis;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.SecurityAndAnalysis;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Whether others decide on a bypass of push protection, and who. Compared only
 * when declared. A config that names reviewers and leaves the switch open has
 * them compared while GitHub has it on; an empty list says nothing then,
 * because the schema's default is one.
 */
public class SecretScanningDelegatedBypassDriftGroup
		extends DriftGroup<Drifty.GroupName> {

	private final @Nullable Boolean desiredEnabled;
	private final boolean actualEnabled;
	private final List<Drifty.SecretScanningBypassReviewer> desiredReviewers;
	private final List<ActualSecurityAndAnalysis.BypassReviewer> actualReviewers;
	private final GitHubClient client;
	private final String owner;
	private final String repo;

	public SecretScanningDelegatedBypassDriftGroup(
			@Nullable Boolean desiredEnabled,
			List<Drifty.SecretScanningBypassReviewer> desiredReviewers,
			boolean actualEnabled,
			List<ActualSecurityAndAnalysis.BypassReviewer> actualReviewers,
			GitHubClient client,
			RepoRef ref
	) {
		this.desiredEnabled = desiredEnabled;
		this.actualEnabled = actualEnabled;
		this.desiredReviewers = List.copyOf(desiredReviewers);
		this.actualReviewers = List.copyOf(actualReviewers);
		this.client = client;
		this.owner = ref.owner();
		this.repo = ref.name();
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.SECRET_SCANNING_DELEGATED_BYPASS;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		// Reviewers are only honored when delegated bypass is enabled.
		boolean enabled = desiredEnabled == null ? actualEnabled
				: desiredEnabled;
		if (desiredEnabled == null
				&& (!enabled || desiredReviewers.isEmpty())) {
			return List.of();
		}
		var items = drift(enabled, actualEnabled, actualReviewers);
		var wanted = SecurityAndAnalysis.builder()
				.secretScanningDelegatedBypass(enabled);
		if (enabled) {
			wanted.secretScanningDelegatedBypassReviewers(
					desiredReviewers.stream()
							.map(
									r -> new SecurityAndAnalysis.BypassReviewer(
											r.reviewerId,
											PklTypes.reviewerType(
													r.reviewerType
											),
											PklTypes.reviewerMode(r.mode)
									)
							)
							.toList()
			);
		}
		return List.of(
				new DriftFix(
						items,
						() -> SecurityAndAnalysisFix.send(
								client,
								owner,
								repo,
								wanted.build(),
								after -> drift(
										enabled,
										after.secretScanningDelegatedBypass(),
										after.bypassReviewers()
								),
								items
						)
				)
		);
	}

	private List<DriftItem> drift(
			boolean enabled,
			boolean gotEnabled,
			List<ActualSecurityAndAnalysis.BypassReviewer> gotReviewers
	) {
		var items = new ArrayList<DriftItem>(
				compare("enabled", enabled, gotEnabled)
		);
		if (enabled) {
			Set<String> wanted = desiredReviewers.stream()
					.map(
							r -> new ActualSecurityAndAnalysis.BypassReviewer(
									r.reviewerType.toString(),
									r.reviewerId,
									r.mode.toString()
							).toString()
					)
					.collect(Collectors.toSet());
			Set<String> got = gotReviewers.stream()
					.map(ActualSecurityAndAnalysis.BypassReviewer::toString)
					.collect(Collectors.toSet());
			items.addAll(compare("reviewers", wanted, got));
		}
		return items;
	}

}
