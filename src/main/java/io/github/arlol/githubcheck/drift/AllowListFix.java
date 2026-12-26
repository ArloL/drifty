package io.github.arlol.githubcheck.drift;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.actual.ActualSelectedActions;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.SelectedActions;
import io.github.arlol.githubcheck.drift.SettingTable.Setting;

/**
 * The allow-list behind {@code allowed_actions = "selected"}, of a repository
 * or an organization, compared field by field where the config declares one.
 * <p>
 * A repository's PUT keeps a field it does not carry; nobody has tried an
 * organization's. So it starts from what GitHub last answered. It answers
 * without a body, so the list is read again to see what was applied.
 *
 * @param read  asks GitHub for the list it has
 * @param write sends it, whole
 */
record AllowListFix(
		@Nullable Boolean githubOwnedAllowed,
		@Nullable Boolean verifiedAllowed,
		@Nullable List<String> patternsAllowed,
		Supplier<ActualSelectedActions> read,
		Consumer<SelectedActions> write
) {

	/**
	 * GitHub hands out the list only under {@code selected}, and pre-fills it
	 * when that is turned on. So a fix that has just done that reads it first.
	 *
	 * @param actual null where the policy's own fix is about to turn it on
	 */
	List<DriftFix> detect(@Nullable ActualSelectedActions actual) {
		if (actual != null) {
			return table(new AllowList(actual)).detect();
		}
		return table(new AllowList()).detect()
				.stream()
				.map(
						unread -> new DriftFix(
								unread.items(),
								() -> readAndFix(unread.items()),
								unread.actionable()
						)
				)
				.toList();
	}

	private FixResult readAndFix(List<DriftItem> items) {
		AllowList list;
		try {
			list = new AllowList(read.get());
		} catch (GitHubApiException e) {
			return new FixResult(
					FixResult.Unfixed.together(items, e.getMessage())
			);
		}
		// By path: the list just read makes them other items than the detected.
		var unfixed = new HashMap<String, FixResult.Unfixed>();
		table(list).detect()
				.stream()
				.flatMap(fix -> fix.fix().execute().unfixedItems().stream())
				.forEach(u -> unfixed.put(u.item().path(), u));
		return new FixResult(items.stream().flatMap(item -> {
			var u = unfixed.get(item.path());
			return u == null ? Stream.empty()
					: Stream.of(
							new FixResult.Unfixed(
									item,
									u.reason(),
									u.unavailable()
							)
					);
		}).toList());
	}

	private SettingTable<AllowList, AllowList> table(AllowList actual) {
		var rows = new ArrayList<Setting<AllowList, AllowList>>();
		if (githubOwnedAllowed != null) {
			rows.add(
					Setting.of(
							"selected_actions.github_owned_allowed",
							githubOwnedAllowed,
							list -> list.githubOwned,
							list -> list.githubOwned = githubOwnedAllowed
					)
			);
		}
		if (verifiedAllowed != null) {
			rows.add(
					Setting.of(
							"selected_actions.verified_allowed",
							verifiedAllowed,
							list -> list.verified,
							list -> list.verified = verifiedAllowed
					)
			);
		}
		if (patternsAllowed != null) {
			Set<String> wanted = new TreeSet<>(patternsAllowed);
			rows.add(
					Setting.of(
							"selected_actions.patterns_allowed",
							wanted,
							list -> list.patterns,
							list -> list.patterns = wanted
					)
			);
		}
		var latest = new AtomicReference<>(actual);
		return new SettingTable<>(() -> latest.get().copy(), list -> {
			write.accept(list.request());
			latest.set(new AllowList(read.get()));
			return latest.get();
		}, actual, rows);
	}

	/**
	 * The allow-list GitHub has, or the one to PUT. A field is null where
	 * GitHub reported none, and is then left out of the PUT.
	 */
	private static final class AllowList {

		private @Nullable Boolean githubOwned;
		private @Nullable Boolean verified;
		private @Nullable Set<String> patterns;

		private AllowList() {
		}

		private AllowList(ActualSelectedActions from) {
			githubOwned = from.githubOwnedAllowed();
			verified = from.verifiedAllowed();
			List<String> allowed = from.patternsAllowed();
			patterns = allowed == null ? null : new TreeSet<>(allowed);
		}

		private AllowList copy() {
			var copy = new AllowList();
			copy.githubOwned = githubOwned;
			copy.verified = verified;
			copy.patterns = patterns;
			return copy;
		}

		private SelectedActions request() {
			return new SelectedActions(
					githubOwned,
					verified,
					patterns == null ? null : List.copyOf(patterns)
			);
		}

	}

}
