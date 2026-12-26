package io.github.arlol.githubcheck.drift;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

import io.github.arlol.githubcheck.ConfigSpelling;
import io.github.arlol.githubcheck.PklTypes;
import io.github.arlol.githubcheck.client.ForkPullRequestApproval;
import io.github.arlol.githubcheck.drift.SettingTable.Setting;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * The declared approval of a repository or an organization. The PUT answers
 * without a body, so it is read again to see what was applied.
 */
record ForkPullRequestApprovalFix(
		Drifty.ForkPullRequestApproval desired,
		Supplier<ForkPullRequestApproval.Policy> read,
		Consumer<ForkPullRequestApproval> write
) {

	List<DriftFix> detect(ForkPullRequestApproval.Policy actual) {
		var request = new ForkPullRequestApproval(
				PklTypes.forkPullRequestApproval(desired)
		);
		// One setting, so the request is whole before the row is written.
		Setting<ForkPullRequestApproval, ForkPullRequestApproval.Policy> row = Setting
				.of("", desired.toString(), ConfigSpelling::of, _ -> {
				});
		return new SettingTable<>(() -> request, body -> {
			write.accept(body);
			return read.get();
		}, actual, List.of(row)).detect();
	}

	List<DriftFix> unavailable(String reason) {
		return List.of(
				DriftFix.reported(
						new DriftItem.Unavailable(
								"",
								desired.toString(),
								reason
						),
						reason
				)
		);
	}

}
