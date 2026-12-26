package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.List;

import io.github.arlol.githubcheck.actual.ActualSponsorships;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.drift.SettingTable.Setting;
import io.github.arlol.githubcheck.pkl.Drifty;

/** The Sponsor button, compared when the config declares it. */
public class SponsorshipsDriftGroup extends DriftGroup<Drifty.GroupName> {

	private final @Nullable Boolean desired;
	private final @Nullable ActualSponsorships actual;
	private final GitHubClient client;
	private final RepoRef ref;

	/** @param actual null when the config does not declare it */
	public SponsorshipsDriftGroup(
			@Nullable Boolean desired,
			@Nullable ActualSponsorships actual,
			GitHubClient client,
			RepoRef ref
	) {
		this.desired = desired;
		this.actual = actual;
		this.client = client;
		this.ref = ref;
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.SPONSORSHIPS;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		if (desired == null || actual == null) {
			return List.of();
		}
		boolean wanted = desired;
		String id = actual.repositoryId();
		// One setting, so the request is whole before the row is written.
		Setting<Boolean, Boolean> row = Setting
				.of("", wanted, enabled -> enabled, _ -> {
				});
		return new SettingTable<>(
				() -> wanted,
				enabled -> client.updateSponsorships(ref, id, enabled),
				actual.enabled(),
				List.of(row)
		).detect();
	}

}
