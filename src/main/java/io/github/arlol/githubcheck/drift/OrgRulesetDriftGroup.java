package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.actual.ActualRuleset;
import io.github.arlol.githubcheck.actual.RepositoryCondition;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RulesetDetailsResponse;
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

	private final Map<String, Drifty.OrgRuleset> desired;
	private final List<ActualRuleset> actual;
	private final RepositoryConditions conditions;
	private final Map<Long, String> repositoryNames;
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
		this.repositoryNames = repositoryIds.entrySet()
				.stream()
				.collect(
						Collectors.toMap(
								Map.Entry::getValue,
								Map.Entry::getKey,
								(a, _) -> a
						)
				);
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
		return new DriftFix(
				items,
				() -> confirmed(
						rName,
						wanted,
						null,
						items,
						client.createOrgRuleset(
								org,
								request(rName, wanted, null)
						)
				)
		);
	}

	private FixResult confirmed(
			String rName,
			Drifty.OrgRuleset wanted,
			@Nullable ActualRuleset got,
			List<DriftItem> items,
			RulesetDetailsResponse answer
	) {
		var after = ActualTypes.ruleset(answer, repositoryNames);
		var left = new ArrayList<>(
				RulesetComparison.compare(rName, wanted, after)
		);
		left.addAll(
				RepositoryConditions.compare(
						rName,
						RepositoryConditions.Wanted.of(wanted),
						after.repositories(),
						after.repositories().unknown()
				)
		);
		return RulesetComparison.confirmed(rName, got, items, left);
	}

	/**
	 * The update replaces the condition too, so while GitHub's covers
	 * repositories drifty cannot name, nothing of the ruleset is written.
	 */
	private List<DriftFix> updateFixes(
			String rName,
			Drifty.OrgRuleset wanted,
			ActualRuleset got
	) {
		var items = new ArrayList<>(
				RulesetComparison.compare(rName, wanted, got)
		);
		var repositories = RepositoryConditions.Wanted.of(wanted);
		String notWritten = notWritten(repositories, got.repositories());
		items.addAll(
				RepositoryConditions.compare(
						rName,
						repositories,
						got.repositories(),
						notWritten
				)
		);
		conditions.misspelled(rName, repositories).ifPresent(items::add);
		String mistake = conditions.mistake(repositories, org);
		var fixes = RulesetComparison.fixes(
				rName,
				wanted,
				got,
				items,
				mistake,
				() -> confirmed(
						rName,
						wanted,
						got,
						items,
						client.updateOrgRuleset(
								org,
								got.id(),
								request(rName, wanted, got)
						)
				)
		);
		if (notWritten == null) {
			return fixes;
		}
		return fixes.stream()
				.map(
						fix -> fix.actionable()
								? DriftFix.reported(fix.items(), notWritten)
								: fix
				)
				.toList();
	}

	/**
	 * Why the ruleset is not updated, or null where it can be. GitHub refuses
	 * an update that still has the id of a deleted repository (tried on
	 * 2026-12-28). It takes one without the id, but drifty cannot tell a
	 * deleted repository from a hidden one, which would lose its protection. So
	 * would a hidden one that becomes visible before the config covers it.
	 */
	private static @Nullable String notWritten(
			RepositoryConditions.Wanted wanted,
			RepositoryCondition got
	) {
		String unknown = got.unknown();
		if (unknown == null) {
			return null;
		}
		var selected = got.selected();
		if (selected == null || selected.unnamed() == null) {
			return "an update replaces what the ruleset covers, and " + unknown
					+ "; change this ruleset in its settings on GitHub";
		}
		return "nothing of this ruleset is written, because " + unknown
				+ ": if one is deleted, take it out of the ruleset on GitHub, which does not show it: select the other repositories again and save; if it is hidden, first "
				+ (wanted.selects()
						? "add it to this ruleset's `repositories` in the config"
						: "make sure that this ruleset covers it in the config by name or property")
				+ ", then give the token access; otherwise the next `--fix` takes it out";
	}

	private DriftFix extraFix(ActualRuleset extra) {
		String unknown = extra.repositories().unknown();
		if (unknown != null) {
			String reason = "drifty cannot tell whether a config could recreate it: "
					+ unknown
					+ "; delete it in its settings on GitHub only if nobody needs it";
			return DriftFix.reported(
					new DriftItem.SectionExtra(extra.name(), null, reason),
					reason
			);
		}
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
			@Nullable ActualRuleset got
	) {
		return RulesetComparison.request(
				name,
				args,
				conditions.request(
						RulesetComparison.refName(args),
						RepositoryConditions.Wanted.of(args)
				),
				got
		);
	}

}
