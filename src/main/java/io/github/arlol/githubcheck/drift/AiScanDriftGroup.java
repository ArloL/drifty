package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Function;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.actual.ActualAiScan;
import io.github.arlol.githubcheck.actual.ActualRepositoryAiScan;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.AiScanSettings.Scan;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.RepositoryAiScanSettings;
import io.github.arlol.githubcheck.drift.SettingTable.Setting;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Whether AI Scan may read a repository, each field compared when the config
 * declares it. What the organization has off, no repository can switch on, so
 * that is reported as unavailable and not tried.
 * <p>
 * The weekly scan comes after the scan it needs, because a refused request is
 * tried again field by field.
 *
 * @see OrgAiScanDriftGroup
 */
public class AiScanDriftGroup extends DriftGroup<Drifty.GroupName> {

	private final Drifty.RepositoryAiScan desired;
	private final @Nullable Reading<ActualRepositoryAiScan> actual;
	private final @Nullable ActualAiScan organization;
	private final GitHubClient client;
	private final RepoRef ref;

	/**
	 * @param actual       null when the config declares no field, so nobody
	 *                     asked GitHub
	 * @param organization what the owner allows, null where that is not known
	 */
	public AiScanDriftGroup(
			Drifty.RepositoryAiScan desired,
			@Nullable Reading<ActualRepositoryAiScan> actual,
			@Nullable ActualAiScan organization,
			GitHubClient client,
			RepoRef ref
	) {
		this.desired = desired;
		this.actual = actual;
		this.organization = organization;
		this.client = client;
		this.ref = ref;
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.AI_SCAN;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		return actual == null ? List.of()
				: actual.fold(this::compare, this::unavailable);
	}

	private List<DriftFix> compare(ActualRepositoryAiScan actual) {
		return new SettingTable<>(
				Scans::new,
				scans -> ActualTypes.repositoryAiScan(
						client.updateAiScan(
								ref,
								new RepositoryAiScanSettings(
										scans.pullRequests,
										scans.repository,
										scans.scheduled
								)
						)
				),
				actual,
				rows()
		).detect();
	}

	private List<DriftFix> unavailable(String reason) {
		return List.of(
				DriftFix.reported(
						rows().stream()
								.<DriftItem>map(
										row -> new DriftItem.Unavailable(
												row.path(),
												row.wanted(),
												reason
										)
								)
								.toList(),
						reason
				)
		);
	}

	private List<Setting<Scans, ActualRepositoryAiScan>> rows() {
		boolean noPullRequests = organization != null
				&& Boolean.FALSE.equals(organization.pullRequests());
		boolean noRepositories = organization != null
				&& Boolean.FALSE.equals(organization.repositories());
		var rows = new ArrayList<Setting<Scans, ActualRepositoryAiScan>>();
		add(
				rows,
				"pull_requests",
				desired.pullRequests,
				noPullRequests ? "aiScan.pullRequests" : null,
				ActualRepositoryAiScan::pullRequests,
				(scans, scan) -> scans.pullRequests = scan
		);
		add(
				rows,
				"repository",
				desired.repository,
				noRepositories ? "aiScan.repositories" : null,
				ActualRepositoryAiScan::repository,
				(scans, scan) -> scans.repository = scan
		);
		add(
				rows,
				"scheduled",
				desired.scheduled,
				noRepositories ? "aiScan.repositories" : null,
				ActualRepositoryAiScan::scheduled,
				(scans, scan) -> scans.scheduled = scan
		);
		return rows;
	}

	/** @param off the organization's field that keeps this one off, or null */
	private void add(
			List<Setting<Scans, ActualRepositoryAiScan>> rows,
			String path,
			@Nullable Boolean wanted,
			@Nullable String off,
			Function<ActualRepositoryAiScan, @Nullable Object> read,
			BiConsumer<Scans, Scan> write
	) {
		if (wanted == null) {
			return;
		}
		rows.add(
				wanted && off != null ? Setting.unavailable(
						path,
						wanted,
						read,
						"the organization " + ref.owner() + " has it off ("
								+ off
								+ "), and then no repository can switch it on"
				)
						: Setting.of(
								path,
								wanted,
								read,
								scans -> write.accept(scans, Scan.of(wanted))
						)
		);
	}

	/** The drifted fields of one PATCH. */
	private static final class Scans {

		private @Nullable Scan pullRequests;
		private @Nullable Scan repository;
		private @Nullable Scan scheduled;

	}

}
