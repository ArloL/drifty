package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.state.DriftyState;

/**
 * What {@code --fix} does with a secret the config no longer declares. It is
 * deleted only when the state file records drifty pushing it and GitHub's
 * {@code updated_at} still matches that push: the value is then one
 * {@code DRIFTY_GITHUB_SECRETS} supplied, so the config can recreate it. A
 * secret drifty never pushed, or one rewritten since, holds a value the config
 * never did and is reported instead (issue #289).
 */
final class ExtraSecret {

	private ExtraSecret() {
	}

	static DriftFix fix(
			DriftItem item,
			DriftyState.@Nullable SecretRecord record,
			String updatedAt,
			Runnable delete
	) {
		if (record == null) {
			return DriftFix.reported(
					item,
					"drifty does not delete secrets it did not create"
			);
		}
		if (!record.updatedAt().equals(updatedAt)) {
			return DriftFix.reported(
					item,
					"drifty does not delete a secret changed since it pushed it"
			);
		}
		return new DriftFix(item, () -> {
			delete.run();
			return FixResult.success();
		});
	}

}
