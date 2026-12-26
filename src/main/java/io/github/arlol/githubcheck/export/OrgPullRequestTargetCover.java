package io.github.arlol.githubcheck.export;

import java.util.List;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.actual.ActualActionsPolicy;
import io.github.arlol.githubcheck.actual.RepositoryCondition;

/**
 * Whether the schema takes an organization's policies as they are:
 * keepPullRequestTargetBlockedEverywhere in config/drifty.pkl. Stricter in one
 * case: it does not know which of the selected repositories are private.
 */
final class OrgPullRequestTargetCover {

	private OrgPullRequestTargetCover() {
	}

	static boolean covers(List<ActualActionsPolicy> policies) {
		List<ActualActionsPolicy> active = policies.stream()
				.filter(it -> it.allowedEvents() != null && it.active())
				.toList();
		return policies.stream()
				.filter(it -> it.allowedEvents() != null && !it.disabled())
				.filter(it -> !isForNoPublicOne(it.repositories()))
				.allMatch(it -> isCovered(it, active));
	}

	private static boolean isCovered(
			ActualActionsPolicy policy,
			List<ActualActionsPolicy> active
	) {
		return active.stream()
				.anyMatch(
						it -> it.everyWorkflow() && isForAllOf(
								it,
								policy
						) && it.excludeWorkflows().stream().allMatch(path -> active.stream().anyMatch(own -> own.excludeWorkflows().isEmpty() && own.includeWorkflows().contains(path) && isForAllOf(own, policy)))
				);
	}

	private static boolean isForAllOf(
			ActualActionsPolicy wide,
			ActualActionsPolicy policy
	) {
		var covers = wide.repositories();
		var covered = policy.repositories();
		if (covers == null || covered == null) {
			return false;
		}
		var names = covers.byName();
		if (names != null) {
			var narrow = covered.byName();
			return (names.include().contains(RepositoryCondition.ALL)
					|| narrow != null
							&& names.include().containsAll(narrow.include()))
					&& (narrow == null ? Set.<String>of() : narrow.exclude())
							.containsAll(names.exclude());
		}
		var selected = covers.selected();
		if (selected != null) {
			var narrow = covered.selected();
			return narrow != null
					&& Names.without(narrow.names(), selected.names())
							.isEmpty();
		}
		return covers.equals(covered);
	}

	private static boolean isForNoPublicOne(
			@Nullable RepositoryCondition condition
	) {
		var byProperty = condition == null ? null : condition.byProperty();
		if (byProperty == null || byProperty.include().size() != 1) {
			return false;
		}
		var property = byProperty.include().iterator().next();
		return property.source().equals("system")
				&& property.name().equals("visibility")
				&& !property.propertyValues().contains("public");
	}

}
