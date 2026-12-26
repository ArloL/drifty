package io.github.arlol.githubcheck.client;

/**
 * A request that ended without an answer, or with a 5xx. GitHub may have
 * carried it out all the same.
 */
public class OutcomeUnknownException extends GitHubApiException {

	private static final long serialVersionUID = 1L;

	public OutcomeUnknownException(String message) {
		super(message);
	}

	public OutcomeUnknownException(String message, Throwable cause) {
		super(message, cause);
	}

}
