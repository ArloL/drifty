package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.ActionsCacheRetention;
import io.github.arlol.githubcheck.client.ActionsCacheStorage;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * The most days and gigabytes of Actions cache a repository of an organization
 * may allow itself, each compared when the config declares it.
 * {@link ActionsCacheDriftGroup} is what a repository then uses.
 */
public class OrgActionsCacheLimitsDriftGroup
		extends DriftGroup<Drifty.OrgGroupName> {

	private final Drifty.ActionsCacheLimits desired;
	private final @Nullable Reading<Long> retentionDays;
	private final @Nullable Reading<Long> sizeGb;
	private final GitHubClient client;
	private final String org;

	/**
	 * @param retentionDays null when the config does not declare it, so nobody
	 *                      asked GitHub
	 * @param sizeGb        likewise
	 */
	public OrgActionsCacheLimitsDriftGroup(
			Drifty.ActionsCacheLimits desired,
			@Nullable Reading<Long> retentionDays,
			@Nullable Reading<Long> sizeGb,
			GitHubClient client,
			String org
	) {
		this.desired = desired;
		this.retentionDays = retentionDays;
		this.sizeGb = sizeGb;
		this.client = client;
		this.org = org;
	}

	@Override
	public Drifty.OrgGroupName name() {
		return Drifty.OrgGroupName.ORG_ACTIONS_CACHE_LIMITS;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		var fixes = new ArrayList<DriftFix>();
		Long days = desired.maxRetentionDays;
		if (days != null && retentionDays != null) {
			var limit = new ActionsCacheLimitFix(
					"max_retention_days",
					days,
					wanted -> client.updateOrgActionsCacheRetention(
							org,
							new ActionsCacheRetention(wanted)
					),
					() -> ActualTypes.actionsCacheRetention(
							client.getOrgActionsCacheRetention(org)
					)
			);
			fixes.addAll(retentionDays.fold(limit::detect, limit::unavailable));
		}
		Long size = desired.maxSizeGb;
		if (size != null && sizeGb != null) {
			var limit = new ActionsCacheLimitFix(
					"max_size_gb",
					size,
					wanted -> client.updateOrgActionsCacheStorage(
							org,
							new ActionsCacheStorage(wanted)
					),
					() -> ActualTypes.actionsCacheStorage(
							client.getOrgActionsCacheStorage(org)
					)
			);
			fixes.addAll(sizeGb.fold(limit::detect, limit::unavailable));
		}
		return fixes;
	}

}
