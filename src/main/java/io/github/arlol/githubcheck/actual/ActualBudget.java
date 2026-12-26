package io.github.arlol.githubcheck.actual;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.jspecify.annotations.Nullable;

/**
 * A budget of an organization.
 *
 * @param target          what it is for, see {@link BudgetTarget}; null if
 *                        GitHub's answer does not say, or says something drifty
 *                        does not know
 * @param type            as GitHub spells it
 * @param product         the product or SKU
 * @param entity          the repository or the user, where it is for one
 * @param alerts          null where GitHub does not say
 * @param alertRecipients null where GitHub does not say
 */
public record ActualBudget(
		String id,
		@Nullable String target,
		@Nullable String type,
		@Nullable String product,
		@Nullable String scope,
		@Nullable String entity,
		long amount,
		boolean stopsUsage,
		@Nullable Boolean alerts,
		@Nullable Set<String> alertRecipients
) {

	private static final String PRODUCT = "ProductPricing";
	private static final String BUNDLE = "BundlePricing";
	private static final String SKU = "SkuPricing";

	public ActualBudget {
		alertRecipients = alertRecipients == null ? null
				: Set.copyOf(alertRecipients);
	}

	/** Null for a type drifty does not know. */
	public @Nullable Boolean isForSku() {
		if (SKU.equals(type)) {
			return true;
		}
		return PRODUCT.equals(type) || BUNDLE.equals(type) ? false : null;
	}

	/** Why no config can declare all of them, or null. */
	public static @Nullable String undeclarable(List<ActualBudget> budgets) {
		var seen = new HashSet<String>();
		for (ActualBudget budget : budgets) {
			String target = budget.target();
			if (target == null || budget.isForSku() == null) {
				return "drifty cannot tell what the budget " + budget.id()
						+ " is for";
			}
			if (!seen.add(target.toLowerCase(Locale.ROOT))) {
				return "there are two budgets for " + target;
			}
		}
		return null;
	}

	/**
	 * As GitHub creates it with an organization, for each of four products on
	 * 2026-12-26: no paid use at all.
	 */
	public boolean isUntouched() {
		return PRODUCT.equals(type) && "organization".equals(scope)
				&& amount == 0 && stopsUsage;
	}

}
