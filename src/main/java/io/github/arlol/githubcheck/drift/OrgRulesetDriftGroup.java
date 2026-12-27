package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.actual.ActualRuleset;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RulesetRequest;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Organization rulesets — {@link RulesetDriftGroup} on the organization
 * endpoints, plus the {@link RepositoryConditions} only an organization ruleset
 * has. Everything else is {@link RulesetComparison}'s. {@code --fix} deletes
 * extra rulesets, unless a declared one could not be written. The config can
 * recreate them, except for a rule or a bypass actor drifty does not know,
 * which go with the ruleset. One whose repositories the config cannot declare
 * is reported. Enterprise-owned rulesets never reach this group, the checker
 * drops them.
 */
public class OrgRulesetDriftGroup extends DriftGroup<Drifty.OrgGroupName> {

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
				fixes.add(
						new DriftFix(
								new DriftItem.SectionMissing(rName),
								() -> write(
										List.of(
												new DriftItem.SectionMissing(
														rName
												)
										),
										wanted,
										() -> client.createOrgRuleset(
												org,
												request(rName, wanted, null)
										)
								)
						)
				);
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
		items.addAll(
				RepositoryConditions.compare(
						rName,
						RepositoryConditions.Wanted.of(wanted),
						got.repositories()
				)
		);
		String mistake = missing(wanted);
		var fixes = RulesetComparison.fixes(
				rName,
				wanted,
				got,
				items,
				mistake,
				() -> write(
						items,
						wanted,
						() -> client.updateOrgRuleset(
								org,
								got.id(),
								request(rName, wanted, got)
						)
				)
		);
		String unknown = got.repositories().unknown();
		if (unknown == null) {
			return fixes;
		}
		return fixes.stream().map(fix -> {
			if (!fix.actionable()) {
				return fix;
			}
			return mistake != null ? DriftFix.failed(fix.items(), mistake)
					: DriftFix.reported(
							fix.items(),
							"an update replaces what the ruleset covers, and "
									+ unknown
									+ "; change this ruleset in its settings on GitHub"
					);
		}).toList();
	}

	/** The repositories the config names and GitHub does not list, or null. */
	private @Nullable String missing(Drifty.OrgRuleset wanted) {
		var missing = conditions
				.missing(RepositoryConditions.Wanted.of(wanted));
		return missing.isEmpty() ? null
				: "no repository " + String.join(", ", missing) + " in " + org;
	}

	/**
	 * Leaving out a repository GitHub does not list would report a ruleset as
	 * fixed that covers fewer than the config asks for.
	 */
	private FixResult write(
			List<DriftItem> items,
			Drifty.OrgRuleset wanted,
			Runnable request
	) {
		String reason = missing(wanted);
		if (reason != null) {
			return new FixResult(
					items.stream()
							.map(item -> new FixResult.Unfixed(item, reason))
							.toList()
			);
		}
		request.run();
		return FixResult.success();
	}

	private DriftFix extraFix(ActualRuleset extra) {
		var item = new DriftItem.SectionExtra(extra.name());
		String reason = extra.repositories().undeclarable();
		if (reason != null) {
			return DriftFix.reported(
					item,
					"no config could recreate it: " + reason
							+ "; delete it in its settings on GitHub"
			);
		}
		return new DriftFix(item, () -> {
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
