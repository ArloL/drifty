package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import io.github.arlol.githubcheck.CheckResult;
import io.github.arlol.githubcheck.client.FeatureUnavailableException;

/**
 * Runs the fixes a set of drift groups produced and accounts for the result per
 * drift item, for repositories and organizations alike.
 */
public final class DriftFixer {

	private static final String NOT_DELETED = "not deleted while these differ from the config: %s (see their own lines); the first --fix that finds them in line, or can write them, deletes it";

	private DriftFixer() {
	}

	/** @param holding the paths of what keeps the extra one */
	static String notDeleted(Set<String> holding) {
		return NOT_DELETED.formatted(String.join(", ", holding));
	}

	/**
	 * What a fix run achieved: the items it resolved, and the ones it did not
	 * together with why.
	 */
	public record FixOutcome(
			List<DriftItem> fixed,
			List<FixResult.Unfixed> unfixed
	) {

		public FixOutcome {
			fixed = List.copyOf(fixed);
			unfixed = List.copyOf(unfixed);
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
	 */
	public static FixOutcome applyFixes(
			Map<? extends DriftGroup<?>, List<DriftFix>> groupDrifts
	) {
		var fixed = new ArrayList<DriftItem>();
		var unfixed = new ArrayList<FixResult.Unfixed>();

		for (List<DriftFix> unit : prerequisitesFirst(groupDrifts)) {
			var holding = new LinkedHashSet<String>();
			for (DriftFix driftFix : unit) {
				if (driftFix.items().isEmpty()) {
					continue;
				}
				if (!holding.isEmpty() && driftFix.afterWrites()
						&& driftFix.actionable()) {
					unfixed.addAll(allUnfixed(driftFix, notDeleted(holding)));
					continue;
				}
				int before = unfixed.size();
				apply(driftFix, fixed, unfixed);
				if (driftFix.holdsDeletions()) {
					unfixed.subList(before, unfixed.size())
							.forEach(u -> holding.add(u.item().path()));
				}
			}
		}
		return new FixOutcome(fixed, unfixed);
	}

	/**
	 * The groups the {@code Would fix:} line names: those holding a drifted
	 * item {@code --fix} would actually write. A group whose every drifted item
	 * is only reported — an extra collaborator, an environment drifty will not
	 * delete — is left out, because naming it read as an offer to remove
	 * something {@code --fix} leaves alone (issue #156). So is a deletion that
	 * waits for something drifty can only report.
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
		return groupDrifts.entrySet()
				.stream()
				.filter(
						e -> e.getValue()
								.stream()
								.anyMatch(
										fix -> fix.actionable()
												&& !fix.items().isEmpty()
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
										true,
										deleted(item)
								)
						)
				);
		outcome.unfixed()
				.forEach(
						unfixed -> reports.add(
								new CheckResult.FixReport(
										unfixed.item().path(),
										false,
										unavailable(unfixed),
										unfixed.reason()
								)
						)
				);
		return reports;
	}

	/**
	 * Whether the check already said so, or GitHub did when it refused the
	 * write. The text is looked at here, once for every group.
	 */
	private static boolean unavailable(FixResult.Unfixed unfixed) {
		return unfixed.item() instanceof DriftItem.Unavailable
				|| FeatureUnavailableException.namesThePlan(unfixed.reason());
	}

	/** After a deletion the report is the last to know what was there. */
	private static @Nullable String deleted(DriftItem item) {
		return item instanceof DriftItem.SectionExtra extra
				&& extra.content() != null ? "deleted " + extra.content()
						: null;
	}

	/**
	 * Every fix to run, by {@link DriftGroup#fixUnit()}, with the groups that
	 * declare themselves prerequisites ahead of the rest — unarchiving, today,
	 * because GitHub rejects writes to an archived repository and every other
	 * fix would fail.
	 */
	private static Collection<List<DriftFix>> prerequisitesFirst(
			Map<? extends DriftGroup<?>, List<DriftFix>> groupDrifts
	) {
		var units = new LinkedHashMap<Enum<?>, List<DriftFix>>();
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
								.addAll(e.getValue())
				);
		// Stable, so only the deletions that wait move.
		units.values()
				.forEach(
						fixes -> fixes.sort(
								Comparator.comparing(DriftFix::afterWrites)
						)
				);
		return units.values();
	}

	/** Runs one fix and records each of its items as fixed or not. */
	private static void apply(
			DriftFix driftFix,
			List<DriftItem> fixed,
			List<FixResult.Unfixed> unfixed
	) {
		Map<DriftItem, FixResult.Unfixed> unfixedByItem;
		try {
			unfixedByItem = byItem(driftFix.fix().execute());
		} catch (RuntimeException e) {
			// The fix blew up, so nothing it covered got fixed.
			unfixed.addAll(allUnfixed(driftFix, reason(e)));
			return;
		}
		for (DriftItem item : driftFix.items()) {
			FixResult.Unfixed u = unfixedByItem.get(item);
			if (u == null) {
				fixed.add(item);
			} else {
				unfixed.add(u);
			}
		}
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
		return driftFix.items()
				.stream()
				.map(item -> new FixResult.Unfixed(item, reason))
				.toList();
	}

	private static String reason(RuntimeException e) {
		return e.getMessage() == null ? e.getClass().getSimpleName()
				: e.getMessage();
	}

}
