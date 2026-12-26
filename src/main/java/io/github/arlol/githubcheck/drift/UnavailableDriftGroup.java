package io.github.arlol.githubcheck.drift;

import java.util.Collection;
import java.util.List;

import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * A group whose feature GitHub does not offer this repository, standing in for
 * the group that would compare it: a single toggle, or a keyed section where
 * every entry the config declares is one it cannot have.
 * <p>
 * Comparing the toggle as usual reported {@code want=true got=false} on every
 * private repository of a Free account that kept the schema's defaults, and
 * offered a {@code --fix} that GitHub then refused or ignored (issue #202). A
 * config that wants the feature off already matches; one that wants it on is
 * reported with the reason and never written, since no request can turn it on.
 */
public final class UnavailableDriftGroup extends DriftGroup<Drifty.GroupName> {

	private final Drifty.GroupName name;
	private final Collection<String> wanted;
	private final String reason;

	public UnavailableDriftGroup(
			Drifty.GroupName name,
			boolean desired,
			String reason
	) {
		this(name, desired ? List.of("enabled") : List.of(), reason);
	}

	public UnavailableDriftGroup(
			Drifty.GroupName name,
			Collection<String> wanted,
			String reason
	) {
		this.name = name;
		this.wanted = List.copyOf(wanted);
		this.reason = reason;
	}

	@Override
	public Drifty.GroupName name() {
		return name;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		return wanted.stream()
				.map(
						path -> DriftFix.reported(
								new DriftItem.Unavailable(path, true, reason),
								reason
						).holdingDeletions()
				)
				.toList();
	}

}
