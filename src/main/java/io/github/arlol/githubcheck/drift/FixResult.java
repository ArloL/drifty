package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * What a {@link DriftFix.FixAction} achieved. Items it could not resolve come
 * back paired with the reason, so the report can say why a setting is still
 * drifted instead of silently leaving it in the diff.
 */
public record FixResult(
		List<Unfixed> unfixedItems,
		@Nullable String note
) {

	/**
	 * A drift item the fix did not resolve, and why.
	 *
	 * @param item   the item, carrying the same path it was detected under
	 * @param reason human-readable explanation, shown in the report
	 */
	public record Unfixed(
			DriftItem item,
			@Nullable String reason
	) {
	}

	public FixResult(List<Unfixed> unfixedItems) {
		this(unfixedItems, null);
	}

	/** @param note what else the FIXED line of each item has to say, or null */
	public static FixResult success(@Nullable String note) {
		return new FixResult(List.of(), note);
	}

	public static FixResult success() {
		return new FixResult(List.of());
	}

	public static FixResult unfixed(DriftItem item, @Nullable String reason) {
		return new FixResult(List.of(new Unfixed(item, reason)));
	}

	public FixResult {
		unfixedItems = List.copyOf(unfixedItems);
	}

}
