package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.List;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.actual.ActualArtifactAndLogRetention;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;

/** {@link ArtifactAndLogRetentionDriftGroup} for an organization. */
public class OrgArtifactAndLogRetentionDriftGroup
		extends DriftGroup<Drifty.OrgGroupName> {

	private final @Nullable Long desiredDays;
	private final @Nullable Reading<ActualArtifactAndLogRetention> actual;
	private final GitHubClient client;
	private final String org;

	/** @param actual null when {@code desiredDays} is: nobody asked GitHub */
	public OrgArtifactAndLogRetentionDriftGroup(
			@Nullable Long desiredDays,
			@Nullable Reading<ActualArtifactAndLogRetention> actual,
			GitHubClient client,
			String org
	) {
		this.desiredDays = desiredDays;
		this.actual = actual;
		this.client = client;
		this.org = org;
	}

	@Override
	public Drifty.OrgGroupName name() {
		return Drifty.OrgGroupName.ORG_ARTIFACT_AND_LOG_RETENTION;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		if (desiredDays == null || actual == null) {
			return List.of();
		}
		var fix = new ArtifactAndLogRetentionFix(
				desiredDays,
				"organization",
				() -> ActualTypes.artifactAndLogRetention(
						client.getOrgArtifactAndLogRetention(org)
				),
				body -> client.updateOrgArtifactAndLogRetention(org, body)
		);
		return actual.fold(fix::detect, fix::unavailable);
	}

}
