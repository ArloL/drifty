package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.actual.ActualAutolink;
import io.github.arlol.githubcheck.client.AutolinkRequest;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * A repository's autolinks, compared only when the config declares them. Those
 * the config does not name are deleted by {@code --fix}: an autolink is nothing
 * but its config, so the deletion discards nothing a config could not recreate.
 * The report says what it was, for one made by hand is written down nowhere
 * else.
 * <p>
 * GitHub cannot update an autolink and allows no two prefixes that overlap, so
 * a replacement cannot be created before the old one is gone. For the same
 * reason the extra ones are deleted first: one of them may be in the way of a
 * new prefix.
 * <p>
 * An autolink from before GitHub refused its prefix is reported and stays, be
 * it extra or different: once deleted, nothing brings it back.
 */
public class AutolinksDriftGroup extends DriftGroup<Drifty.GroupName> {

	private final @Nullable Map<String, Drifty.Autolink> desired;
	private final @Nullable List<ActualAutolink> actual;
	private final GitHubClient client;
	private final RepoRef ref;

	/**
	 * @param desired by prefix, {@code null} when undeclared
	 * @param actual  {@code null} when not read, which is when undeclared
	 */
	public AutolinksDriftGroup(
			@Nullable Map<String, Drifty.Autolink> desired,
			@Nullable List<ActualAutolink> actual,
			GitHubClient client,
			RepoRef ref
	) {
		// Sorted, because Pkl's mapper hands out a HashMap.
		this.desired = desired == null ? null : new TreeMap<>(desired);
		this.actual = actual == null ? null : List.copyOf(actual);
		this.client = client;
		this.ref = ref;
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.AUTOLINKS;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		if (desired == null || actual == null) {
			return List.of();
		}
		var fixes = new ArrayList<DriftFix>();
		var byPrefix = new LinkedHashMap<String, ActualAutolink>();
		for (ActualAutolink autolink : actual) {
			if (desired.containsKey(autolink.keyPrefix())) {
				byPrefix.put(autolink.keyPrefix(), autolink);
			} else {
				var item = new DriftItem.SectionExtra(
						autolink.keyPrefix(),
						describe(autolink)
				);
				fixes.add(
						unlessLost(
								autolink,
								actual,
								new DriftFix(item, () -> delete(autolink, item))
						)
				);
			}
		}
		desired.forEach((prefix, wanted) -> {
			ActualAutolink current = byPrefix.get(prefix);
			var request = new AutolinkRequest(
					prefix,
					wanted.urlTemplate,
					wanted.alphanumeric
			);
			if (current == null) {
				List<DriftItem> items = List
						.of(new DriftItem.SectionMissing(prefix));
				fixes.add(new DriftFix(items, () -> create(request, items)));
			} else {
				List<DriftItem> items = compare(wanted, current);
				fixes.add(
						unlessLost(
								current,
								actual,
								new DriftFix(
										items,
										() -> replace(current, request, items)
								)
						)
				);
			}
		});
		return fixes;
	}

	/** The fix deletes the autolink, which has to be one GitHub would take. */
	private static DriftFix unlessLost(
			ActualAutolink autolink,
			List<ActualAutolink> all,
			DriftFix fix
	) {
		String reason = ActualTypes.unrepeatable(autolink, all);
		return reason == null ? fix
				: DriftFix.reported(
						fix.items(),
						reason + ", so drifty could not bring this autolink back"
				);
	}

	private static List<DriftItem> compare(
			Drifty.Autolink wanted,
			ActualAutolink current
	) {
		return combine(
				compare(
						current.keyPrefix() + ".url_template",
						wanted.urlTemplate,
						current.urlTemplate()
				),
				compare(
						current.keyPrefix() + ".alphanumeric",
						wanted.alphanumeric,
						current.alphanumeric()
				)
		);
	}

	private FixResult delete(ActualAutolink extra, DriftItem item) {
		try {
			client.deleteAutolink(ref, extra.id());
			return FixResult.success();
		} catch (GitHubApiException e) {
			return FixResult.unfixed(
					item,
					e.getMessage() + "; it was " + describe(extra)
			);
		}
	}

