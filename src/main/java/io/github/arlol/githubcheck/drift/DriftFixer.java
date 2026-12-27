package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import io.github.arlol.githubcheck.CheckResult;

/**
 * Runs the fixes a set of drift groups produced and accounts for the result per
 * drift item, for repositories and organizations alike.
 */
public final class DriftFixer {

	private static final String NOT_DELETED = "not deleted while these differ from the config: %s (see their own lines); the first --fix that finds them in line, or can write them, deletes it";

	private DriftFixer() {
	}

	private static final String NOT_CHANGED = "not changed while these cannot be read or written: %s. The config may have moved what the change takes away to there; the first --fix that can read and write them makes it";

	/**
	 * @param holding   the paths of what keeps the extra ones
	 * @param onPurpose whether drifty left all of that alone
	 */
	static List<FixResult.Unfixed> notDeleted(
			List<DriftItem> extra,
			Set<String> holding,
			boolean onPurpose
	) {
		String reason = NOT_DELETED.formatted(String.join(", ", holding));
		var outcome = onPurpose ? CheckResult.Outcome.LEFT_ALONE
				: CheckResult.Outcome.FAILED;
		return extra.stream()
				.map(item -> new FixResult.Unfixed(item, reason, outcome))
				.toList();
	}

	/**
	 * What a fix run achieved: the items it resolved, and the ones it did not
	 * together with why.
	 *
	 * @param notes what a fix adds to the report of an item it resolved, by the
	 *              item's path
	 */
	public record FixOutcome(
			List<DriftItem> fixed,
			List<FixResult.Unfixed> unfixed,
			Map<String, String> notes
	) {

		public FixOutcome {
			fixed = List.copyOf(fixed);
			unfixed = List.copyOf(unfixed);
			notes = Map.copyOf(notes);
		}

		/** The same without what no fix was tried for. */
		FixOutcome withoutUnread() {
			return new FixOutcome(
					fixed,
					unfixed.stream()
							.filter(
									it -> !(it
											.item() instanceof DriftItem.Unread)
							)
							.toList(),
					notes
			);
		}

		public List<DriftItem> unfixedItems() {
			return unfixed.stream().map(FixResult.Unfixed::item).toList();
		}

	}

	/**
	 * Runs every fix and accounts for the result per drift item.
	 * <p>
	 * Accounting is by item, not by rendered message. Messages are built for
	 * people and are not unique — before drift paths were namespaced, thirteen
	 * groups rendered the same {@code "enabled: want=true got=false"}, and
	 * subtracting them with {@code List.removeAll} deleted every equal line, so
	 * one successful fix erased twelve other settings' drift including failed
	 * ones. Working from the items themselves removes that whole class of bug
	 * rather than relying on the paths staying distinct.
	 * <p>
	 * Within a {@link DriftGroup#fixUnit()}, the deletions that wait for the
	 * writes come last, and only if nothing that holds them back is unfixed.
	 * They are left alone if drifty left all of that alone, or else failed.
	 * Before them come the changes that {@link DriftFix#mayLoosen}, and only if
	 * every other group of the unit was read and its writes so far succeeded.
	 */
	public static FixOutcome applyFixes(
			Map<? extends DriftGroup<?>, List<DriftFix>> groupDrifts
	) {
		var fixed = new ArrayList<DriftItem>();
		var unfixed = new ArrayList<FixResult.Unfixed>();
		var notes = new HashMap<String, String>();

		for (List<Step> unit : prerequisitesFirst(groupDrifts)) {
			var holding = new LinkedHashSet<String>();
			boolean onPurpose = true;
			var failed = new LinkedHashMap<String, Enum<?>>();
			for (Step step : unit) {
				DriftFix driftFix = step.fix();
				if (driftFix.items().isEmpty()) {
					continue;
				}
				if (!holding.isEmpty() && driftFix.afterWrites()
						&& driftFix.actionable()) {
					unfixed.addAll(
							notDeleted(driftFix.items(), holding, onPurpose)
					);
					continue;
				}
				int before = unfixed.size();
				Set<String> elsewhere = driftFix.mayLoosen()
						? outside(step.group(), failed)
						: Set.of();
				if (elsewhere.isEmpty()) {
					apply(driftFix, fixed, unfixed, notes);
				} else {
					unfixed.addAll(
							allUnfixed(
									driftFix,
									NOT_CHANGED.formatted(
											String.join(", ", elsewhere)
									)
							)
					);
				}
				for (var u : unfixed.subList(before, unfixed.size())) {
					if (driftFix.holdsDeletions()) {
						holding.add(label(u.item()));
						onPurpose &= u.isLeftAlone();
					}
					if (driftFix.actionable()
							|| u.item() instanceof DriftItem.Unread) {
						failed.put(label(u.item()), step.group());
					}
				}
			}
		}
		return new FixOutcome(fixed, unfixed, notes);
	}

