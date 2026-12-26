package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.actual.ActualAiScan;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.AiScanSettings;
import io.github.arlol.githubcheck.client.AiScanSettings.Scan;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.drift.SettingTable.Setting;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Whether AI Scan may read an organization's pull requests and repositories,
 * each compared when the config declares it. Neither depends on the other, so a
 * refused request is tried again field by field.
 */
public class OrgAiScanDriftGroup extends DriftGroup<Drifty.OrgGroupName> {

	private final Drifty.AiScan desired;
	private final @Nullable Reading<ActualAiScan> actual;
	private final GitHubClient client;
	private final String org;
	private final Consumer<ActualAiScan> written;

	/**
	 * @param actual  null when nobody asked GitHub. It may be there although
	 *                the config declares neither field, since a repository that
	 *                switches AI Scan on depends on it
	 * @param written gets what GitHub has after each write
	 */
	public OrgAiScanDriftGroup(
			Drifty.AiScan desired,
			@Nullable Reading<ActualAiScan> actual,
			GitHubClient client,
			String org,
			Consumer<ActualAiScan> written
	) {
		this.desired = desired;
		this.actual = actual;
		this.client = client;
		this.org = org;
		this.written = written;
	}

	@Override
	public Drifty.OrgGroupName name() {
		return Drifty.OrgGroupName.ORG_AI_SCAN;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		return actual == null || rows().isEmpty() ? List.of()
				: actual.fold(this::compare, this::unavailable);
	}

	private List<DriftFix> compare(ActualAiScan actual) {
		return new SettingTable<>(Scans::new, this::send, actual, rows())
				.detect();
	}

	private ActualAiScan send(Scans scans) {
		var after = ActualTypes.aiScan(
				client.updateOrgAiScan(
						org,
						new AiScanSettings(
								scans.pullRequests,
								scans.repositories
						)
				)
		);
		written.accept(after);
		return after;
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

	private List<Setting<Scans, ActualAiScan>> rows() {
		var rows = new ArrayList<Setting<Scans, ActualAiScan>>();
		Boolean pullRequests = desired.pullRequests;
		if (pullRequests != null) {
			rows.add(
					Setting.of(
							"pull_requests",
							pullRequests,
							ActualAiScan::pullRequests,
							scans -> scans.pullRequests = Scan.of(pullRequests)
					)
			);
		}
		Boolean repositories = desired.repositories;
		if (repositories != null) {
			rows.add(
					Setting.of(
							"repositories",
							repositories,
							ActualAiScan::repositories,
							scans -> scans.repositories = Scan.of(repositories)
					)
			);
		}
		return rows;
	}

	/** The drifted fields of one PATCH. */
	private static final class Scans {

		private @Nullable Scan pullRequests;
		private @Nullable Scan repositories;

	}

}
