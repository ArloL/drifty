package io.github.arlol.githubcheck;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jspecify.annotations.Nullable;

/**
 * The report's repositories, each with the account it was found or declared
 * under. Only a name that several accounts have is printed with its owner:
 * scripts may read the others.
 */
final class RepositoryEntries {

	/** @param owner null for an entry about an account itself */
	private record Owned(
			@Nullable String owner,
			CheckResult.Entry entry
	) {
	}

	private final List<Owned> entries = new ArrayList<>();

	void addAll(String owner, List<CheckResult.Entry> repositories) {
		repositories.forEach(entry -> entries.add(new Owned(owner, entry)));
	}

	void addAccount(CheckResult.Entry entry) {
		entries.add(new Owned(null, entry));
	}

	List<CheckResult.Entry> named() {
		Map<String, Set<String>> owners = new HashMap<>();
		entries.forEach(it -> {
			if (it.owner() != null) {
				owners.computeIfAbsent(
						Names.folded(it.entry().name()),
						_ -> new HashSet<>()
				).add(it.owner());
			}
		});
		return entries.stream().map(it -> {
			var entry = it.entry();
			boolean shared = it.owner() != null
					&& owners.getOrDefault(Names.folded(entry.name()), Set.of())
							.size() > 1;
			return shared ? entry.withName(it.owner() + "/" + entry.name())
					: entry;
		}).toList();
	}

}