	/** One fix and the group it comes from. */
	private record Step(
			Enum<?> group,
			DriftFix fix
	) {
	}

	/** What of {@code failed} belongs to another group. */
	private static Set<String> outside(
			Enum<?> group,
			Map<String, Enum<?>> failed
	) {
		return failed.entrySet()
				.stream()
				.filter(e -> e.getValue() != group)
				.map(Map.Entry::getKey)
				.collect(Collectors.toCollection(LinkedHashSet::new));
	}

	private static String label(DriftItem item) {
		return item instanceof DriftItem.Unread
				? item.path() + " (could not be read)"
				: item.path();
	}

	/**
	 * The groups the {@code Would fix:} line names: those holding a drifted
	 * item {@code --fix} would actually write. A group whose every drifted item
	 * is only reported — an extra collaborator, an environment drifty will not
	 * delete — is left out, because naming it read as an offer to remove
	 * something {@code --fix} leaves alone (issue #156). So is a deletion that
	 * waits for something drifty can only report, and a change that waits for a
	 * group drifty could not read.
	 */
	public static List<String> fixPreview(
			Map<? extends DriftGroup<?>, List<DriftFix>> groupDrifts
	) {
		var held = groupDrifts.entrySet()
				.stream()
				.filter(
						e -> e.getValue()
								.stream()
								.anyMatch(
										fix -> fix.holdsDeletions()
												&& !fix.actionable()
												&& !fix.items().isEmpty()
								)
				)
				.map(e -> e.getKey().fixUnit())
				.collect(Collectors.toSet());
		var unread = groupDrifts.entrySet()
				.stream()
				.filter(
						e -> e.getValue()
								.stream()
								.flatMap(fix -> fix.items().stream())
								.anyMatch(DriftItem.Unread.class::isInstance)
				)
				.map(e -> e.getKey().fixUnit())
				.collect(Collectors.toSet());
		return groupDrifts.entrySet()
				.stream()
				.filter(
						e -> e.getValue()
								.stream()
								.anyMatch(
										fix -> fix.actionable()
												&& !fix.items().isEmpty()
												&& !(fix.mayLoosen()
														&& unread.contains(
																e.getKey()
																		.fixUnit()
														))
												&& !(fix.afterWrites()
														&& held.contains(
																e.getKey()
																		.fixUnit()
														))
								)
				)
				.map(e -> e.getKey().name().toString())
				.toList();
	}

	public static List<String> render(List<DriftItem> items) {
		return items.stream().map(DriftItem::message).toList();
	}

	/**
	 * One line per drift item, in the order the fixes ran.
	 */
	public static List<CheckResult.FixReport> fixReports(FixOutcome outcome) {
		var reports = new ArrayList<CheckResult.FixReport>();
		outcome.fixed()
				.forEach(
						item -> reports.add(
								new CheckResult.FixReport(
										item.path(),
										CheckResult.Outcome.FIXED,
										fixedReason(
												item,
												outcome.notes().get(item.path())
										)
								)
						)
				);
		outcome.unfixed()
				.forEach(
						unfixed -> reports.add(
								new CheckResult.FixReport(
										unfixed.item().path(),
										unfixed.outcome(),
										unfixed.reason()
								)
						)
				);
		return reports;
	}

