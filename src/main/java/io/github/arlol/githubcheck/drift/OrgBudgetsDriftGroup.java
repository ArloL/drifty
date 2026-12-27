package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.PklTypes;
import io.github.arlol.githubcheck.actual.ActualBudget;
import io.github.arlol.githubcheck.actual.BudgetTarget;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.BudgetAlerting;
import io.github.arlol.githubcheck.client.BudgetCreateRequest;
import io.github.arlol.githubcheck.client.BudgetUpdateRequest;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.drift.SettingTable.Setting;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * An organization's budgets, matched by what they are for
 * ({@link BudgetTarget}). One the config does not name is reported and left in
 * place, since deleting it could lift a spending limit; one as GitHub creates
 * it with the organization is not even reported. While GitHub lists a budget
 * drifty cannot tell apart, nothing is created, as that may be the missing one.
 */
public class OrgBudgetsDriftGroup extends DriftGroup<Drifty.OrgGroupName> {

	private static final String LEFT_ALONE = "drifty does not delete a budget: that could lift a limit on spending";
	private static final String UNKNOWN = "drifty cannot tell what this budget is for, and creates none while GitHub lists it";

	private final @Nullable List<Drifty.Budget> desired;
	private final @Nullable Reading<List<ActualBudget>> actual;
	private final GitHubClient client;
	private final String org;

	/**
	 * @param desired null when undeclared
	 * @param actual  null when {@code desired} is: nobody asked GitHub
	 */
	public OrgBudgetsDriftGroup(
			@Nullable List<Drifty.Budget> desired,
			@Nullable Reading<List<ActualBudget>> actual,
			GitHubClient client,
			String org
	) {
		this.desired = desired == null ? null : List.copyOf(desired);
		this.actual = actual;
		this.client = client;
		this.org = org;
	}

	@Override
	public Drifty.OrgGroupName name() {
		return Drifty.OrgGroupName.ORG_BUDGETS;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		if (desired == null || actual == null) {
			return List.of();
		}
		List<Drifty.Budget> wanted = desired;
		return actual.fold(
				budgets -> compare(wanted, budgets),
				reason -> List.of(
						DriftFix.reported(
								new DriftItem.Unavailable(
										"",
										wanted.stream()
												.map(
														OrgBudgetsDriftGroup::target
												)
												.toList(),
										reason
								),
								reason
						)
				)
		);
	}

	private List<DriftFix> compare(
			List<Drifty.Budget> wanted,
			List<ActualBudget> budgets
	) {
		var fixes = new ArrayList<DriftFix>();
		boolean unknown = false;
		for (ActualBudget budget : budgets) {
			if (budget.target() == null) {
				unknown = true;
				fixes.add(
						DriftFix.reported(
								new DriftItem.OutOfReach(budget.id(), UNKNOWN),
								UNKNOWN
						)
				);
			}
		}
		for (Drifty.Budget budget : wanted) {
			String target = target(budget);
			// GitHub's own spelling of a product may differ in case.
			List<ActualBudget> found = budgets.stream()
					.filter(it -> Names.same(it.target(), target))
					.toList();
			fixes.addAll(compare(budget, target, found, unknown));
		}
		Set<String> named = Names.set(
				wanted.stream().map(OrgBudgetsDriftGroup::target).toList()
		);
		for (ActualBudget budget : budgets) {
			String target = budget.target();
			if (target != null && !named.contains(target)
					&& !budget.isUntouched()) {
				fixes.add(
						DriftFix.reported(
								new DriftItem.SectionExtra(
										target,
										"amount " + budget.amount()
												+ (budget.stopsUsage()
														? ", stops usage"
														: ", does not stop usage")
								),
								LEFT_ALONE
						)
				);
			}
		}
		return fixes;
	}

	private List<DriftFix> compare(
			Drifty.Budget wanted,
			String target,
			List<ActualBudget> found,
			boolean unknown
	) {
		if (found.isEmpty()) {
			var missing = new DriftItem.SectionMissing(target);
			return List.of(
					unknown ? DriftFix.failed(
							missing,
							"not created: GitHub lists a budget drifty cannot tell apart, which may be this one"
					) : new DriftFix(missing, () -> create(wanted, missing))
			);
		}
		if (found.size() > 1) {
			return List.of(
					failed(
							target,
							"GitHub has " + found.size()
									+ " budgets for this: delete all but one on the website"
					)
			);
		}
		ActualBudget current = found.getFirst();
		Boolean forSku = current.isForSku();
		if (forSku == null || forSku != (wanted.sku != null)) {
			return List.of(
					failed(
							target,
							"GitHub has it as " + current.type()
									+ ", which no request can change: declare it as that, or delete it on the website"
					)
			);
		}
		return new SettingTable<>(
				() -> new Limits(current),
				limits -> ActualTypes
						.budget(
								org,
								client.updateOrgBudget(
										org,
										current.id(),
										new BudgetUpdateRequest(
												limits.amount,
												limits.stopsUsage,
												limits.alerting(wanted)
										)
								)
						)
						.orElseGet(() -> limits.appliedTo(current)),
				current,
				rows(target, wanted)
		)
				// The amount and whether it stops anything are one decision.
				.detectAllOrNothing();
	}

