package io.github.arlol.githubcheck.drift;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.RepositoryState;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * A switch that the repository's code security configuration decides about,
 * standing in for the group that would compare and write it. A write against an
 * enforced configuration is refused; against any other one it ends the
 * attachment, and the next {@code --fix} attaches the repository again.
 */
public final class ConfiguredSwitchDriftGroup
		extends DriftGroup<Drifty.GroupName> {

	private final Drifty.GroupName name;
	private final @Nullable DriftItem item;
	private final String reason;

	private ConfiguredSwitchDriftGroup(
			Drifty.GroupName name,
			@Nullable DriftItem item,
			String reason
	) {
		this.name = name;
		this.item = item;
		this.reason = reason;
	}

	/**
	 * {@code group}, unless the configuration decides.
	 * <p>
	 * A switch the config leaves out is the configuration's where it has it
	 * off. Where it has it on, the config wants the same, so the group still
	 * tells of one that is off all the same, such as for want of a license.
	 *
	 * @param state  what GitHub answers for the repository
	 * @param unread the groups {@code state} says nothing about, so none of
	 *               their switches is written
	 * @param fix    whether this run writes. What it has just attached or
	 *               changed GitHub applies by itself, so that is not compared
	 */
	public static DriftGroup<Drifty.GroupName> unlessConfigured(
			@Nullable SecurityConfiguration configuration,
			Drifty.Repository desired,
			RepositoryState state,
			Set<String> unread,
			boolean fix,
			DriftGroup<Drifty.GroupName> group
	) {
		SecuritySwitch it = SecuritySwitch.of(group.name()).orElse(null);
		boolean isPublic = SecurityConfiguration.isPublic(state);
		if (configuration != null && !configuration.read() && it != null
				&& it.onByDefault() && it.declared(desired, isPublic) == null
				&& !Boolean.TRUE.equals(configuration.value(it, state))) {
			return unjudged(group.name(), configuration);
		}
		Boolean given = configuration == null || it == null ? null
				: configuration.value(it, state);
		if (configuration == null || it == null || given == null) {
			return group;
		}
		boolean holds = configuration.enforced() || configuration.declared();
		if (!holds && endsAttachment(configuration, desired, state, unread)) {
			return group;
		}
		Boolean actual = it.actual(state);
		boolean settling = fix && configuration.changing();
		Boolean declared = it.declared(desired, isPublic);
		if (declared == null) {
			if (!it.onByDefault() || given && !settling) {
				return group;
			}
			return !given && !fix && configuration.changing()
					&& Boolean.TRUE.equals(actual)
							? goesOff(group.name(), configuration)
							: nothing(group.name());
		}
		if (declared.equals(given)) {
			return settling && it.alone() ? nothing(group.name()) : group;
		}
		if (!holds || declared.equals(actual) && !configuration.changing()) {
			return group;
		}
		String reason = "the code security configuration \"%s\" switches it %s and %s: change one of the two"
				.formatted(
						configuration.name(),
						given ? "on" : "off",
						configuration.enforced() ? "is enforced"
								: "would be attached again after a change here"
				);
		return new ConfiguredSwitchDriftGroup(
				group.name(),
				new DriftItem.Unavailable("enabled", declared, reason),
				reason
		);
	}

	/**
	 * Whether a declared switch is about to be written against it. The
	 * repository then has no configuration, and the defaults hold for the rest.
	 */
	private static boolean endsAttachment(
			SecurityConfiguration configuration,
			Drifty.Repository desired,
			RepositoryState state,
			Set<String> unread
	) {
		var managed = ManagedGroups.of(desired.managed);
		boolean isPublic = SecurityConfiguration.isPublic(state);
		return Arrays.stream(SecuritySwitch.values()).anyMatch(it -> {
			Boolean declared = it.declared(desired, isPublic);
			Boolean given = configuration.value(it, state);
			return declared != null && given != null && !declared.equals(given)
					&& !declared.equals(it.actual(state))
					&& managed.manages(it.group())
					&& !unread.contains(it.group().toString());
		});
	}

	private static DriftGroup<Drifty.GroupName> nothing(Drifty.GroupName name) {
		return new ConfiguredSwitchDriftGroup(name, null, "");
	}

	private static DriftGroup<Drifty.GroupName> unjudged(
			Drifty.GroupName name,
			SecurityConfiguration configuration
	) {
		String reason = "the code security configuration \"%s\" could not be read, and it may decide about this"
				.formatted(configuration.name());
		return new ConfiguredSwitchDriftGroup(
				name,
				new DriftItem.Unavailable("enabled", true, reason),
				reason
		);
	}

	private static DriftGroup<Drifty.GroupName> goesOff(
			Drifty.GroupName name,
			SecurityConfiguration configuration
	) {
		String reason = "on, but the code security configuration \"%s\" switches it off once --fix attaches or changes it"
				.formatted(configuration.name());
		return new ConfiguredSwitchDriftGroup(
				name,
				new DriftItem.OutOfReach("enabled", reason),
				reason
		);
	}

	@Override
	public Drifty.GroupName name() {
		return name;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		return item == null ? List.of()
				: List.of(DriftFix.reported(item, reason));
	}

}
