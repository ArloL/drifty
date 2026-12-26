package io.github.arlol.githubcheck.client;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

import org.jspecify.annotations.Nullable;

/** Who is told when a budget is used up, in answers and requests alike. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record BudgetAlerting(
		@Nullable Boolean willAlert,
		@Nullable List<String> alertRecipients
) {

	public BudgetAlerting {
		alertRecipients = alertRecipients == null ? null
				: List.copyOf(alertRecipients);
	}

}
