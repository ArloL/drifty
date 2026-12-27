package io.github.arlol.githubcheck.export;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import io.github.arlol.githubcheck.actual.ActualBudget;
import io.github.arlol.githubcheck.pkl.Drifty;

/** The budgets of an organization that GitHub did not create with it. */
final class BudgetExporter {

	private BudgetExporter() {
	}

	static Optional<PklNode.Member> listing(List<ActualBudget> budgets) {
		return Fields.objects(
				"budgets",
				budgets.stream()
						.filter(budget -> !budget.isUntouched())
						.sorted(
								Comparator.comparing(
										budget -> String
												.valueOf(budget.target())
								)
						)
						.<PklNode>map(BudgetExporter::budget)
						.toList()
		);
	}

	private static PklNode.Obj budget(ActualBudget budget) {
		String scope = budget.scope();
		boolean user = Drifty.BudgetScope.USER.toString().equals(scope);
		boolean repository = Drifty.BudgetScope.REPOSITORY.toString()
				.equals(scope);
		Boolean alerts = budget.alerts();
		Set<String> recipients = budget.alertRecipients();
		return new PklNode.Obj(
				Fields.members(
						Fields.required(
								Boolean.TRUE.equals(budget.isForSku()) ? "sku"
										: "product",
								budget.product()
						),
						Fields.field(
								"scope",
								scope,
								Drifty.BudgetScope.ORGANIZATION.toString()
						),
						repository
								? Fields.required("repository", budget.entity())
								: Optional.empty(),
						user ? Fields.required("user", budget.entity())
								: Optional.empty(),
						Fields.required("amount", budget.amount()),
						Fields.required("stopsUsage", budget.stopsUsage()),
						user || alerts == null ? Optional.empty()
								: Fields.required(
										"alerts",
										alerts.booleanValue()
								),
						user || alerts == null || recipients == null
								? Optional.empty()
								: Fields.required("alertRecipients", recipients)
				)
		);
	}

}
