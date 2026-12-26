package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

public enum BudgetScope {
	@JsonProperty("organization")
	ORGANIZATION, @JsonProperty("repository")
	REPOSITORY, @JsonProperty("multi_user_customer")
	MULTI_USER_CUSTOMER, @JsonProperty("user")
	USER
}
