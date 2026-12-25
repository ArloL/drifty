package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.actual.ActualDeployKey;
import io.github.arlol.githubcheck.actual.SshPublicKey;
import io.github.arlol.githubcheck.client.DeployKeyRequest;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * A repository's deploy keys, compared only when the config declares them. One
 * the config does not name is reported and never deleted: it is a grant of
 * access, and deleting it would lock out whatever deploys with it.
 * <p>
 * GitHub cannot update a key and refuses the same one twice, so one whose
 * access differs is deleted and created again. That is not done for a title
 * alone: a label is not worth the moment without access, or the risk that
 * GitHub refuses the key and its old self too.
 */
public class DeployKeysDriftGroup extends DriftGroup<Drifty.GroupName> {

	private final @Nullable Map<SshPublicKey, Drifty.DeployKey> desired;
	private final List<ActualDeployKey> actual;
	private final GitHubClient client;
	private final RepoRef ref;

	/**
	 * @param desired {@code null} when undeclared
	 * @param actual  {@code null} when not read, which is when undeclared
	 */
	public DeployKeysDriftGroup(
			@Nullable List<Drifty.DeployKey> desired,
			@Nullable List<ActualDeployKey> actual,
			GitHubClient client,
			RepoRef ref
	) {
		this.desired = desired == null || actual == null ? null
				: byKey(desired);
		this.actual = actual == null ? List.of() : List.copyOf(actual);
		this.client = client;
		this.ref = ref;
	}

	private static Map<SshPublicKey, Drifty.DeployKey> byKey(
			List<Drifty.DeployKey> desired
	) {
		var byKey = new LinkedHashMap<SshPublicKey, Drifty.DeployKey>();
		desired.forEach(
				wanted -> byKey.put(SshPublicKey.parse(wanted.key), wanted)
		);
		return byKey;
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.DEPLOY_KEYS;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		if (desired == null) {
			return List.of();
		}
		Set<String> ambiguous = ambiguousTitles(desired);
		var fixes = new ArrayList<DriftFix>();
		var byKey = new LinkedHashMap<SshPublicKey, ActualDeployKey>();
		for (ActualDeployKey key : actual) {
			byKey.put(key.key(), key);
			if (!desired.containsKey(key.key())) {
				fixes.add(
						DriftFix.reported(
								new DriftItem.SectionExtra(
										path(key.title(), key.key(), ambiguous),
										describe(key)
								),
								"drifty does not delete a deploy key, which would lock out whatever uses it; "
										+ describe(key)
						)
				);
			}
		}
		desired.forEach((key, declared) -> {
			String path = path(declared.title, key, ambiguous);
			var wanted = new DeployKeyRequest(
					declared.title,
					key.toString(),
					declared.readOnly
			);
			ActualDeployKey current = byKey.get(key);
			fixes.add(
					current == null ? missing(path, wanted)
							: compare(path, wanted, current)
			);
		});
		return fixes;
	}

	/**
	 * GitHub lets two keys share a title, and two items with one path would
	 * pass for one. The fingerprint tells them apart, as on GitHub's settings
	 * page.
	 */
	private static String path(
			String title,
			SshPublicKey key,
			Set<String> ambiguous
	) {
		return title.isBlank() || ambiguous.contains(title)
				? (title + " " + key.fingerprint()).strip()
				: title;
	}

	private Set<String> ambiguousTitles(
			Map<SshPublicKey, Drifty.DeployKey> declared
	) {
		var titles = new HashMap<SshPublicKey, String>();
		actual.forEach(key -> titles.put(key.key(), key.title()));
		declared.forEach((key, wanted) -> titles.put(key, wanted.title));

		var seen = new HashSet<String>();
		var ambiguous = new HashSet<String>();
		titles.values().forEach(title -> {
			if (!seen.add(title)) {
				ambiguous.add(title);
			}
		});
		return ambiguous;
	}

	private DriftFix missing(String path, DeployKeyRequest wanted) {
		List<DriftItem> items = List.of(new DriftItem.SectionMissing(path));
		return new DriftFix(items, () -> createMissing(wanted, items));
	}

	private DriftFix compare(
			String path,
			DeployKeyRequest wanted,
			ActualDeployKey current
	) {
		List<DriftItem> access = compare(
				path + ".read_only",
				wanted.readOnly(),
				current.readOnly()
		);
		List<DriftItem> items = combine(
				access,
				compare(path + ".title", wanted.title(), current.title())
		);
		if (current.switchedOff()) {
			// GitHub would let go of the key and refuse it afterwards.
			return DriftFix.reported(
					combine(
							List.of(
									new DriftItem.Unavailable(
											path,
											access(wanted.readOnly()),
											ActualDeployKey.SWITCHED_OFF
									)
							),
							items
					),
					ActualDeployKey.SWITCHED_OFF
			);
		}
		if (access.isEmpty()) {
			return DriftFix.reported(
					items,
					"GitHub cannot rename a deploy key, and drifty does not delete one for its title: declare GitHub's title, or replace the key by hand"
			);
		}
		return new DriftFix(items, () -> replace(current, wanted, items));
	}

