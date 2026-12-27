package io.github.arlol.githubcheck.drift;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A group whose feature GitHub does not offer this entity, or does not show to
 * the token, standing in for the group that would compare it: a single toggle,
 * a keyed section where every entry the config declares is one it cannot have,
 * or all that the config declares of a group.
 * <p>
 * Comparing the toggle as usual reported {@code want=true got=false} on every
 * private repository of a Free account that kept the schema's defaults, and
 * offered a {@code --fix} that GitHub then refused or ignored (issue #202). A
 * config that wants the feature off already matches; one that wants it on is
 * reported with the reason and never written, since no request can turn it on.
 */
public final class UnavailableDriftGroup<N extends Enum<N>>
		extends DriftGroup<N> {

	private final N name;
	private final Map<String, ?> wanted;
	private final String reason;

	public UnavailableDriftGroup(N name, boolean desired, String reason) {
		this(name, desired ? List.of("enabled") : List.of(), reason);
	}

	public UnavailableDriftGroup(
			N name,
			Collection<String> wanted,
			String reason
	) {
		this(name, enabled(wanted), reason);
	}

	/** @param wanted what the config declares, by path */
	public UnavailableDriftGroup(N name, Map<String, ?> wanted, String reason) {
		this.name = name;
		this.wanted = Collections.unmodifiableMap(new LinkedHashMap<>(wanted));
		this.reason = reason;
	}

	private static Map<String, Boolean> enabled(Collection<String> paths) {
		var wanted = new LinkedHashMap<String, Boolean>();
		paths.forEach(path -> wanted.put(path, true));
		return wanted;
	}

	@Override
	public N name() {
		return name;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		return wanted.entrySet()
				.stream()
				.map(
						it -> DriftFix
								.reported(
										new DriftItem.Unavailable(
												it.getKey(),
												it.getValue(),
												reason
										),
										reason
								)
								.holdingDeletions()
				)
				.toList();
	}

}
