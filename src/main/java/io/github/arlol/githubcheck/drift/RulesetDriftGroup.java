package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.actual.ActualRuleset;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.RulesetDetailsResponse;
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
 * <p>
 * {@code --fix} deletes extra rulesets, except one the config could not
 * recreate: {@link RulesetComparison#extraFix}.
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

	/**
	 * The ids of the rulesets {@code --fix} would update or delete, as far as
	 * {@code actual} shows. The reader asks REST about these again, because
	 * GraphQL leaves out rules without a word.
	 */
	public static Set<Long> written(
			Map<String, ? extends Drifty.Ruleset> desired,
			List<ActualRuleset> actual
	) {
		Map<String, ActualRuleset> matches = Names
				.matchFolded(desired.keySet(), actual, ActualRuleset::name);
		Set<Long> ids = actual.stream()
				.map(ActualRuleset::id)
				.collect(Collectors.toCollection(HashSet::new));
		desired.forEach((name, wanted) -> {
			ActualRuleset got = matches.get(name);
			if (got != null
					&& RulesetComparison.compare(name, wanted, got).isEmpty()) {
				ids.remove(got.id());
			}
		});
		return ids;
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
				var missing = List
						.<DriftItem>of(new DriftItem.SectionMissing(rName));
				fixes.add(
						new DriftFix(
								missing,
								() -> confirmed(
										rName,
										wanted,
										null,
										missing,
										client.createRuleset(
												owner,
												repo,
												request(rName, wanted, null)
										)
								)
						)
				);
				continue;
			}

			var items = RulesetComparison.compare(rName, wanted, got);
			fixes.addAll(
					RulesetComparison
							.fixes(
									rName,
									wanted,
									got,
									items,
									null,
									() -> confirmed(
											rName,
											wanted,
											got,
											items,
											client.updateRuleset(
													owner,
													repo,
													got.id(),
													request(rName, wanted, got)
											)
									)
							)
							.stream()
							.map(DriftFix::holdingDeletions)
							.map(DriftFix::changingProtection)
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

	private static FixResult confirmed(
			String rName,
			Drifty.Ruleset wanted,
			@Nullable ActualRuleset got,
			List<DriftItem> items,
			RulesetDetailsResponse answer
	) {
		return RulesetComparison.confirmed(
				rName,
				got,
				items,
				RulesetComparison
						.compare(rName, wanted, ActualTypes.ruleset(answer))
		);
	}

	private DriftFix extraFix(ActualRuleset extra) {
		return RulesetComparison.extraFix(extra, null, () -> {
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