	private FixResult createMissing(
			DeployKeyRequest wanted,
			List<DriftItem> items
	) {
		ActualDeployKey created = create(wanted);
		if (!wanted.readOnly() || created.readOnly()) {
			return confirm(created, wanted, items);
		}
		String wider = "GitHub created a key that can write instead of a read-only one; ";
		try {
			client.deleteDeployKey(ref, created.id());
			return unfixed(items, wider + "drifty has deleted it again");
		} catch (GitHubApiException e) {
			return unfixed(
					items,
					wider + "delete it by hand, because drifty could not ("
							+ e.getMessage() + "): " + describe(created)
			);
		}
	}

	private FixResult replace(
			ActualDeployKey current,
			DeployKeyRequest wanted,
			List<DriftItem> items
	) {
		try {
			client.deleteDeployKey(ref, current.id());
		} catch (GitHubApiException failure) {
			// A delete whose answer got lost may have worked. Only then does
			// GitHub take the key again.
			FixResult left = whatIsLeft(
					wanted,
					items,
					failure.getMessage() + "; "
			);
			if (left != null) {
				return left;
			}
		}
		try {
			return confirm(create(wanted), wanted, items);
		} catch (GitHubApiException refusal) {
			return putBack(current, wanted, items, refusal.getMessage());
		}
	}

	/** The old key is deleted and the create has failed. */
	private FixResult putBack(
			ActualDeployKey old,
			DeployKeyRequest wanted,
			List<DriftItem> items,
			@Nullable String refusal
	) {
		try {
			ActualDeployKey back = create(
					new DeployKeyRequest(
							old.title(),
							old.key().toString(),
							old.readOnly()
					)
			);
			return unfixed(
					items,
					refusal + "; the old key is back: " + describe(back)
			);
		} catch (GitHubApiException e) {
			String lost = refusal
					+ "; the old key is deleted and could not be put back ("
					+ e.getMessage() + "); ";
			// A create whose answer got lost may have worked, and then it is
			// what kept the old key out.
			FixResult left = whatIsLeft(wanted, items, lost);
			return left != null ? left
					: unfixed(
							items,
							lost + "the repository no longer has this key, which was: "
									+ describe(old)
					);
		}
	}

	/**
	 * Asks GitHub what a failed request has left of the key.
	 *
	 * @param before what happened so far, which starts the reason
	 * @return {@code null} when GitHub no longer has it
	 */
	private @Nullable FixResult whatIsLeft(
			DeployKeyRequest wanted,
			List<DriftItem> items,
			String before
	) {
		List<ActualDeployKey> left;
		try {
			left = client.getDeployKeys(ref)
					.stream()
					.map(ActualTypes::deployKey)
					.filter(key -> key.key().toString().equals(wanted.key()))
					.toList();
		} catch (GitHubApiException e) {
			return unfixed(
					items,
					before + "what GitHub has now could not be read ("
							+ e.getMessage() + ")"
			);
		}
		if (left.isEmpty()) {
			return null;
		}
		return isWanted(left.getFirst(), wanted) ? FixResult.success()
				: unfixed(
						items,
						before + "GitHub now has: " + describe(left.getFirst())
				);
	}

	private ActualDeployKey create(DeployKeyRequest key) {
		return ActualTypes.deployKey(client.createDeployKey(ref, key));
	}

	private static FixResult confirm(
			ActualDeployKey created,
			DeployKeyRequest wanted,
			List<DriftItem> items
	) {
		return isWanted(created, wanted) ? FixResult.success()
				: unfixed(
						items,
						"GitHub accepted the change but did not apply it: it now has \""
								+ created.title() + "\", " + describe(created)
				);
	}

	private static boolean isWanted(
			ActualDeployKey key,
			DeployKeyRequest wanted
	) {
		return key.key().toString().equals(wanted.key())
				&& key.title().equals(wanted.title())
				&& key.readOnly() == wanted.readOnly() && !key.switchedOff();
	}

	/** What tells somebody whose key it is, and whether it is still in use. */
	private static String describe(ActualDeployKey key) {
		var parts = new ArrayList<String>();
		parts.add(access(key.readOnly()));
		if (key.switchedOff()) {
			parts.add("disabled by the organization or its enterprise");
		}
		if (key.createdAt() != null) {
			parts.add("added " + key.createdAt());
		}
		if (key.addedBy() != null) {
			parts.add("by " + key.addedBy());
		}
		parts.add(
				key.lastUsed() == null ? "no known use"
						: "last used " + key.lastUsed()
		);
		parts.add("id " + key.id());
		parts.add(key.key().fingerprint());
		return String.join(", ", parts);
	}

	private static String access(boolean readOnly) {
		return readOnly ? "read-only" : "can write";
	}

	private static FixResult unfixed(List<DriftItem> items, String reason) {
		return new FixResult(
				items.stream()
						.map(item -> new FixResult.Unfixed(item, reason))
						.toList()
		);
	}

}
