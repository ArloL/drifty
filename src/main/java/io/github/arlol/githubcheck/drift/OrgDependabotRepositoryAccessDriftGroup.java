package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.actual.ActualDependabotRepositoryAccess;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.DependabotRepositoryAccessRequest;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Which private repositories Dependabot may read in the whole organization,
 * when the config declares the list.
 * <p>
 * One the config does not name is taken off the list: an entry is a name and
 * nothing else, so the config can bring it back, and until then it shows its
 * content to whoever reads a pull request Dependabot opens elsewhere.
 */
public class OrgDependabotRepositoryAccessDriftGroup
		extends DriftGroup<Drifty.OrgGroupName> {

	private final @Nullable List<String> desired;
	private final @Nullable Reading<ActualDependabotRepositoryAccess> actual;
	private final Map<String, Long> repositoryIds;
	private final GitHubClient client;
	private final String org;

	/**
	 * @param actual        null when {@code desired} is: nobody asked GitHub
	 * @param repositoryIds the organization's repositories by name
	 */
	public OrgDependabotRepositoryAccessDriftGroup(
			@Nullable List<String> desired,
			@Nullable Reading<ActualDependabotRepositoryAccess> actual,
			Map<String, Long> repositoryIds,
			GitHubClient client,
			String org
	) {
		this.desired = desired == null ? null : List.copyOf(desired);
		this.actual = actual;
		this.repositoryIds = Names.map(repositoryIds);
		this.client = client;
		this.org = org;
	}

	@Override
	public Drifty.OrgGroupName name() {
		return Drifty.OrgGroupName.ORG_DEPENDABOT_REPOSITORY_ACCESS;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		var wanted = desired;
		if (wanted == null || actual == null) {
			return List.of();
		}
		return actual.fold(
				got -> compare(wanted, got),
				reason -> List.of(
						DriftFix.reported(
								new DriftItem.Unavailable("", wanted, reason),
								reason
						)
				)
		);
	}

	private List<DriftFix> compare(
			List<String> wanted,
			ActualDependabotRepositoryAccess got
	) {
		var fixes = new ArrayList<DriftFix>();
		for (DriftItem item : compareNames("", wanted, got.names())) {
			fixes.add(new DriftFix(item, () -> write(item, wanted, got)));
		}
		if (got.unnamed() > 0) {
			String reason = got.unnamedReason();
			fixes.add(
					DriftFix.reported(
							new DriftItem.OutOfReach("", reason),
							reason
					)
			);
		}
		return fixes;
	}

	private FixResult write(
			DriftItem item,
			List<String> wanted,
			ActualDependabotRepositoryAccess got
	) {
		var add = new ArrayList<Long>();
		for (String name : Names.without(wanted, got.names())) {
			Long id = repositoryIds.get(name);
			if (id == null) {
				return FixResult
						.unfixed(item, "no repository " + name + " in " + org);
			}
			add.add(id);
		}
		var remove = Names.without(got.names(), wanted)
				.stream()
				.map(
						name -> Objects.requireNonNull(
								got.repositories().get(name),
								"a name of its own keys"
						)
				)
				.toList();
		client.updateOrgDependabotRepositoryAccess(
				org,
				new DependabotRepositoryAccessRequest(add, remove)
		);
		// The PATCH answers without a body, and what GitHub makes of a public
		// repository is not documented.
		var now = ActualTypes
				.dependabotRepositoryAccess(
						org,
						client.getOrgDependabotRepositoryAccess(org)
				)
				.names();
		return compareNames("", wanted, now).isEmpty() ? FixResult.success()
				: FixResult.unfixed(
						item,
						"GitHub accepted the change but did not apply it: it still reports "
								+ now
				);
	}

}
