package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.actual.ActualRuleset;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RulesetRequest;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Organization rulesets — {@link RulesetDriftGroup} on the organization
 * endpoints, plus the {@link RepositoryConditions} only an organization ruleset
 * has. Everything else is {@link RulesetComparison}'s. {@code --fix} deletes
 * extra rulesets, unless a declared one could not be written, or the config
 * could not recreate the extra one: {@link RulesetComparison#extraFix}, and one
 * whose repositories it cannot declare. Enterprise-owned rulesets never reach
 * this group, the checker drops them.
 */
public class OrgRulesetDriftGroup extends DriftGroup<Drifty.OrgGroupName> {

	/** GitHub keeps the id of a deleted repository (tried on 2026-12-28). */
	private static final String UNNAMED = "drifty sends these ids along and never takes one out, because each repository was either deleted or is not visible to this token. Take a deleted one out of this ruleset in its settings on GitHub; for the others use a token that sees them, and declare them";

	private final Map<String, Drifty.OrgRuleset> desired;
	private final List<ActualRuleset> actual;
	private final RepositoryConditions conditions;
	private final GitHubClient client;
	private final String org;

	public OrgRulesetDriftGroup(
			Map<String, Drifty.OrgRuleset> desired,
			List<ActualRuleset> actual,
			Map<String, Long> repositoryIds,
			GitHubClient client,
			String org
	) {
		this.desired = Map.copyOf(desired);
		this.actual = List.copyOf(actual);
		this.conditions = new RepositoryConditions(repositoryIds);
		this.client = client;
		this.org = org;
	}

	@Override
	public Drifty.OrgGroupName name() {
		return Drifty.OrgGroupName.ORG_RULESETS;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		var fixes = new ArrayList<DriftFix>();

		Map<String, ActualRuleset> matches = Names
				.matchFolded(desired.keySet(), actual, ActualRuleset::name);

		for (var entry : desired.entrySet()) {
			String rName = entry.getKey();
			Drifty.OrgRuleset wanted = entry.getValue();
			ActualRuleset got = matches.get(rName);

			if (got == null) {
				fixes.add(createFix(rName, wanted));
				continue;
			}

			fixes.addAll(
					updateFixes(rName, wanted, got).stream()
							.map(DriftFix::holdingDeletions)
							.toList()
			);
		}

		var deletions = new ArrayList<DriftFix>();
		for (ActualRuleset extra : actual) {
			if (!matches.containsValue(extra)) {
				DriftFix fix = extraFix(extra);
				(fix.actionable() ? deletions : fixes).add(fix);
			}
		}
		return deletingLast(fixes, deletions);
	}

	private DriftFix createFix(String rName, Drifty.OrgRuleset wanted) {
		var repositories = RepositoryConditions.Wanted.of(wanted);
		var items = new ArrayList<DriftItem>();
		items.add(new DriftItem.SectionMissing(rName));
		conditions.misspelled(rName, repositories).ifPresent(items::add);
		String mistake = conditions.mistake(repositories, org);
		if (mistake != null) {
			return DriftFix.failed(items, mistake).holdingDeletions();
		}
		return new DriftFix(items, () -> {
			client.createOrgRuleset(
					org,
					request(rName, wanted, Set.of(), null)
			);
			return FixResult.success();
		});
	}

	/**
	 * The update replaces the condition too. Ids of repositories drifty cannot
	 * name go back as they are, and only they are left alone. Where that is not
	 * possible, nothing of the ruleset is written.
	 */
	private List<DriftFix> updateFixes(
			String rName,
			Drifty.OrgRuleset wanted,
			ActualRuleset got
	) {
		var repositories = RepositoryConditions.Wanted.of(wanted);
		var items = new ArrayList<>(
				RulesetComparison.compare(rName, wanted, got)
		);
		var fixes = new ArrayList<DriftFix>();
		String mistake = conditions.mistake(repositories, org);
		var carried = RepositoryConditions
				.carried(repositories, got.repositories());
		var unknown = RepositoryConditions.unknown(rName, got.repositories());
		boolean canUpdate = unknown.isEmpty() || !carried.isEmpty();
		if (unknown.isPresent()) {
			if (canUpdate && mistake == null) {
				fixes.add(DriftFix.reported(unknown.orElseThrow(), UNNAMED));
			} else {
				items.add(unknown.orElseThrow());
			}
		}
		items.addAll(
				RepositoryConditions
						.compareKnown(rName, repositories, got.repositories())
		);
		conditions.misspelled(rName, repositories).ifPresent(items::add);
		fixes.addAll(
				RulesetComparison.fixes(
						rName,
						wanted,
						got,
						items,
						mistake,
						() -> update(
								items,
								got.id(),
								request(rName, wanted, carried, got),
								carried
						)
				)
		);
		if (canUpdate) {
			return fixes;
		}
		return fixes.stream()
				.map(
						fix -> fix.actionable() ? DriftFix.reported(
								fix.items(),
								"an update replaces what the ruleset covers, and "
										+ got.repositories().unknown()
										+ "; change this ruleset in its settings on GitHub"
						) : fix
				)
				.toList();
	}

	/** That GitHub keeps an id the token does not see is not tried. */
	private FixResult update(
			List<DriftItem> items,
			long id,
			RulesetRequest request,
			Set<Long> carried
	) {
		var answer = client.updateOrgRuleset(org, id, request);
		if (carried.isEmpty()) {
			return FixResult.success();
		}
		var selected = ActualTypes.ruleset(answer).repositories().selected();
		var kept = selected == null ? null : selected.unnamed();
		var lost = new TreeSet<>(carried);
		lost.removeAll(kept == null ? carried : kept);
		return lost.isEmpty() ? FixResult.success()
				: FixResult.failed(
						items,
						"GitHub took the update but no longer covers the repositories with the ids "
								+ lost
								+ "; add those that still exist in the ruleset's settings on GitHub"
				);
	}

	private DriftFix extraFix(ActualRuleset extra) {
		return RulesetComparison
				.extraFix(extra, extra.repositories().undeclarable(), () -> {
					client.deleteOrgRuleset(org, extra.id());
					return FixResult.success();
				});
	}

	/** A push or repository ruleset has no refs, and so no ref condition. */
	private RulesetRequest request(
			String name,
			Drifty.OrgRuleset args,
			Set<Long> carried,
			@Nullable ActualRuleset got
	) {
		return RulesetComparison.request(
				name,
				args,
				conditions.request(
						RulesetComparison.refName(args),
						RepositoryConditions.Wanted.of(args),
						carried
				),
				got
		);
	}

}
