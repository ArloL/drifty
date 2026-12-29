package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.actual.ActualSecret;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;

/**
 * Environment secrets, compared against the state file's record of the last
 * push. An undeclared secret is deleted only if drifty pushed it, see
 * {@link ExtraSecret}.
 */
public class EnvironmentSecretsDriftGroup extends DriftGroup<Drifty.GroupName> {

	private final Map<String, Drifty.Environment> desired;
	private final Map<String, List<ActualSecret>> actual;
	private final SecretValues secretValues;
	private final DriftyState state;
	private final GitHubClient client;
	private final RepoRef ref;

	public EnvironmentSecretsDriftGroup(
			Map<String, Drifty.Environment> desired,
			Map<String, List<ActualSecret>> actual,
			SecretValues secretValues,
			DriftyState state,
			GitHubClient client,
			RepoRef ref
	) {
		this.desired = Map.copyOf(desired);
		this.actual = Names.map(actual);
		this.secretValues = secretValues;
		this.state = state;
		this.client = client;
		this.ref = ref;
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.ENVIRONMENT_SECRETS;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		var fixes = new ArrayList<DriftFix>();

		for (var entry : desired.entrySet()) {
			String envName = entry.getKey();
			Drifty.Environment wantEnv = entry.getValue();

			List<ActualSecret> actualSecrets = actual
					.getOrDefault(envName, List.of());
			var byName = new LinkedHashMap<String, ActualSecret>();
			for (ActualSecret secret : actualSecrets) {
				byName.put(secret.name(), secret);
			}

			for (String secretName : new LinkedHashSet<>(wantEnv.secrets)) {
				DriftFix fix = secretDriftFix(
						secretName,
						envName,
						Names.map(byName)
				);
				if (fix != null) {
					fixes.add(fix);
				}
			}

			Set<String> declared = Names.set(wantEnv.secrets);
			for (ActualSecret secret : actualSecrets) {
				if (!declared.contains(secret.name())) {
					String name = secret.name();
					fixes.add(
							ExtraSecret.fix(
									new DriftItem.SectionExtra(
											envName + ".secrets." + name
									),
									state.environmentSecretRecord(
											ref,
											envName,
											name
									),
									secret.updatedAt(),
									() -> {
										client.deleteEnvironmentSecret(
												ref.owner(),
												ref.name(),
												envName,
												name
										);
										state.forgetEnvironmentSecret(
												ref,
												envName,
												name
										);
									}
							)
					);
				}
			}
		}

		return fixes;
	}

	@Override
	protected List<UnknownSecret> unknownSecrets() {
		var unknown = new ArrayList<UnknownSecret>();
		desired.forEach((envName, environment) -> {
			var updatedAt = new HashMap<String, String>();
			actual.getOrDefault(envName, List.of())
					.forEach(
							secret -> updatedAt
									.put(secret.name(), secret.updatedAt())
					);
			var there = Names.map(updatedAt);
			for (String name : new LinkedHashSet<>(environment.secrets)) {
				String key = secretValues.environmentKey(ref, envName, name);
				if (there.containsKey(name) && secretValues.isUnknown(key)) {
					unknown.add(new UnknownSecret(key, there.get(name)));
				}
			}
		});
		return unknown;
	}

	private @Nullable DriftFix secretDriftFix(
			String secretName,
			String envName,
			Map<String, ActualSecret> actualByName
	) {
		var path = envName + ".secrets." + secretName;
		ActualSecret actualSecret = actualByName.get(secretName);
		String listed = secretValues.environmentKey(ref, envName, secretName);
		if (secretValues.isUnknown(listed)) {
			return actualSecret == null ? UnknownSecret.missing(path, listed)
					: null;
		}
		DriftItem driftItem;
		if (actualSecret == null) {
			driftItem = new DriftItem.SectionMissing(path);
		} else {
			var record = state
					.environmentSecretRecord(ref, envName, secretName);
			if (record == null) {
				driftItem = new DriftItem.SecretMissingBaseline(path);
			} else if (!Objects
					.equals(record.updatedAt(), actualSecret.updatedAt())) {
				driftItem = new DriftItem.SecretChanged(
						path,
						record.updatedAt(),
						actualSecret.updatedAt()
				);
			} else {
				var value = secretValues.byKey()
						.get(
								secretValues.environmentKey(
										ref,
										envName,
										secretName
								)
						);
				if (value != null
						&& !record.valueHash().equals(state.hash(value))) {
					driftItem = new DriftItem.SecretValueChanged(path);
				} else {
					return null;
				}
			}
		}
		return new DriftFix(driftItem, () -> {
			var key = secretValues.environmentKey(ref, envName, secretName);
			var value = secretValues.byKey().get(key);
			if (value == null) {
				return FixResult.unfixed(
						driftItem,
						"no value for " + key + " in DRIFTY_GITHUB_SECRETS"
				);
			}
			client.createOrUpdateEnvironmentSecret(
					ref.owner(),
					ref.name(),
					envName,
					secretName,
					value
			);
			var updated = client.getEnvironmentSecret(
					ref.owner(),
					ref.name(),
					envName,
					secretName
			);
			state.recordEnvironmentSecret(
					ref,
					envName,
					secretName,
					updated.updatedAt(),
					state.hash(value)
			);
			return FixResult.success();
		});
	}

}
