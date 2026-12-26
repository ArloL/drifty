package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.actual.ActualPullRequestLimit;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.PullRequestBypassListRequest;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * How many pull requests somebody without write access may have open, and who
 * may have more, compared field by field where the config declares one.
 * <p>
 * An exemption the config does not name is a kind of membership: the config
 * cannot say why somebody has it, so it is reported and left in place.
 */
public class PullRequestLimitDriftGroup extends DriftGroup<Drifty.GroupName> {

	private static final String BYPASS_USERS = "bypass_users";

	private final Drifty.PullRequestLimit desired;
	private final @Nullable ActualPullRequestLimit actual;
	private final @Nullable String unavailable;
	private final GitHubClient client;
	private final RepoRef ref;

	/**
	 * @param actual      null when nobody asked GitHub, because the config
	 *                    declares none of the fields or the repository cannot
	 *                    have them
	 * @param unavailable why the repository cannot have them, or null
	 */
	public PullRequestLimitDriftGroup(
			Drifty.PullRequestLimit desired,
			@Nullable ActualPullRequestLimit actual,
			@Nullable String unavailable,
			GitHubClient client,
			RepoRef ref
	) {
		this.desired = desired;
		this.actual = actual;
		this.unavailable = unavailable;
		this.client = client;
		this.ref = ref;
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.PULL_REQUEST_LIMIT;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		if (unavailable != null) {
			return unavailable(unavailable);
		}
		if (actual == null) {
			return List.of();
		}
		// The exemptions first, so that nobody named here meets the limit. That
		// loosens nothing on the way: they have no limit in the end either, and
		// everybody else keeps the old one until the new one applies.
		var fixes = new ArrayList<DriftFix>();
		List<String> users = desired.bypassUsers;
		List<String> exempt = actual.bypassUsers();
		if (users != null && exempt != null) {
			fixes.addAll(exemptions(users, exempt));
		}
		ActualPullRequestLimit.Cap cap = actual.cap();
		if (cap != null) {
			fixes.addAll(limit().detect(cap));
		}
		return fixes;
	}

	private PullRequestCapFix limit() {
		return new PullRequestCapFix(
				desired,
				cap -> client.updatePullRequestCreationCap(ref, cap)
		);
	}

	/** Where GitHub has no such limit, a config that wants none matches. */
	private List<DriftFix> unavailable(String reason) {
		if (Boolean.FALSE.equals(desired.enabled)) {
			return List.of();
		}
		var items = new ArrayList<>(limit().unavailable(reason));
		List<String> users = desired.bypassUsers;
		if (users != null && !users.isEmpty()) {
			items.add(new DriftItem.Unavailable(BYPASS_USERS, users, reason));
		}
		return List.of(DriftFix.reported(items, reason));
	}

	private List<DriftFix> exemptions(List<String> users, List<String> exempt) {
		var fixes = new ArrayList<DriftFix>();
		List<String> missing = List.copyOf(Names.without(users, exempt));
		if (!missing.isEmpty()) {
			fixes.add(
					new DriftFix(items(missing), () -> exempt(missing, exempt))
			);
		}
		Names.without(exempt, users)
				.stream()
				.sorted()
				.forEach(
						login -> fixes.add(
								DriftFix.reported(
										new DriftItem.SectionExtra(path(login)),
										"drifty does not take away an exemption: the limit would then stop this user"
								)
						)
				);
		return fixes;
	}

	/**
	 * One request for all, and where GitHub refuses it, one for each, since a
	 * single login it does not know refuses the others too. The PUT answers
	 * without a body, so the list is read again.
	 */
	private FixResult exempt(List<String> missing, List<String> before) {
		var refused = new TreeMap<String, String>();
		try {
			add(missing);
		} catch (GitHubApiException e) {
			if (missing.size() == 1) {
				throw e;
			}
			for (String login : missing) {
				try {
					add(List.of(login));
				} catch (GitHubApiException single) {
					refused.put(login, String.valueOf(single.getMessage()));
				}
			}
		}
		Set<String> after = Names.set(client.getPullRequestBypassList(ref));
		Set<String> lost = Names.without(before, after);
		return new FixResult(
				missing.stream()
						.filter(
								login -> !lost.isEmpty()
										|| !after.contains(login)
						)
						.map(
								login -> new FixResult.Unfixed(
										new DriftItem.SectionMissing(
												path(login)
										),
										reason(login, refused, lost)
								)
						)
						.toList()
		);
	}

	private static String reason(
			String login,
			Map<String, String> refused,
			Set<String> lost
	) {
		if (!lost.isEmpty()) {
			return "GitHub took others off the list while adding: "
					+ String.join(", ", lost);
		}
		return refused.getOrDefault(
				login,
				"GitHub accepted the change but did not apply it"
		);
	}

	private void add(List<String> logins) {
		client.addToPullRequestBypassList(
				ref,
				new PullRequestBypassListRequest(logins)
		);
	}

	private static List<DriftItem> items(List<String> missing) {
		return missing.stream()
				.<DriftItem>map(
						login -> new DriftItem.SectionMissing(path(login))
				)
				.toList();
	}

	private static String path(String login) {
		return BYPASS_USERS + "." + login;
	}

}
