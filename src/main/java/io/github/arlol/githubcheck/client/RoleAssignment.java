package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

/** How a team or a person came by an organization role. */
public enum RoleAssignment {

	@JsonProperty("direct")
	DIRECT,
	/** Through a team only. */
	@JsonProperty("indirect")
	INDIRECT,
	/** Both. */
	@JsonProperty("mixed")
	MIXED

}
