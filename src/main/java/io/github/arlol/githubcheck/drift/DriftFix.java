package io.github.arlol.githubcheck.drift;

import java.util.List;

/**
 * A drifted item and the write that would resolve it.
 *
 * @param items          what drifted; empty means the group looked and found
 *                       nothing
 * @param fix            the write {@code --fix} runs
 * @param actionable     whether that write can change anything. False for an
 *                       item drifty only reports — an extra secret it will not
 *                       delete, a collaborator it will not remove — whose fix
 *                       returns the same reason whatever the state on GitHub.
 *                       The {@code Would fix:} preview skips a group with no
 *                       actionable fix, so check mode does not offer a run that
 *                       would do nothing.
 * @param afterWrites    whether this deletion waits for the other writes of its
 *                       {@link DriftGroup#fixUnit()}
 * @param holdsDeletions whether those deletions stay undone unless this goes
 *                       through: every write, and what
 *                       {@link #holdingDeletions} marks
 * @param mayLoosen      whether this changes a protection that is there, which
 *                       waits while another group of the unit is unread or one
 *                       of its writes failed
 */
public record DriftFix(
		List<DriftItem> items,
		FixAction fix,
		boolean actionable,
		boolean afterWrites,
		boolean holdsDeletions,
		boolean mayLoosen
) {

	@FunctionalInterface
	public interface FixAction {

		FixResult execute();

	}

	public DriftFix {
		items = List.copyOf(items);
	}

	public DriftFix(List<DriftItem> items, FixAction fix) {
		this(items, fix, true);
	}

	public DriftFix(List<DriftItem> items, FixAction fix, boolean actionable) {
		this(items, fix, actionable, false, actionable, false);
	}

	public DriftFix(DriftItem item, FixAction fix) {
		this(List.of(item), fix, true);
	}

	DriftFix waitingForWrites() {
		return new DriftFix(items, fix, actionable, true, false, false);
	}

	/**
	 * For a declared protection drifty may only be able to report: until it is
	 * there, an extra one may be all there is.
	 */
	DriftFix holdingDeletions() {
		return new DriftFix(
				items,
				fix,
				actionable,
				afterWrites,
				true,
				mayLoosen
		);
	}

	/**
	 * For a change of a protection that is there. What the change takes from
	 * it, the config may have moved to the other group.
	 */
	DriftFix changingProtection() {
		return new DriftFix(
				items,
				fix,
				actionable,
				afterWrites,
				holdsDeletions,
				actionable
		);
	}

	/** An item drifty reports and never writes, carrying the reason. */
	public static DriftFix reported(DriftItem item, String reason) {
		return reported(List.of(item), reason);
	}

	/** The same, for a group that reports its items as one fix. */
	public static DriftFix reported(List<DriftItem> items, String reason) {
		List<DriftItem> copy = List.copyOf(items);
		return new DriftFix(
				copy,
				() -> new FixResult(
						copy.stream()
								.map(
										item -> new FixResult.Unfixed(
												item,
												reason
										)
								)
								.toList()
				),
				false
		);
	}

}
