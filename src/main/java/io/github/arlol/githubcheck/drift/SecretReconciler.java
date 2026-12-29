package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.actual.ActualSecret;
import io.github.arlol.githubcheck.state.DriftyState;

/**
 * Compares the names of one secret store against the state file's record of the
 * last push, and pushes or deletes to match. The groups supply the endpoints,
 * the value keys and the state accessors.
 * <p>
 * An undeclared secret is deleted only if drifty pushed it, see
 * {@link ExtraSecret}.
 */
final class SecretReconciler {

	/** The endpoints and state of one secret store. */
	interface Store {

		/** The DRIFTY_GITHUB_SECRETS key of a secret. */
		String valueKey(String name);

		DriftyState.@Nullable SecretRecord record(String name);

		void record(String name, String updatedAt, String valueHash);

		void forget(String name);

		/** Pushes the value and returns GitHub's new {@code updated_at}. */
		String push(String name, String value);

		void delete(String name);

	}

	private final List<String> desired;
	private final Map<String, ActualSecret> actual;
	private final SecretValues secretValues;
	private final DriftyState state;
	private final Store store;

	SecretReconciler(
			List<String> desired,
			List<ActualSecret> actual,
			SecretValues secretValues,
			DriftyState state,
			Store store
	) {
		this.desired = desired.stream().distinct().toList();
		var byName = new LinkedHashMap<String, ActualSecret>();
		for (ActualSecret secret : actual) {
			byName.put(secret.name(), secret);
		}
		this.actual = Names.map(byName);
		this.secretValues = secretValues;
		this.state = state;
		this.store = store;
	}

	List<DriftFix> fixes() {
		var fixes = new ArrayList<DriftFix>();

		for (String name : desired) {
			String key = store.valueKey(name);
			if (secretValues.isUnknown(key)) {
				if (!actual.containsKey(name)) {
					fixes.add(UnknownSecret.missing(name, key));
				}
				continue;
			}
			DriftItem item = drift(name);
			if (item != null) {
				fixes.add(new DriftFix(item, () -> push(name, item)));
			}
		}

		Set<String> declared = Names.set(desired);
		for (ActualSecret secret : actual.values()) {
			String name = secret.name();
			if (!declared.contains(name)) {
				fixes.add(
						ExtraSecret.fix(
								new DriftItem.SectionExtra(name),
								store.record(name),
								secret.updatedAt(),
								() -> {
									store.delete(name);
									store.forget(name);
								}
						)
				);
			}
		}

		return fixes;
	}

	List<UnknownSecret> unknownSecrets() {
		var unknown = new ArrayList<UnknownSecret>();
		for (String name : desired) {
			String key = store.valueKey(name);
			ActualSecret current = actual.get(name);
			if (current != null && secretValues.isUnknown(key)) {
				unknown.add(new UnknownSecret(key, current.updatedAt()));
			}
		}
		return unknown;
	}

	private @Nullable DriftItem drift(String name) {
		ActualSecret current = actual.get(name);
		if (current == null) {
			return new DriftItem.SectionMissing(name);
		}
		var record = store.record(name);
		if (record == null) {
			return new DriftItem.SecretMissingBaseline(name);
		}
		if (!Objects.equals(record.updatedAt(), current.updatedAt())) {
			return new DriftItem.SecretChanged(
					name,
					record.updatedAt(),
					current.updatedAt()
			);
		}
		var value = secretValues.get(store.valueKey(name));
		if (value != null && !record.valueHash().equals(state.hash(value))) {
			return new DriftItem.SecretValueChanged(name);
		}
		return null;
	}

	private FixResult push(String name, DriftItem item) {
		var key = store.valueKey(name);
		var value = secretValues.get(key);
		if (value == null) {
			return FixResult.unfixed(
					item,
					"no value for " + key + " in DRIFTY_GITHUB_SECRETS"
			);
		}
		String updatedAt = store.push(name, value);
		store.record(name, updatedAt, state.hash(value));
		return FixResult.success();
	}

}
