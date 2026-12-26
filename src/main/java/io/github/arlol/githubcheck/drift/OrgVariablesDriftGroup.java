package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.PklTypes;
import io.github.arlol.githubcheck.actual.ActualOrgVariable;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.OrgVariableRequest;
import io.github.arlol.githubcheck.client.SecretStore;
import io.github.arlol.githubcheck.client.SecretVisibility;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * An organization's variables beside one {@link SecretStore} —
 * {@link OrgSecretsDriftGroup} with a value drifty can read, so no state file:
 * the value, the visibility and the selected repositories are compared, and one
 * PATCH (or a POST for a missing variable) writes all three. Only Actions and
 * Agents have variables.
 */
public class OrgVariablesDriftGroup extends DriftGroup<Drifty.OrgGroupName> {

	private final SecretStore store;
	private final @Nullable Map<String, Drifty.OrgVariable> desired;
	private final @Nullable Reading<Map<String, ActualOrgVariable>> actual;
	private final Map<String, Long> repositoryIds;
	private final GitHubClient client;
	private final String org;

	/** Variables that are always compared. */
	public OrgVariablesDriftGroup(
			SecretStore store,
			Map<String, Drifty.OrgVariable> desired,
			List<ActualOrgVariable> actual,
			Map<String, Long> repositoryIds,
			GitHubClient client,
			String org
	) {
		this(store, desired, Reading.of(actual), repositoryIds, client, org);
	}

	/**
	 * @param desired null where the config does not declare them, which is not
	 *                the same as none
	 * @param actual  null where nobody asked GitHub for that reason
	 */
	public OrgVariablesDriftGroup(
			SecretStore store,
			@Nullable Map<String, Drifty.OrgVariable> desired,
			@Nullable Reading<List<ActualOrgVariable>> actual,
			Map<String, Long> repositoryIds,
			GitHubClient client,
			String org
	) {
		this.store = store;
		this.desired = desired == null ? null
				: Collections.unmodifiableMap(new LinkedHashMap<>(desired));
		this.actual = actual == null ? null
				: actual.fold(
						variables -> Reading.of(byName(variables)),
						Reading::refused
				);
		this.repositoryIds = Names.map(repositoryIds);
		this.client = client;
		this.org = org;
	}

	private static Map<String, ActualOrgVariable> byName(
			List<ActualOrgVariable> variables
	) {
		var byName = new LinkedHashMap<String, ActualOrgVariable>();
		for (ActualOrgVariable variable : variables) {
			byName.put(variable.name(), variable);
		}
		return Names.map(byName);
	}

	@Override
	public Drifty.OrgGroupName name() {
		return switch (store) {
		case ACTIONS -> Drifty.OrgGroupName.ORG_ACTION_VARIABLES;
		case AGENTS -> Drifty.OrgGroupName.ORG_AGENTS_VARIABLES;
		case DEPENDABOT, CODESPACES ->
			throw new IllegalStateException(store + " has no variables");
		};
	}

	@Override
	protected List<DriftFix> detectDrift() {
		var declared = desired;
		if (declared == null || actual == null) {
			return List.of();
		}
		return actual.fold(
				got -> compare(declared, got),
				reason -> List.of(
						DriftFix.reported(
								new DriftItem.Unavailable(
										"",
										declared.keySet(),
										reason
								),
								reason
						)
				)
		);
	}

	private List<DriftFix> compare(
			Map<String, Drifty.OrgVariable> desired,
			Map<String, ActualOrgVariable> actual
	) {
		var fixes = new ArrayList<DriftFix>();

		for (var entry : desired.entrySet()) {
			String name = entry.getKey();
			Drifty.OrgVariable wanted = entry.getValue();
			ActualOrgVariable current = actual.get(name);
			if (current == null) {
				fixes.add(
						new DriftFix(
								new DriftItem.SectionMissing(name),
								() -> write(name, wanted, true)
						)
				);
				continue;
			}
			var items = new ArrayList<DriftItem>(
					combine(
							compare(
									name + ".value",
									wanted.value,
									current.value()
							),
							compare(
									name + ".visibility",
									PklTypes.secretVisibility(
											wanted.visibility
									),
									current.visibility()
							)
					)
			);
			// The repository list only exists under "selected"; comparing it
			// when neither side selects would report the empty list GitHub
			// returns for an "all" variable as drift against a configured one.
			if (wanted.visibility == Drifty.SecretVisibility.SELECTED
					|| current.visibility() == SecretVisibility.SELECTED) {
				items.addAll(
						compareNames(
								name + ".selected_repositories",
								wanted.selectedRepositories,
								current.selectedRepositories()
						)
				);
			}
			fixes.add(new DriftFix(items, () -> write(name, wanted, false)));
		}

		Set<String> declared = Names.set(desired.keySet());
		for (ActualOrgVariable variable : actual.values()) {
			if (!declared.contains(variable.name())) {
				var item = new DriftItem.SectionExtra(variable.name());
				fixes.add(
						DriftFix.reported(
								item,
								"drifty does not delete variables: the value may be written down nowhere else"
						)
				);
			}
		}

		return fixes;
	}

	private FixResult write(
			String name,
			Drifty.OrgVariable wanted,
			boolean create
	) {
		var ids = new ArrayList<Long>();
		if (wanted.visibility == Drifty.SecretVisibility.SELECTED) {
			for (String repository : wanted.selectedRepositories) {
				Long id = repositoryIds.get(repository);
				if (id == null) {
					throw new IllegalStateException(
							"no repository " + repository + " in " + org
					);
				}
				ids.add(id);
			}
		}
		var request = new OrgVariableRequest(
				name,
				wanted.value,
				PklTypes.secretVisibility(wanted.visibility),
				wanted.visibility == Drifty.SecretVisibility.SELECTED ? ids
						: null
		);
		if (create) {
			client.createOrgVariable(org, store, request);
		} else {
			client.updateOrgVariable(org, store, request);
		}
		return FixResult.success();
	}

}
