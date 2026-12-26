package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.List;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Immutable releases, compared only when declared. While the organization
 * enforces them, a declared {@code false} is reported and nothing is sent.
 */
public class ImmutableReleasesDriftGroup extends DriftGroup<Drifty.GroupName> {

	private final @Nullable Boolean desired;
	private final @Nullable Boolean actual;
	private final @Nullable String offUnavailable;
	private final GitHubClient client;
	private final String owner;
	private final String repo;

	public ImmutableReleasesDriftGroup(
			@Nullable Boolean desired,
			@Nullable Boolean actual,
			@Nullable String offUnavailable,
			GitHubClient client,
			RepoRef ref
	) {
		this.desired = desired;
		this.actual = actual;
		this.offUnavailable = offUnavailable;
		this.client = client;
		this.owner = ref.owner();
		this.repo = ref.name();
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.IMMUTABLE_RELEASES;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		if (desired == null) {
			return List.of();
		}
		boolean wanted = desired;
		if (!wanted && offUnavailable != null) {
			return List.of(
					DriftFix.reported(
							new DriftItem.Unavailable(
									"enabled",
									false,
									offUnavailable
							),
							offUnavailable
					)
			);
		}
		var items = compare("enabled", wanted, actual);
		return List.of(new DriftFix(items, () -> {
			if (wanted) {
				client.enableImmutableReleases(owner, repo);
			} else {
				client.disableImmutableReleases(owner, repo);
			}
			return FixResult.success();
		}));
	}

}
