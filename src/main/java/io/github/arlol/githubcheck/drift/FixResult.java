package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.List;

import io.github.arlol.githubcheck.client.FeatureUnavailableException;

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
	 * @param item        the item, carrying the same path it was detected under
	 * @param reason      human-readable explanation, shown in the report
	 * @param unavailable whether GitHub does not offer the item here
	 */
	public record Unfixed(
			DriftItem item,
			@Nullable String reason,
			boolean unavailable
	) {

		/** For a reason that is about this item alone. */
		public Unfixed(DriftItem item, @Nullable String reason) {
			this(
					item,
					reason,
					item instanceof DriftItem.Unavailable
							|| FeatureUnavailableException.namesThePlan(reason)
							|| FeatureUnavailableException
									.namesTheOrganization(reason)
			);
		}

		/**
		 * For one reason over everything a request carried. If GitHub refuses
		 * several items over the plan, any of them may be the one it means, so
		 * none is called unavailable.
		 */
		static List<Unfixed> together(
				List<DriftItem> items,
				@Nullable String reason
		) {
			if (items.size() == 1) {
				return List.of(new Unfixed(items.getFirst(), reason));
			}
			return items.stream()
					.map(
							item -> new Unfixed(
									item,
									reason,
									item instanceof DriftItem.Unavailable
							)
					)
					.toList();
		}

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

	/**
	 * For a failure after a request that has changed something, or may have.
	 * Never unavailable, even if GitHub's text names the plan: the summary of
	 * failed fixes has to list it.
	 */
	static FixResult failed(List<DriftItem> items, @Nullable String reason) {
		return new FixResult(
				items.stream()
						.map(item -> new Unfixed(item, reason, false))
						.toList()
		);
	}

	static FixResult failed(DriftItem item, @Nullable String reason) {
		return failed(List.of(item), reason);
	}

	public FixResult {
		unfixedItems = List.copyOf(unfixedItems);
	}

}
