package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

/**
 * What a budget is for, which is all that tells one from another: GitHub gives
 * it no name. The report uses it as the path.
 */
public final class BudgetTarget {

	private BudgetTarget() {
	}

	/**
	 * Without the type: GitHub has no request that changes it, and a budget
	 * that differed in it alone would be created a second time.
	 *
	 * @param entity the repository or the user, where it is for one
	 * @return null if it cannot be told
	 */
	public static @Nullable String of(
			@Nullable String product,
			@Nullable String scope,
			@Nullable String entity
	) {
		if (product == null || product.isBlank() || scope == null) {
			return null;
		}
		return switch (scope) {
		case "organization" -> product;
		case "multi_user_customer" -> product + " for every user";
		case "repository", "user" -> entity == null || entity.isBlank() ? null
				: product + " for " + scope + " " + entity;
		default -> null;
		};
	}

}
