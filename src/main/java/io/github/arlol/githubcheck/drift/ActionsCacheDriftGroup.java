package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.actual.ActualActionsCache;
import io.github.arlol.githubcheck.client.ActionsCacheRetention;
import io.github.arlol.githubcheck.client.ActionsCacheStorage;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.drift.SettingTable.Setting;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * How long and how much a repository's Actions caches are kept, each compared
 * when the config declares it. The two have an endpoint each, so each is a fix
 * of its own, read again afterwards because the PUT answers without a body.
 */
public class ActionsCacheDriftGroup extends DriftGroup<Drifty.GroupName> {

	private static final String RETENTION_DAYS = "retention_days";
	private static final String MAX_SIZE_GB = "max_size_gb";

	private final Drifty.ActionsCache desired;
	private final @Nullable ActualActionsCache actual;
	private final GitHubClient client;
	private final RepoRef ref;

	/** @param actual null when the config declares neither field */
	public ActionsCacheDriftGroup(
			Drifty.ActionsCache desired,
			@Nullable ActualActionsCache actual,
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
		return Drifty.GroupName.ACTIONS_CACHE;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		if (actual == null) {
			return List.of();
		}
		var fixes = new ArrayList<DriftFix>();
		Long days = desired.retentionDays;
		if (days != null) {
			fixes.addAll(
					limit(
							RETENTION_DAYS,
							days,
							actual.retentionDays(),
							actual.unavailable(),
							wanted -> client.updateActionsCacheRetention(
									ref,
									new ActionsCacheRetention(wanted)
							),
							() -> ActualTypes.actionsCacheRetention(
									client.getActionsCacheRetention(ref)
							)
					)
			);
		}
		Long size = desired.maxSizeGb;
		if (size != null) {
			fixes.addAll(
					limit(
							MAX_SIZE_GB,
							size,
							actual.maxSizeGb(),
							actual.unavailable(),
							wanted -> client.updateActionsCacheStorage(
									ref,
									new ActionsCacheStorage(wanted)
							),
							() -> ActualTypes.actionsCacheStorage(
									client.getActionsCacheStorage(ref)
							)
					)
			);
		}
		return fixes;
	}

	private static List<DriftFix> limit(
			String path,
			Long wanted,
			@Nullable Long actual,
			@Nullable String unavailable,
			Consumer<Long> write,
			Supplier<Long> read
	) {
		if (unavailable != null) {
			return List.of(
					DriftFix.reported(
							new DriftItem.Unavailable(
									path,
									wanted,
									unavailable
							),
							unavailable
					)
			);
		}
		if (actual == null) {
			return List.of();
		}
		// One setting, so the request is whole before the row is written.
		Setting<Long, Long> row = Setting
				.of(path, wanted, value -> value, _ -> {
				});
		return new SettingTable<>(() -> wanted, value -> {
			write.accept(value);
			return read.get();
		}, actual, List.of(row)).detect();
	}

}
