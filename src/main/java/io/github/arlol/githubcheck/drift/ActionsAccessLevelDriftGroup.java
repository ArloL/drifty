package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.List;

import io.github.arlol.githubcheck.ConfigSpelling;
import io.github.arlol.githubcheck.PklTypes;
import io.github.arlol.githubcheck.client.ActionsAccessLevel;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.drift.SettingTable.Setting;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Which other repositories may use a private or internal repository's actions
 * and reusable workflows, compared when the config declares it.
 */
public class ActionsAccessLevelDriftGroup extends DriftGroup<Drifty.GroupName> {

	private final Drifty.@Nullable ActionsAccessLevel desired;
	private final ActionsAccessLevel.@Nullable Level actual;
	private final boolean organizationOwned;
	private final @Nullable String unavailable;
	private final GitHubClient client;
	private final RepoRef ref;

	/**
	 * @param actual      null when nobody asked GitHub, because the config does
	 *                    not declare it or the repository cannot have it
	 * @param unavailable why the repository cannot have it, or null
	 */
	public ActionsAccessLevelDriftGroup(
			Drifty.@Nullable ActionsAccessLevel desired,
			ActionsAccessLevel.@Nullable Level actual,
			boolean organizationOwned,
			@Nullable String unavailable,
			GitHubClient client,
			RepoRef ref
	) {
		this.desired = desired;
		this.actual = actual;
		this.organizationOwned = organizationOwned;
		this.unavailable = unavailable;
		this.client = client;
		this.ref = ref;
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.ACTIONS_ACCESS_LEVEL;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		if (desired == null) {
			return List.of();
		}
		if (unavailable != null) {
			return List.of(
					DriftFix.reported(
							new DriftItem.Unavailable(
									"",
									desired.toString(),
									unavailable
							),
							unavailable
					)
			);
		}
		if (actual == null) {
			return List.of();
		}
		var request = new ActionsAccessLevel(
				PklTypes.actionsAccessLevel(desired)
		);
		String otherOwner = otherOwner(desired);
		// One setting, so the request is whole before the row is written.
		Setting<ActionsAccessLevel, ActionsAccessLevel.Level> row = otherOwner == null
				? Setting.of("", desired.toString(), ConfigSpelling::of, _ -> {
				})
				: Setting.unavailable(
						"",
						desired.toString(),
						ConfigSpelling::of,
						otherOwner
				);
		return new SettingTable<>(() -> request, body -> {
			client.updateActionsAccessLevel(ref, body);
			return client.getActionsAccessLevel(ref).accessLevel();
		}, actual, List.of(row)).detect();
	}

	/**
	 * Why the level is one for the other kind of owner, or null. GitHub's
	 * description does not say whose repositories may take {@code enterprise},
	 * so that is GitHub's to refuse.
	 */
	private @Nullable String otherOwner(Drifty.ActionsAccessLevel level) {
		if (level == Drifty.ActionsAccessLevel.USER && organizationOwned) {
			return "GitHub offers this only where a personal account owns the repository; "
					+ "for an organization's, declare \"organization\"";
		}
		if (level == Drifty.ActionsAccessLevel.ORGANIZATION
				&& !organizationOwned) {
			return "GitHub offers this only where an organization owns the repository; "
					+ "for a personal account's, declare \"user\"";
		}
		return null;
	}

}
