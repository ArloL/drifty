package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import io.github.arlol.githubcheck.Names;

public abstract class DriftGroup<N extends Enum<N>> {

	public abstract N name();

	/**
	 * Whether this group's fix has to run before every other group's.
	 * <p>
	 * Only unarchiving needs this: GitHub rejects writes to an archived
	 * repository, so every other fix would fail. Saying it here keeps the
	 * requirement next to the group that has it, instead of leaving it to hold
	 * by accident across three methods — a list built in the right order, an
	 * insertion-ordered map, and a sequential loop — any of which could be
	 * changed without knowing the other two depended on it.
	 */
	public boolean runsBeforeOtherFixes() {
		return false;
	}

	/**
	 * What this group's {@link #deletingLast} counts as one: groups that return
	 * the same name do all their writes before any of their deletions, and one
	 * failed write holds back the deletions of all of them. A change that
	 * {@link DriftFix#mayLoosen} waits for the other groups' new ones and is
	 * held back by a failure of theirs. For groups that can replace each other.
	 */
	protected N fixUnit() {
		return name();
	}

	/**
	 * Detects drift for this group. Paths are relative to the group: return
	 * {@code "enabled"}, not {@code "vulnerability_alerts.enabled"}, and the
	 * empty string for a group that has a single unnamed setting. Namespacing
	 * happens once, in {@link #detect()}.
	 */
	protected abstract List<DriftFix> detectDrift();

	/** Those GitHub has. One it lacks is drift. */
	protected List<UnknownSecret> unknownSecrets() {
		return List.of();
	}

	/**
	 * Detects drift and namespaces every item under {@link #name()}.
	 * <p>
	 * A path is the identity of a drifted setting: it is what the report shows
	 * and what fix accounting matches on. Namespacing here — rather than in
	 * each of the two dozen groups — is what guarantees that two groups can
	 * never claim the same path, which they previously did: thirteen groups
	 * each emitted the bare path {@code "enabled"}.
	 */
	public final List<DriftFix> detect() {
		return detectDrift().stream()
				.map(
						fix -> new DriftFix(
								namespaceAll(fix.items()),
								namespaced(fix.fix()),
								fix.actionable(),
								fix.afterWrites(),
								fix.holdsDeletions(),
								fix.mayLoosen()
						)
				)
				.toList();
	}

	/**
	 * Namespaces the items a fix reports back as unfixed. A group builds those
	 * from the same relative paths it uses in {@link #detectDrift()}, so
	 * without this they would not match the items the fix was attached to, and
	 * an unfixed item would be mistaken for a fixed one.
	 */
	private DriftFix.FixAction namespaced(DriftFix.FixAction action) {
		return () -> {
			FixResult result = action.execute();
			return new FixResult(
					result.unfixedItems()
							.stream()
							.map(
									unfixed -> new FixResult.Unfixed(
											namespaced(unfixed.item()),
											unfixed.reason(),
											unfixed.outcome()
									)
							)
							.toList(),
					result.note()
			);
		};
	}

	private List<DriftItem> namespaceAll(List<DriftItem> items) {
		return items.stream().map(this::namespaced).toList();
	}

	private DriftItem namespaced(DriftItem item) {
		return item.withPath(namespaced(item.path()));
	}

	/** The path as the report shows it, for a reason that names one. */
	final String namespaced(String path) {
		return path == null || path.isEmpty() ? name().toString()
				: name() + "." + path;
	}

	/**
	 * The writes, then the deletions, which {@link DriftFixer} runs only if
	 * every write of the {@link #fixUnit()} went through. What the config does
	 * not name may be all that protects the repository when its replacement was
	 * refused. What drifty only reports holds nothing up, unless it is marked
	 * with {@link DriftFix#holdingDeletions}.
	 */
	protected static List<DriftFix> deletingLast(
			List<DriftFix> writes,
			List<DriftFix> deletions
	) {
		return Stream
				.concat(
						writes.stream(),
						deletions.stream().map(DriftFix::waitingForWrites)
				)
				.toList();
	}

	protected static List<DriftItem> compare(
			String path,
			@Nullable Object wanted,
			@Nullable Object got
	) {
		return ocompare(path, wanted, got).map(List::of).orElse(List.of());
	}

	protected static Optional<DriftItem> ocompare(
			String path,
			@Nullable Object wanted,
			@Nullable Object got
	) {
		if (!Objects.equals(wanted, got)) {
			return Optional.of(new DriftItem.FieldMismatch(path, wanted, got));
		}
		return Optional.empty();
	}

	protected static <T> List<DriftItem> compare(
			String path,
			Collection<T> wanted,
			Collection<T> got
	) {
		return ocompare(path, wanted, got).map(List::of).orElse(List.of());
	}

	protected static <T> Optional<DriftItem> ocompare(
			String path,
			Collection<T> wanted,
			Collection<T> got
	) {
		Set<T> missing = new HashSet<>(wanted);
		missing.removeAll(got);
		Set<T> extra = new HashSet<>(got);
		extra.removeAll(wanted);
		if (!missing.isEmpty() || !extra.isEmpty()) {
			return Optional.of(new DriftItem.SetDrift(path, missing, extra));
		}
		return Optional.empty();
	}

	/** For names GitHub finds in any case, see {@link Names}. */
	protected static List<DriftItem> compareNames(
			String path,
			Collection<String> wanted,
			Collection<String> got
	) {
		Set<String> missing = Names.without(wanted, got);
		Set<String> extra = Names.without(got, wanted);
		return missing.isEmpty() && extra.isEmpty() ? List.of()
				: List.of(new DriftItem.SetDrift(path, missing, extra));
	}

	@SafeVarargs
	protected static <T> List<T> combine(Collection<T>... lists) {
		return Stream.of(lists).flatMap(Collection::stream).toList();
	}

}