	private static DriftFix failed(String path, String reason) {
		return DriftFix.failed(new DriftItem.OutOfReach(path, reason), reason);
	}

	private FixResult create(Drifty.Budget wanted, DriftItem missing) {
		var limits = new Limits(wanted);
		return ActualTypes
				.budget(
						org,
						client.createOrgBudget(
								org,
								new BudgetCreateRequest(
										PklTypes.budgetType(wanted),
										product(wanted),
										PklTypes.budgetScope(wanted.scope),
										wanted.repository,
										wanted.user,
										limits.amount,
										limits.stopsUsage,
										limits.alerting(wanted)
								)
						)
				)
				.map(created -> confirmed(wanted, missing, created))
				// GitHub took it, and the next check shows what it made of it.
				.orElseGet(FixResult::success);
	}

	private static FixResult confirmed(
			Drifty.Budget wanted,
			DriftItem missing,
			ActualBudget created
	) {
		if (!Names.same(created.target(), target(wanted))) {
			return FixResult.failed(
					missing,
					"created, but GitHub has it as \"" + created.target()
							+ "\": declare it as that, or the next --fix may create another"
			);
		}
		return rows("", wanted).stream().anyMatch(row -> row.drifted(created))
				? FixResult.failed(
						missing,
						"created, but GitHub did not apply all of it"
				)
				: FixResult.success();
	}

	private static List<Setting<Limits, ActualBudget>> rows(
			String target,
			Drifty.Budget wanted
	) {
		var rows = new ArrayList<Setting<Limits, ActualBudget>>();
		rows.add(
				Setting.of(
						target + ".amount",
						wanted.amount,
						ActualBudget::amount,
						limits -> limits.amount = wanted.amount
				)
		);
		rows.add(
				Setting.of(
						target + ".stops_usage",
						wanted.stopsUsage,
						ActualBudget::stopsUsage,
						limits -> limits.stopsUsage = wanted.stopsUsage
				)
		);
		Boolean alerts = wanted.alerts;
		if (alerts != null) {
			rows.add(
					Setting.of(
							target + ".alerts",
							alerts,
							ActualBudget::alerts,
							limits -> limits.alerts = alerts
					)
			);
		}
		List<String> recipients = wanted.alertRecipients;
		if (recipients != null) {
			rows.add(
					Setting.of(
							target + ".alert_recipients",
							Names.set(recipients),
							budget -> Names.set(
									Objects.requireNonNullElse(
											budget.alertRecipients(),
											Set.of()
									)
							),
							limits -> limits.recipients = recipients
					)
			);
		}
		return rows;
	}

	private static String product(Drifty.Budget budget) {
		return Objects.requireNonNull(
				budget.product != null ? budget.product : budget.sku,
				"the schema requires one of the two"
		);
	}

	private static String target(Drifty.Budget budget) {
		return Objects.requireNonNull(
				BudgetTarget.of(
						product(budget),
						budget.scope.toString(),
						budget.repository != null ? budget.repository
								: budget.user
				),
				"the schema requires the repository or user of such a scope"
		);
	}

	/** What a request writes, starting from the config or from GitHub. */
	private static final class Limits {

		private long amount;
		private boolean stopsUsage;
		private @Nullable Boolean alerts;
		private @Nullable List<String> recipients;

		private Limits(Drifty.Budget from) {
			amount = from.amount;
			stopsUsage = from.stopsUsage;
			alerts = from.alerts;
			recipients = from.alertRecipients;
		}

		private Limits(ActualBudget from) {
			amount = from.amount();
			stopsUsage = from.stopsUsage();
			alerts = from.alerts();
			Set<String> told = from.alertRecipients();
			recipients = told == null ? null : told.stream().sorted().toList();
		}

		/** As sent, where GitHub's answer does not say. */
		private ActualBudget appliedTo(ActualBudget budget) {
			return new ActualBudget(
					budget.id(),
					budget.target(),
					budget.type(),
					budget.product(),
					budget.scope(),
					budget.entity(),
					amount,
					stopsUsage,
					alerts,
					recipients == null ? null : Set.copyOf(recipients)
			);
		}

		/**
		 * Whole, since nobody has tried what GitHub makes of half of it. One
		 * user's budget has no alerts, and GitHub refuses them.
		 */
		private @Nullable BudgetAlerting alerting(Drifty.Budget wanted) {
			return wanted.scope == Drifty.BudgetScope.USER
					|| alerts == null && recipients == null ? null
							: new BudgetAlerting(alerts, recipients);
		}

	}

}