	private FixResult create(AutolinkRequest wanted, List<DriftItem> items) {
		ActualAutolink created = ActualTypes
				.autolink(client.createAutolink(ref, wanted));
		return isWanted(created, wanted) ? FixResult.success()
				: failed(
						items,
						"GitHub accepted the change but did not apply it: it still reports "
								+ describe(created)
				);
	}

	private FixResult replace(
			ActualAutolink current,
			AutolinkRequest wanted,
			List<DriftItem> items
	) {
		try {
			client.deleteAutolink(ref, current.id());
		} catch (GitHubApiException failure) {
			// A delete whose answer got lost may have worked. Only then is
			// there room for the new one.
			String failed = failure.getMessage() + "; it was "
					+ describe(current) + "; ";
			FixResult left = whatIsLeft(wanted, items, failed);
			if (left != null) {
				return left;
			}
		}
		try {
			return create(wanted, items);
		} catch (GitHubApiException refusal) {
			return putBack(current, wanted, items, refusal.getMessage());
		}
	}

	/** The old autolink is deleted and the create has failed. */
	private FixResult putBack(
			ActualAutolink old,
			AutolinkRequest wanted,
			List<DriftItem> items,
			@Nullable String refusal
	) {
		try {
			ActualAutolink back = ActualTypes.autolink(
					client.createAutolink(
							ref,
							new AutolinkRequest(
									old.keyPrefix(),
									old.urlTemplate(),
									old.alphanumeric()
							)
					)
			);
			return failed(
					items,
					refusal + "; the old autolink is back: " + describe(back)
			);
		} catch (GitHubApiException e) {
			String lost = refusal
					+ "; the old autolink is deleted and could not be put back ("
					+ e.getMessage() + "), it was " + describe(old) + "; ";
			// A create whose answer got lost may have worked, and then it is
			// what kept the old autolink out.
			FixResult left = whatIsLeft(wanted, items, lost);
			return left != null ? left
					: failed(
							items,
							lost + "GitHub now has no autolink for "
									+ wanted.keyPrefix()
					);
		}
	}

	/**
	 * Asks GitHub what a failed request has left of the prefix.
	 *
	 * @param before what happened so far, which starts the reason
	 * @return {@code null} when GitHub has no autolink for it
	 */
	private @Nullable FixResult whatIsLeft(
			AutolinkRequest wanted,
			List<DriftItem> items,
			String before
	) {
		List<ActualAutolink> left;
		try {
			left = client.getAutolinks(ref)
					.stream()
					.map(ActualTypes::autolink)
					.filter(a -> a.keyPrefix().equals(wanted.keyPrefix()))
					.toList();
		} catch (GitHubApiException e) {
			return failed(
					items,
					before + "what GitHub has now could not be read ("
							+ e.getMessage() + ")"
			);
		}
		if (left.isEmpty()) {
			return null;
		}
		return isWanted(left.getFirst(), wanted) ? FixResult.success()
				: failed(
						items,
						before + "GitHub now has " + describe(left.getFirst())
				);
	}

	private static boolean isWanted(
			ActualAutolink autolink,
			AutolinkRequest wanted
	) {
		return autolink.keyPrefix().equals(wanted.keyPrefix())
				&& autolink.urlTemplate().equals(wanted.urlTemplate())
				&& autolink.alphanumeric() == wanted.isAlphanumeric();
	}

	private static String describe(ActualAutolink autolink) {
		return autolink.urlTemplate() + ", "
				+ (autolink.alphanumeric() ? "alphanumeric" : "numeric");
	}

	/**
	 * Never unavailable, even if GitHub's text names the plan: by then a
	 * request has gone through or may have, and one text covers all items.
	 */
	private static FixResult failed(List<DriftItem> items, String reason) {
		return new FixResult(
				items.stream()
						.map(item -> new FixResult.Unfixed(item, reason, false))
						.toList()
		);
	}

}
