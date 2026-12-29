package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.PklTypes;
import io.github.arlol.githubcheck.actual.ActualOrgSecret;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.SecretStore;
import io.github.arlol.githubcheck.client.SecretVisibility;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;

/**
 * An organization's secrets in one {@link SecretStore} — the org twin of
 * {@link ActionSecretsDriftGroup} and {@link StoredSecretsDriftGroup}, with a
 * visibility the repository endpoints have no equivalent of.
 * <p>
 * GitHub never returns a secret's value, so drift is read off two recorded
 * fingerprints: the {@code updated_at} that was observed after the last push
 * (someone changed the secret outside drifty) and the salted hash of the value
 * that was pushed (the configured value was rotated).
 * <p>
 * A secret's own item and its visibility item share one {@link DriftFix}: a
 * single PUT resolves both, and one that cannot run reports every item it
 * carried as unfixed.
 * <p>
 * An undeclared secret is deleted only if drifty pushed it, see
 * {@link ExtraSecret}.
 */
public class OrgSecretsDriftGroup extends DriftGroup<Drifty.OrgGroupName> {

	private final SecretStore store;
	private final @Nullable Map<String, Drifty.OrgSecret> desired;
	private final @Nullable Reading<Map<String, ActualOrgSecret>> actual;
	private final Map<String, Long> repositoryIds;
	private final SecretValues secretValues;
	private final DriftyState state;
	private final GitHubClient client;
	private final String org;

	/** Secrets that are always compared. */
	public OrgSecretsDriftGroup(
			SecretStore store,
			Map<String, Drifty.OrgSecret> desired,
			List<ActualOrgSecret> actual,
			Map<String, Long> repositoryIds,
			SecretValues secretValues,
			DriftyState state,
			GitHubClient client,
			String org
	) {
		this(
				store,
				desired,
				Reading.of(actual),
				repositoryIds,
				secretValues,
				state,
				client,
				org
		);
	}

	/**
	 * @param desired null where the config does not declare them, which is not
	 *                the same as none
	 * @param actual  null where nobody asked GitHub for that reason
	 */
	public OrgSecretsDriftGroup(
			SecretStore store,
			@Nullable Map<String, Drifty.OrgSecret> desired,
			@Nullable Reading<List<ActualOrgSecret>> actual,
			Map<String, Long> repositoryIds,
			SecretValues secretValues,
			DriftyState state,
			GitHubClient client,
			String org
	) {
		this.store = store;
		// Both maps stay insertion-ordered: Map.copyOf hands back a map whose
		// iteration order is salted per JVM run, which would shuffle the
		// reported secrets on every run of the same config.
		this.desired = desired == null ? null
				: Collections.unmodifiableMap(new LinkedHashMap<>(desired));
		this.actual = actual == null ? null
				: actual.fold(
						secrets -> Reading.of(byName(secrets)),
						Reading::refused
				);
		this.repositoryIds = Names.map(repositoryIds);
		this.secretValues = secretValues;
		this.state = state;
		this.client = client;
		this.org = org;
	}

	private static Map<String, ActualOrgSecret> byName(
			List<ActualOrgSecret> secrets
	) {
		var byName = new LinkedHashMap<String, ActualOrgSecret>();
		for (ActualOrgSecret secret : secrets) {
			byName.put(secret.name(), secret);
		}
		return Names.map(byName);
	}

	@Override
	public Drifty.OrgGroupName name() {
		return switch (store) {
		case ACTIONS -> Drifty.OrgGroupName.ORG_ACTION_SECRETS;
		case DEPENDABOT -> Drifty.OrgGroupName.ORG_DEPENDABOT_SECRETS;
		case CODESPACES -> Drifty.OrgGroupName.ORG_CODESPACES_SECRETS;
		case AGENTS -> Drifty.OrgGroupName.ORG_AGENTS_SECRETS;
		};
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
			Map<String, Drifty.OrgSecret> wanted,
			Map<String, ActualOrgSecret> got
	) {
		var fixes = new ArrayList<DriftFix>();

		for (var entry : wanted.entrySet()) {
			String name = entry.getKey();
			DriftFix fix = secretDriftFix(
					name,
					entry.getValue(),
					got.get(name)
			);
			if (fix != null) {
				fixes.add(fix);
			}
		}

		Set<String> declared = Names.set(wanted.keySet());
		for (ActualOrgSecret secret : got.values()) {
			if (!declared.contains(secret.name())) {
				String name = secret.name();
				fixes.add(
						ExtraSecret.fix(
								new DriftItem.SectionExtra(name),
								state.orgSecretRecord(store, org, name),
								secret.updatedAt(),
								() -> {
									client.deleteOrgSecret(org, store, name);
									state.forgetOrgSecret(store, org, name);
								}
						)
				);
			}
		}

		return fixes;
	}

