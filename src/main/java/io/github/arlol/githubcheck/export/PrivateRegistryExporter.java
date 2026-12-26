package io.github.arlol.githubcheck.export;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import io.github.arlol.githubcheck.ConfigSpelling;
import io.github.arlol.githubcheck.actual.ActualPrivateRegistry;
import io.github.arlol.githubcheck.actual.PrivateRegistryAddresses;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * An organization's private registries under GitHub's names for them, which are
 * as good a key as any other. One the schema would refuse is left out; the
 * reader has noted it.
 */
final class PrivateRegistryExporter {

	private static final String SECRET_VALUES_NOTE = "passwords and tokens are never returned by GitHub; supply them through DRIFTY_GITHUB_SECRETS";

	private PrivateRegistryExporter() {
	}

	static Optional<PklNode.Member> mapping(
			List<ActualPrivateRegistry> registries,
			Drifty.PrivateRegistry base
	) {
		var addresses = PrivateRegistryAddresses.of(registries);
		var declarable = registries.stream()
				.filter(registry -> addresses.undeclarable(registry) == null)
				.sorted(Comparator.comparing(ActualPrivateRegistry::name))
				.toList();
		var entries = new ArrayList<PklNode.Member>();
		declarable.forEach(registry -> entries.add(entry(registry, base)));
		if (declarable.stream().anyMatch(ActualPrivateRegistry::storesSecret)) {
			entries.add(Fields.note(SECRET_VALUES_NOTE));
		}
		return Fields.mapping("privateRegistries", entries);
	}

	private static PklNode.Member entry(
			ActualPrivateRegistry registry,
			Drifty.PrivateRegistry base
	) {
		var members = new ArrayList<>(
				Fields.members(
						Fields.required("type", registry.type()),
						Fields.required("url", registry.url()),
						Fields.field(
								"authType",
								registry.authType(),
								base.authType.toString()
						),
						Fields.field(
								"username",
								registry.username(),
								base.username
						),
						Fields.field(
								"replacesBase",
								registry.replacesBase(),
								base.replacesBase
						),
						Fields.field(
								"visibility",
								ConfigSpelling.of(registry.visibility()),
								base.visibility.toString()
						),
						Fields.strings(
								"selectedRepositories",
								registry.selectedRepositories(),
								base.selectedRepositories
						)
				)
		);
		registry.login()
				.forEach(
						(field, value) -> members
								.add(Fields.entry(field, value))
				);
		return new PklNode.Field(registry.name(), new PklNode.Obj(members));
	}

}
