package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.actual.RepositoryCondition;
import io.github.arlol.githubcheck.client.RulesetRequest;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Which repositories an organization's rule covers: the comparison and the
 * request. Apart from the ruleset group because GitHub's organization Actions
 * policies take the same three kinds of condition.
 */
final class RepositoryConditions {

	private final Map<String, Long> repositoryIds;

	RepositoryConditions(Map<String, Long> repositoryIds) {
		this.repositoryIds = Names.map(repositoryIds);
	}

	/** What the config declares, as the schema's fields have it. */
	record Wanted(
			List<String> repositories,
			List<String> nameInclude,
			List<String> nameExclude,
			boolean nameProtected,
			List<Drifty.PropertyCondition> propertyInclude,
			List<Drifty.PropertyCondition> propertyExclude
	) {

		static Wanted of(Drifty.OrgRuleset ruleset) {
			return new Wanted(
					ruleset.repositories,
					ruleset.repositoryNameInclude,
					ruleset.repositoryNameExclude,
					ruleset.repositoryNameProtected,
					ruleset.repositoryPropertyInclude,
					ruleset.repositoryPropertyExclude
			);
		}

		boolean selects() {
			return !repositories.isEmpty();
		}

	}

	static List<DriftItem> compare(
			String path,
			Wanted wanted,
			RepositoryCondition got
	) {
		var items = new ArrayList<DriftItem>();
		String unknown = got.unknown();
		if (unknown != null) {
			items.add(
					new DriftItem.OutOfReach(
							path + ".repository_condition",
							unknown
					)
			);
		}
		var selected = got.selected();
		items.addAll(
				DriftGroup.compareNames(
						path + ".repositories",
						wanted.repositories(),
						selected == null ? Set.of() : selected.names()
				)
		);
		var byName = got.byName();
		DriftGroup
				.ocompare(
						path + ".repository_name.include",
						wanted.nameInclude(),
						byName == null ? Set.of() : byName.include()
				)
				.ifPresent(items::add);
		DriftGroup
				.ocompare(
						path + ".repository_name.exclude",
						wanted.nameExclude(),
						byName == null ? Set.of() : byName.exclude()
				)
				.ifPresent(items::add);
		DriftGroup
				.ocompare(
						path + ".repository_name.protected",
						wanted.nameProtected(),
						byName != null && byName.isProtected()
				)
				.ifPresent(items::add);
		var byProperty = got.byProperty();
		DriftGroup
				.ocompare(
						path + ".repository_property.include",
						rendered(wanted.propertyInclude()),
						byProperty == null ? Set.of()
								: rendered(byProperty.include())
				)
				.ifPresent(items::add);
		DriftGroup
				.ocompare(
						path + ".repository_property.exclude",
						rendered(wanted.propertyExclude()),
						byProperty == null ? Set.of()
								: rendered(byProperty.exclude())
				)
				.ifPresent(items::add);
		return items;
	}

	/** The declared repositories GitHub does not list, which have no id. */
	Set<String> missing(Wanted wanted) {
		return Names.without(wanted.repositories(), repositoryIds.keySet());
	}

	/** Only for one whose repositories are all there, see {@link #missing}. */
	RulesetRequest.Conditions request(
			RulesetRequest.Conditions.@Nullable RefName refName,
			Wanted wanted
	) {
		if (wanted.selects()) {
			return new RulesetRequest.Conditions(
					refName,
					null,
					new RulesetRequest.Conditions.RepositoryId(
							wanted.repositories()
									.stream()
									.map(
											name -> Objects.requireNonNull(
													repositoryIds.get(name),
													"a repository without an id"
											)
									)
									.toList()
					),
					null
			);
		}
		RulesetRequest.Conditions.RepositoryProperty byProperty = null;
		if (!wanted.propertyInclude().isEmpty()
				|| !wanted.propertyExclude().isEmpty()) {
			byProperty = new RulesetRequest.Conditions.RepositoryProperty(
					properties(wanted.propertyInclude()),
					properties(wanted.propertyExclude())
			);
		}
		return new RulesetRequest.Conditions(
				refName,
				new RulesetRequest.Conditions.RepositoryName(
						wanted.nameInclude(),
						wanted.nameExclude(),
						wanted.nameProtected() ? Boolean.TRUE : null
				),
				null,
				byProperty
		);
	}

	private static Set<String> rendered(
			List<Drifty.PropertyCondition> conditions
	) {
		return conditions.stream()
				.map(
						c -> new RepositoryCondition.Property(
								c.name,
								new HashSet<>(c.propertyValues),
								c.source
						).toString()
				)
				.collect(Collectors.toSet());
	}

	private static Set<String> rendered(
			Set<RepositoryCondition.Property> conditions
	) {
		return conditions.stream()
				.map(Object::toString)
				.collect(Collectors.toSet());
	}

	private static List<RulesetRequest.Conditions.RepositoryProperty.PropertyCondition> properties(
			List<Drifty.PropertyCondition> conditions
	) {
		return conditions.stream()
				.map(
						c -> new RulesetRequest.Conditions.RepositoryProperty.PropertyCondition(
								c.name,
								c.propertyValues,
								c.source
						)
				)
				.toList();
	}

}