	private @Nullable DriftFix secretDriftFix(
			String name,
			Drifty.OrgSecret wanted,
			@Nullable ActualOrgSecret current
	) {
		String key = key(name);
		boolean unknown = secretValues.isUnknown(key);
		if (unknown && current == null) {
			return UnknownSecret.missing(name, key);
		}
		var items = new ArrayList<DriftItem>();
		if (current == null) {
			items.add(new DriftItem.SectionMissing(name));
		} else {
			var record = state.orgSecretRecord(store, org, name);
			if (unknown) {
				// Nothing to compare it with, a record included.
			} else if (record == null) {
				items.add(new DriftItem.SecretMissingBaseline(name));
			} else if (!Objects
					.equals(record.updatedAt(), current.updatedAt())) {
				items.add(
						new DriftItem.SecretChanged(
								name,
								record.updatedAt(),
								current.updatedAt()
						)
				);
			} else {
				var value = secretValues.get(key);
				if (value != null
						&& !record.valueHash().equals(state.hash(value))) {
					items.add(new DriftItem.SecretValueChanged(name));
				}
			}
			items.addAll(
					compare(
							name + ".visibility",
							PklTypes.secretVisibility(wanted.visibility),
							current.visibility()
					)
			);
			// The repository list only exists under "selected"; comparing it
			// when neither side selects would report the empty list GitHub
			// returns for an "all" secret as drift against a configured one.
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
		}
		if (items.isEmpty()) {
			return null;
		}
		return unknown ? UnknownSecret.leftAlone(items, key)
				: new DriftFix(items, () -> push(name, wanted, items));
	}

	@Override
	protected List<UnknownSecret> unknownSecrets() {
		var wanted = desired;
		if (wanted == null || actual == null) {
			return List.of();
		}
		return actual.fold(got -> {
			var unknown = new ArrayList<UnknownSecret>();
			for (String name : wanted.keySet()) {
				ActualOrgSecret current = got.get(name);
				if (current != null && secretValues.isUnknown(key(name))) {
					unknown.add(
							new UnknownSecret(key(name), current.updatedAt())
					);
				}
			}
			return unknown;
		}, _ -> List.of());
	}

	private String key(String name) {
		return SecretValues.orgKey(store, org, name);
	}

	/**
	 * Pushes the value even when only the visibility drifted: the PUT requires
	 * {@code encrypted_value}, so there is no way to move a secret between
	 * visibilities without re-sending it.
	 */
	private FixResult push(
			String name,
			Drifty.OrgSecret wanted,
			List<DriftItem> items
	) {
		String value = secretValues.get(key(name));
		if (value == null) {
			return unfixAll(
					items,
					"no value for " + key(name) + " in DRIFTY_GITHUB_SECRETS"
			);
		}
		var ids = new ArrayList<Long>();
		// Only a "selected" secret sends ids, so a list left behind under
		// another visibility must not fail a push that would never have
		// carried it.
		if (wanted.visibility == Drifty.SecretVisibility.SELECTED) {
			for (String repository : wanted.selectedRepositories) {
				Long id = repositoryIds.get(repository);
				// Pushing the ids that did resolve would share the secret with
				// fewer repositories than the config asks for, and report
				// success.
				if (id == null) {
					return unfixAll(
							items,
							"no repository " + repository + " in " + org
					);
				}
				ids.add(id);
			}
		}
		client.createOrUpdateOrgSecret(
				org,
				store,
				name,
				value,
				PklTypes.secretVisibility(wanted.visibility),
				ids
		);
		var updated = client.getOrgSecret(org, store, name);
		state.recordOrgSecret(
				store,
				org,
				name,
				updated.updatedAt(),
				state.hash(value)
		);
		return FixResult.success();
	}

	private static FixResult unfixAll(List<DriftItem> items, String reason) {
		return new FixResult(FixResult.Unfixed.together(items, reason));
	}

}
