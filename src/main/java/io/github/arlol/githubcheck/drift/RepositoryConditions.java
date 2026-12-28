package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.actual.RepositoryCondition;
import io.github.arlol.githubcheck.client.ActionsPolicyConditions;
import io.github.arlol.githubcheck.client.RulesetRequest;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Which repositories an organization's rule covers: the comparison and the
 * request. Rulesets and Actions policies take the same three kinds of
 * condition.
 */
final class RepositoryConditions {

	private static final RepositoryCondition.ByName NO_NAMES = new RepositoryCondition.ByName(
			Set.of(),
			Set.of(),
			false
	);

	private static final RepositoryCondition.Selected NONE_SELECTED = new RepositoryCondition.Selected(
			Set.of(),
			Set.of()
	);

	private static final RepositoryCondition.ByProperty NO_PROPERTIES = new RepositoryCondition.ByProperty(
			Set.of(),
			Set.of()
	);

	private final Map<String, Long> repositoryIds;
	/** As GitHub spells them. */
	private final Set<String> repositoryNames;

	RepositoryConditions(Map<String, Long> repositoryIds) {
		this.repositoryNames = Set.copyOf(repositoryIds.keySet());
		this.repositoryIds = Names.map(repositoryIds);
	}

	/**
	 * What the config declares, as the schema's fields have it. The schema
	 * allows one kind of condition.
	 */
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

		static Wanted of(Drifty.OrgActionsPolicy policy) {
			return new Wanted(
					policy.repositories,
					policy.repositoryNameInclude,
					policy.repositoryNameExclude,
					policy.repositoryNameProtected,
					policy.repositoryPropertyInclude,
					policy.repositoryPropertyExclude
			);
		}

		boolean selects() {
			return !repositories.isEmpty();
		}

		boolean byProperty() {
			return !propertyInclude.isEmpty() || !propertyExclude.isEmpty();
		}

	}

	static List<DriftItem> compare(
			String path,
			Wanted wanted,
			RepositoryCondition got
	) {
		var items = new ArrayList<DriftItem>();
		unknown(path, got).ifPresent(items::add);
		items.addAll(compareKnown(path, wanted, got));
		return items;
	}

	/** The repositories drifty cannot name. */
	static Optional<DriftItem> unknown(String path, RepositoryCondition got) {
		return Optional.ofNullable(got.unknown())
				.map(
						reason -> new DriftItem.OutOfReach(
								path + ".repository_condition",
								reason
						)
				);
	}

	/** Without {@link #unknown}. */
	static List<DriftItem> compareKnown(
			String path,
			Wanted wanted,
			RepositoryCondition got
	) {
		var items = new ArrayList<DriftItem>();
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
		// An empty one beside the declared kind may keep it from covering
		// anything, and the comparisons above cannot tell it from none.
		if (NO_NAMES.equals(byName)
				&& (wanted.selects() || wanted.byProperty())) {
			items.add(empty(path + ".repository_name"));
		}
		if (NONE_SELECTED.equals(selected) && !wanted.selects()) {
			items.add(empty(path + ".repository_id"));
		}
		if (NO_PROPERTIES.equals(byProperty) && !wanted.byProperty()) {
			items.add(empty(path + ".repository_property"));
		}
		return items;
	}

	private static DriftItem empty(String path) {
		return new DriftItem.SectionExtra(path, "an empty list");
	}

	/**
	 * What {@link #compare} cannot see: GitHub takes a name in another case,
	 * answers with it and covers nothing.
	 */
	Optional<DriftItem> misspelled(String path, Wanted wanted) {
		return Optional.ofNullable(misspelled(wanted))
				.map(
						reason -> new DriftItem.OutOfReach(
								path + ".repository_name",
								reason
						)
				);
	}

	/**
	 * Why nothing is written before somebody corrects the config, or null. A
	 * write that leaves out what GitHub does not find would report a rule as
	 * fixed that covers other repositories than the config asks for.
	 */
	@Nullable
	String mistake(Wanted wanted, String org) {
		var missing = missing(wanted);
		return missing.isEmpty() ? misspelled(wanted)
				: "no repository " + String.join(", ", missing) + " in " + org;
	}

	private @Nullable String misspelled(Wanted wanted) {
		var names = RepositoryCondition.misspelled(
				Stream.concat(
						wanted.nameInclude().stream(),
						wanted.nameExclude().stream()
				).toList(),
				repositoryNames
		);
		return names.isEmpty() ? null
				: "case matters here, and in this one GitHub matches no repository: "
						+ String.join(", ", names);
	}

	/** The declared repositories GitHub does not list, which have no id. */
	private Set<String> missing(Wanted wanted) {
		return Names.without(wanted.repositories(), repositoryIds.keySet());
	}

	/**
	 * Of an Actions policy, without the {@link #missing} repositories: so it is
	 * not to be sent while there are any.
	 */
	ActionsPolicyConditions request(
			ActionsPolicyConditions.WorkflowPath workflows,
			Wanted wanted
	) {
		if (wanted.selects()) {
			return new ActionsPolicyConditions(
					workflows,
					null,
					new RulesetRequest.Conditions.RepositoryId(
							wanted.repositories()
									.stream()
									.map(repositoryIds::get)
									.filter(Objects::nonNull)
									.distinct()
									.toList()
					),
					null
			);
		}
		var conditions = request(
				(RulesetRequest.Conditions.RefName) null,
				wanted,
				Set.of()
		);
		return new ActionsPolicyConditions(
				workflows,
				conditions.repositoryName(),
				null,
				conditions.repositoryProperty()
		);
	}

	/**
	 * The ids an update has to send back, because drifty cannot name their
	 * repositories and may not take one out unasked. None where the config
	 * picks its repositories in another way, which has no place for them.
	 */
	static Set<Long> carried(Wanted wanted, RepositoryCondition got) {
		var selected = got.selected();
		var unnamed = selected == null ? null : selected.unnamed();
		return unnamed == null || !wanted.selects() ? Set.of() : unnamed;
	}

	/**
	 * GitHub takes one kind of condition, and the schema sees to it that the
	 * config has one. Only for one whose repositories are all there, see
	 * {@link #missing}.
	 *
	 * @param carried see {@link #carried}
	 */
	RulesetRequest.Conditions request(
			RulesetRequest.Conditions.@Nullable RefName refName,
			Wanted wanted,
			Set<Long> carried
	) {
		if (wanted.selects()) {
			return new RulesetRequest.Conditions(
					refName,
					null,
					new RulesetRequest.Conditions.RepositoryId(
							Stream.concat(
									wanted.repositories()
											.stream()
											.map(
													name -> Objects
															.requireNonNull(
																	repositoryIds
																			.get(
																					name
																			),
																	"a repository without an id"
															)
											),
									carried.stream().sorted()
							).distinct().toList()
					),
					null
			);
		}
		if (wanted.byProperty()) {
			return new RulesetRequest.Conditions(
					refName,
					null,
					null,
					new RulesetRequest.Conditions.RepositoryProperty(
							properties(wanted.propertyInclude()),
							properties(wanted.propertyExclude())
					)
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
				null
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