	private static @Nullable String fixedReason(
			DriftItem item,
			@Nullable String note
	) {
		String lost = item.takenAway();
		if (lost == null || note == null) {
			return lost == null ? note : lost;
		}
		return lost + "; " + note;
	}

	/**
	 * Every fix to run, by {@link DriftGroup#fixUnit()}, with the groups that
	 * declare themselves prerequisites ahead of the rest — unarchiving, today,
	 * because GitHub rejects writes to an archived repository and every other
	 * fix would fail.
	 */
	private static Collection<List<Step>> prerequisitesFirst(
			Map<? extends DriftGroup<?>, List<DriftFix>> groupDrifts
	) {
		var units = new LinkedHashMap<Enum<?>, List<Step>>();
		groupDrifts.entrySet()
				.stream()
				.sorted(
						Comparator.comparing(
								e -> !e.getKey().runsBeforeOtherFixes()
						)
				)
				.forEach(
						e -> units
								.computeIfAbsent(
										e.getKey().fixUnit(),
										_ -> new ArrayList<>()
								)
								.addAll(
										e.getValue()
												.stream()
												.map(
														fix -> new Step(
																e.getKey()
																		.name(),
																fix
														)
												)
												.toList()
								)
				);
		// Stable, so only the changes and the deletions that wait move.
		units.values()
				.forEach(
						steps -> steps.sort(
								Comparator
										.comparing(
												(Step step) -> step.fix()
														.afterWrites()
										)
										.thenComparing(
												step -> step.fix().mayLoosen()
										)
						)
				);
		return units.values();
	}

	/** Runs one fix and records each of its items as fixed or not. */
	private static void apply(
			DriftFix driftFix,
			List<DriftItem> fixed,
			List<FixResult.Unfixed> unfixed,
			Map<String, String> notes
	) {
		FixResult result;
		try {
			result = driftFix.fix().execute();
		} catch (RuntimeException e) {
			// The fix blew up, so nothing it covered got fixed.
			unfixed.addAll(allUnfixed(driftFix, reason(e)));
			return;
		}
		Map<DriftItem, FixResult.Unfixed> unfixedByItem = byItem(result);
		String unmatched = unmatched(driftFix, result);
		for (DriftItem item : driftFix.items()) {
			FixResult.Unfixed u = unfixedByItem.get(item);
			if (u == null && unmatched != null) {
				unfixed.add(
						new FixResult.Unfixed(
								item,
								unmatched,
								CheckResult.Outcome.FAILED
						)
				);
			} else if (u == null) {
				fixed.add(item);
				if (result.note() != null) {
					notes.put(item.path(), result.note());
				}
			} else {
				unfixed.add(u);
			}
		}
	}

	/**
	 * Why no other item of the fix may be called fixed, or null: it returned an
	 * unfixed item it was not given, and nobody can tell which one that is.
	 */
	private static @Nullable String unmatched(
			DriftFix driftFix,
			FixResult result
	) {
		return result.unfixedItems()
				.stream()
				.filter(u -> !driftFix.items().contains(u.item()))
				.findFirst()
				.map(
						u -> "may not be fixed, since the fix failed for "
								+ u.item().path() + ": " + u.reason()
				)
				.orElse(null);
	}

	private static Map<DriftItem, FixResult.Unfixed> byItem(FixResult result) {
		return result.unfixedItems()
				.stream()
				.collect(
						Collectors.toMap(
								FixResult.Unfixed::item,
								u -> u,
								(a, _) -> a
						)
				);
	}

	private static List<FixResult.Unfixed> allUnfixed(
			DriftFix driftFix,
			String reason
	) {
		return FixResult.Unfixed.together(driftFix.items(), reason);
	}

	private static String reason(RuntimeException e) {
		return e.getMessage() == null ? e.getClass().getSimpleName()
				: e.getMessage();
	}

}
