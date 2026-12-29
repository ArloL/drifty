package io.github.arlol.githubcheck;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.stream.Stream;

import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * The whole desired state: organizations and personal accounts, each holding
 * the repositories it owns. The owner is the key, so a repository cannot name
 * an account nobody declared.
 * <p>
 * All three keep the order the config declares them in. {@code Map.copyOf}
 * would not: its iteration order is salted per JVM run, so the progress lines
 * and the missing-secrets list would come out in a different order on every run
 * of the same config.
 *
 * @param unknownSecrets keys of {@code DRIFTY_GITHUB_SECRETS} nobody has the
 *                       value for. {@link DeclaredSecrets#errors} says which of
 *                       them do not fit the rest
 */
public record DriftyConfig(
		Map<String, Drifty.Organization> organizations,
		Map<String, Drifty.User> users,
		Set<String> unknownSecrets
) {

	public DriftyConfig(
			Map<String, Drifty.Organization> organizations,
			Map<String, Drifty.User> users
	) {
		this(organizations, users, Set.of());
	}

	public DriftyConfig {
		unknownSecrets = Collections
				.unmodifiableSet(new LinkedHashSet<>(unknownSecrets));
		organizations = Collections
				.unmodifiableMap(new LinkedHashMap<>(organizations));
		users = Collections.unmodifiableMap(new LinkedHashMap<>(users));
	}

	/** Every declared repository, for checks that do not care who owns it. */
	public List<Drifty.Repository> allRepositories() {
		return Stream.concat(
				organizations.values()
						.stream()
						.flatMap(o -> o.repositories.stream()),
				users.values().stream().flatMap(u -> u.repositories.stream())
		).toList();
	}

	/** Hands over every declared repository with the account it is in. */
	public void forEachRepository(BiConsumer<RepoRef, Drifty.Repository> use) {
		organizations.forEach(
				(login, organization) -> organization.repositories.forEach(
						repo -> use.accept(new RepoRef(login, repo.name), repo)
				)
		);
		users.forEach(
				(login, user) -> user.repositories.forEach(
						repo -> use.accept(new RepoRef(login, repo.name), repo)
				)
		);
	}

	/** Which accounts have a repository of each declared name. */
	public Map<String, Set<String>> ownersByRepositoryName() {
		var owners = new LinkedHashMap<String, Set<String>>();
		forEachRepository(
				(ref, _) -> owners
						.computeIfAbsent(ref.name(), _ -> new LinkedHashSet<>())
						.add(ref.owner())
		);
		return owners;
	}

	/** The repository names that do not say which account is meant. */
	public Set<String> sharedRepositoryNames() {
		var shared = new LinkedHashSet<String>();
		ownersByRepositoryName().forEach((name, owners) -> {
			if (owners.size() > 1) {
				shared.add(name);
			}
		});
		return shared;
	}

}
