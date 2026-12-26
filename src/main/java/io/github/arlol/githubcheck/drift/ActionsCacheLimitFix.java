package io.github.arlol.githubcheck.drift;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

import io.github.arlol.githubcheck.drift.SettingTable.Setting;

/**
 * One declared limit on the Actions caches of a repository or an organization.
 * Each has an endpoint of its own, read again after the PUT because that
 * answers without a body.
 */
record ActionsCacheLimitFix(
		String path,
		Long wanted,
		Consumer<Long> write,
		Supplier<Long> read
) {

	List<DriftFix> detect(Long actual) {
		// One setting, so the request is whole before the row is written.
		Setting<Long, Long> row = Setting
				.of(path, wanted, value -> value, _ -> {
				});
		return new SettingTable<>(() -> wanted, value -> {
			write.accept(value);
			return read.get();
		}, actual, List.of(row)).detect();
	}

	List<DriftFix> unavailable(String reason) {
		return List.of(
				DriftFix.reported(
						new DriftItem.Unavailable(path, wanted, reason),
						reason
				)
		);
	}

}
