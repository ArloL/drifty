package io.github.arlol.githubcheck.drift;

import java.util.List;
import java.util.Map;

/**
 * A group GitHub's answer for which drifty cannot read, standing in for the one
 * that would compare it. What is there is unknown, so nothing is compared or
 * written, and what counts as one unit with it is not deleted either.
 */
final class UnreadDriftGroup<N extends Enum<N>> extends DriftGroup<N> {

	private final DriftGroup<N> group;
	private final String reason;

	private UnreadDriftGroup(DriftGroup<N> group, String reason) {
		this.group = group;
		this.reason = reason;
	}

	/** @param unread the reasons, by the group's name */
	static <N extends Enum<N>> List<DriftGroup<N>> standIns(
			List<DriftGroup<N>> groups,
			Map<String, String> unread
	) {
		return groups.stream().map(group -> {
			String reason = unread.get(group.name().toString());
			return reason == null ? group
					: new UnreadDriftGroup<>(group, reason);
		}).toList();
	}

	@Override
	public N name() {
		return group.name();
	}

	@Override
	protected N fixUnit() {
		return group.fixUnit();
	}

	@Override
	protected List<DriftFix> detectDrift() {
		return List.of(
				DriftFix.reported(new DriftItem.Unread("", reason), reason)
						.holdingDeletions()
		);
	}

}
