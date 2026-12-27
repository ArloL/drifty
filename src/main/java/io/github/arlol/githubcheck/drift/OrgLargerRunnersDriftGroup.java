package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.PklTypes;
import io.github.arlol.githubcheck.actual.ActualLargerRunner;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.HostedRunnerCreateRequest;
import io.github.arlol.githubcheck.client.HostedRunnerUpdateRequest;
import io.github.arlol.githubcheck.client.RunnerGroupResponse;
import io.github.arlol.githubcheck.drift.SettingTable.Setting;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * An organization's larger GitHub-hosted runners, matched by name. One the
 * config does not name is reported and left in place, since the workflows that
 * name it would stop and its static addresses would be lost.
 */
public class OrgLargerRunnersDriftGroup
		extends DriftGroup<Drifty.OrgGroupName> {

	private static final String LEFT_ALONE = "drifty does not delete a larger runner: the workflows that name it would stop, and its static addresses would be lost";
	private static final String ADDRESSES = "drifty does not give up static addresses, which cannot be recovered: do it on the website";
	private static final String DELETING = "GitHub is deleting it: run drifty again once it is gone";

	private final @Nullable Map<String, Drifty.LargerRunner> desired;
	private final @Nullable Reading<List<ActualLargerRunner>> actual;
	private final Map<String, Drifty.RunnerGroup> declaredGroups;
	private final GitHubClient client;
	private final String org;

	/**
	 * @param desired        by name, null when undeclared
	 * @param actual         null when {@code desired} is: nobody asked GitHub
	 * @param declaredGroups the runner groups drifty manages, by name
	 */
	public OrgLargerRunnersDriftGroup(
			@Nullable Map<String, Drifty.LargerRunner> desired,
			@Nullable Reading<List<ActualLargerRunner>> actual,
			Map<String, Drifty.RunnerGroup> declaredGroups,
			GitHubClient client,
			String org
	) {
		// Sorted, because Pkl's mapper hands out a HashMap.
		this.desired = desired == null ? null : new TreeMap<>(desired);
		this.actual = actual;
		this.declaredGroups = Map.copyOf(declaredGroups);
		this.client = client;
		this.org = org;
	}

	@Override
	public Drifty.OrgGroupName name() {
		return Drifty.OrgGroupName.ORG_LARGER_RUNNERS;
	}

	/**
	 * An extra runner group goes only once every runner has moved out of it.
	 */
	@Override
	protected Drifty.OrgGroupName fixUnit() {
		return Drifty.OrgGroupName.ORG_RUNNER_GROUPS;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		var wanted = desired;
		if (wanted == null || actual == null) {
			return List.of();
		}
		return actual.fold(
				runners -> compare(wanted, runners),
				reason -> List.of(
						DriftFix.reported(
								new DriftItem.Unavailable(
										"",
										wanted.keySet(),
										reason
								),
								reason
						)
				)
		);
	}

	private List<DriftFix> compare(
			Map<String, Drifty.LargerRunner> wanted,
			List<ActualLargerRunner> runners
	) {
		var live = runners.stream()
				.filter(runner -> !runner.isBeingDeleted())
				.toList();
		// Whether GitHub takes a name in another case for the same one is not
		// known; renaming is right either way, and creates no second runner.
		Map<String, ActualLargerRunner> matches = Names
				.matchFolded(wanted.keySet(), live, ActualLargerRunner::name);

		var fixes = new ArrayList<DriftFix>();
		wanted.forEach((name, runner) -> {
			ActualLargerRunner current = matches.get(name);
			long sameName = live.stream()
					.filter(it -> it.name().equals(name))
					.count();
			if (sameName > 1) {
				fixes.add(
						reported(
								name,
								"GitHub has " + sameName
										+ " runners of this name: rename or delete all but one on the website"
						)
				);
			} else if (current != null) {
				fixes.addAll(update(name, runner, current));
			} else if (runners.stream()
					.anyMatch(it -> Names.same(it.name(), name))) {
				fixes.add(
						DriftFix.failed(
								new DriftItem.OutOfReach(name, DELETING),
								DELETING
						)
				);
			} else {
				var missing = new DriftItem.SectionMissing(name);
				fixes.add(
						new DriftFix(
								missing,
								() -> create(name, runner, missing)
						)
				);
			}
		});
		live.stream()
				.filter(
						runner -> !matches.containsValue(runner)
								&& !wanted.containsKey(runner.name())
				)
				.forEach(
						runner -> fixes.add(
								DriftFix.reported(
										new DriftItem.SectionExtra(
												runner.name()
										),
										LEFT_ALONE
								)
						)
				);
		return fixes;
	}

	private static DriftFix reported(String path, String reason) {
		return DriftFix
				.reported(new DriftItem.OutOfReach(path, reason), reason);
	}

	private FixResult create(
			String name,
			Drifty.LargerRunner wanted,
			DriftItem missing
	) {
		RunnerGroupResponse group = group(wanted.group);
		boolean applied = client
				.createHostedRunner(
						org,
						new HostedRunnerCreateRequest(
								name,
								new HostedRunnerCreateRequest.Image(
										wanted.image,
										PklTypes.hostedRunnerImageSource(
												wanted.imageSource
										),
										wanted.imageVersion
								),
								wanted.size,
								group.id(),
								wanted.maximumRunners,
								wanted.staticIp
						)
				)
				.map(
						created -> ActualTypes.largerRunner(
								created,
								Map.of(group.id(), group.name())
						)
				)
				.map(
						created -> rows(name, wanted).stream()
								.noneMatch(row -> row.drifted(created))
				)
				.orElse(true);
		return !applied ? FixResult
				.failed(missing, "created, but GitHub did not apply all of it")
				: FixResult.success();
	}

	private List<DriftFix> update(
			String name,
			Drifty.LargerRunner wanted,
			ActualLargerRunner current
	) {
		return new SettingTable<>(
				Update::new,
				update -> send(update, wanted, current),
				current,
				rows(name, wanted)
		)
				// Alone, a higher maximum could go to the larger size.
				.detectAllOrNothing();
	}

	private ActualLargerRunner send(
			Update update,
			Drifty.LargerRunner wanted,
			ActualLargerRunner current
	) {
		var groups = new HashMap<Long, String>();
		if (current.groupId() != null && current.group() != null) {
			groups.put(current.groupId(), current.group());
		}
		Long groupId = null;
		if (update.group) {
			RunnerGroupResponse group = group(wanted.group);
			groupId = group.id();
			groups.put(group.id(), group.name());
		}
		return client
				.updateHostedRunner(
						org,
						current.id(),
						new HostedRunnerUpdateRequest(
								update.name,
								groupId,
								update.maximumRunners,
								update.staticIp,
								update.size,
								update.image ? wanted.image : null,
								update.image ? PklTypes.hostedRunnerImageSource(
										wanted.imageSource
								) : null,
								update.image ? wanted.imageVersion : null
						)
				)
				.map(updated -> ActualTypes.largerRunner(updated, groups))
				.orElseGet(() -> asSent(update, wanted, current));
	}

	/**
	 * Where GitHub is still at work, the next check shows what became of it.
	 */
	private static ActualLargerRunner asSent(
			Update update,
			Drifty.LargerRunner wanted,
			ActualLargerRunner current
	) {
		return new ActualLargerRunner(
				current.id(),
				update.name == null ? current.name() : update.name,
				current.status(),
				wanted.image,
				wanted.imageSource.toString(),
				wanted.imageVersion,
				wanted.size,
				current.groupId(),
				wanted.group,
				wanted.maximumRunners,
				update.staticIp == null ? current.staticIp() : update.staticIp
		);
	}

	/**
	 * The group a runner goes to, as it is now: the same run may have created
	 * or changed it. A group that is not there, or is still open to others than
	 * the config says, gets no runner.
	 */
	private RunnerGroupResponse group(String name) {
		List<RunnerGroupResponse> named = client.listRunnerGroups(org)
				.stream()
				.filter(group -> group.name().equals(name))
				.toList();
		if (named.size() != 1) {
			throw new GitHubApiException(
					"nothing sent: there "
							+ (named.isEmpty() ? "is no runner group "
									: "are several runner groups named ")
							+ name + " in " + org
			);
		}
		RunnerGroupResponse group = named.getFirst();
		Drifty.RunnerGroup declared = declaredGroups.get(name);
		if (declared != null && !OrgRunnerGroupsDriftGroup.inLine(
				name,
				declared,
				ActualTypes.runnerGroup(
						group,
						"selected".equals(group.visibility()) ? client
								.getRunnerGroupRepositories(org, group.id())
								.stream()
								.map(repository -> repository.name())
								.toList() : List.of()
				)
		)) {
			throw new GitHubApiException(
					"nothing sent: the runner group " + name
							+ " differs from the config, so others might use the runner"
			);
		}
		return group;
	}

	private static List<Setting<Update, ActualLargerRunner>> rows(
			String name,
			Drifty.LargerRunner wanted
	) {
		var rows = new ArrayList<Setting<Update, ActualLargerRunner>>();
		rows.add(
				Setting.of(
						name + ".name",
						name,
						ActualLargerRunner::name,
						update -> update.name = name
				)
		);
		rows.add(
				Setting.of(
						name + ".image_source",
						wanted.imageSource.toString(),
						ActualLargerRunner::imageSource,
						update -> update.image = true
				)
		);
		rows.add(
				Setting.of(
						name + ".image",
						wanted.image,
						ActualLargerRunner::image,
						update -> update.image = true
				)
		);
		String version = wanted.imageVersion;
		if (version != null) {
			rows.add(
					Setting.of(
							name + ".image_version",
							version,
							ActualLargerRunner::imageVersion,
							update -> update.image = true
					)
			);
		}
		rows.add(
				Setting.of(
						name + ".size",
						wanted.size,
						ActualLargerRunner::size,
						update -> update.size = wanted.size
				)
		);
		rows.add(
				Setting.of(
						name + ".group",
						wanted.group,
						ActualLargerRunner::group,
						update -> update.group = true
				)
		);
		rows.add(
				Setting.of(
						name + ".maximum_runners",
						wanted.maximumRunners,
						ActualLargerRunner::maximumRunners,
						update -> update.maximumRunners = wanted.maximumRunners
				)
		);
		Boolean staticIp = wanted.staticIp;
		if (staticIp != null) {
			rows.add(
					staticIp ? Setting.of(
							name + ".static_ip",
							true,
							ActualLargerRunner::staticIp,
							update -> update.staticIp = true
					)
							: Setting.checkOnly(
									name + ".static_ip",
									false,
									ActualLargerRunner::staticIp,
									ADDRESSES
							)
			);
		}
		return rows;
	}

	/** What drifted, and only that. */
	private static final class Update {

		private @Nullable String name;
		private boolean image;
		private @Nullable String size;
		private boolean group;
		private @Nullable Long maximumRunners;
		private @Nullable Boolean staticIp;

	}

}
