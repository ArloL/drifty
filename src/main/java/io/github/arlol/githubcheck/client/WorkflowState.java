package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

/** Whether an Actions workflow runs, and what switched it off if not. */
public enum WorkflowState {

	@JsonProperty("active")
	ACTIVE,

	/** Its file is gone from the repository. */
	@JsonProperty("deleted")
	DELETED,

	/** A scheduled workflow GitHub switched off when the fork was made. */
	@JsonProperty("disabled_fork")
	DISABLED_FORK,

	/**
	 * A scheduled workflow GitHub switched off after 60 days without activity
	 * in a public repository.
	 */
	@JsonProperty("disabled_inactivity")
	DISABLED_INACTIVITY,

	/** Somebody switched it off, on the website or through the API. */
	@JsonProperty("disabled_manually")
	DISABLED_MANUALLY

}
