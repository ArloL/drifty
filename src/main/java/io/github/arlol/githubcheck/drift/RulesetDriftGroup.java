package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.actual.ActualRuleset;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.RulesetRequest;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Repository rulesets. The comparison and the request body live in
 * {@link RulesetComparison}, which the organization group shares; this class
 * owns the repository endpoints and the ref-name conditions. Push rulesets are
 * the same group on the same endpoints, with no conditions.
 * <p>
 * GitHub refuses a second ruleset whose name differs only in case or accents,
 * so such a one is the declared ruleset, and the PUT renames it.
 */
public class RulesetDriftGroup extends DriftGroup<Drifty.GroupName> {

	private final Map<String, ? extends Drifty.Ruleset> desired;
	private final List<ActualRuleset> actual;
	private final GitHubClient client;
	private final String owner;
	private final String repo;

	public RulesetDriftGroup(
			Map<String, ? extends Drifty.Ruleset> desired,
			List<ActualRuleset> actual,
			GitHubClient client,
			RepoRef ref
	) {
		this.desired = Map.copyOf(desired);
		this.actual = List.copyOf(actual);
		this.client = client;
		this.owner = ref.owner();
		this.repo = ref.name();
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.RULESETS;
	}

	/** A ruleset can replace a classic protection, and the other way round. */
	@Override
	protected Drifty.GroupName fixUnit() {
		return Drifty.GroupName.BRANCH_PROTECTION;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		var fixes = new ArrayList<DriftFix>();

		Map<String, ActualRuleset> matches = Names
				.matchFolded(desired.keySet(), actual, ActualRuleset::name);

		for (var entry : desired.entrySet()) {
			String rName = entry.getKey();
			Drifty.Ruleset wanted = entry.getValue();
			ActualRuleset got = matches.get(rName);

			if (got == null) {
				fixes.add(
						new DriftFix(
								new DriftItem.SectionMissing(rName),
								() -> {
									client.createRuleset(
											owner,
											repo,
											request(rName, wanted, null)
									);
									return FixResult.success();
								}
						)
				);
				continue;
			}

			var items = RulesetComparison.compare(rName, wanted, got);
			fixes.addAll(
					RulesetComparison
							.fixes(rName, wanted, got, items, null, () -> {
								client.updateRuleset(
										owner,
										repo,
										got.id(),
										request(rName, wanted, got)
								);
								return FixResult.success();
							})
							.stream()
							.map(DriftFix::holdingDeletions)
							.map(DriftFix::changingProtection)
							.toList()
			);
		}

		return deletingLast(
				fixes,
				actual.stream()
						.filter(extra -> !matches.containsValue(extra))
						.map(this::deleteExtraFix)
						.toList()
		);
	}

	private DriftFix deleteExtraFix(ActualRuleset extra) {
		return new DriftFix(new DriftItem.SectionExtra(extra.name()), () -> {
			client.deleteRuleset(owner, repo, extra.id());
			return FixResult.success();
		});
	}

	/**
	 * A branch or tag ruleset carries its ref-name condition; a push ruleset
	 * carries no conditions at all, and the field is left out of the body.
	 */
	private static RulesetRequest request(
			String name,
			Drifty.Ruleset args,
			@Nullable ActualRuleset got
	) {
		var refName = RulesetComparison.refName(args);
		return RulesetComparison.request(
				name,
				args,
				refName == null ? null
						: new RulesetRequest.Conditions(
								refName,
								null,
								null,
								null
						),
				got
		);
	}

}
