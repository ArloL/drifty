package io.github.arlol.githubcheck.client;

/**
 * GitHub answered a read with 402, 403, 404, 405, 409 or 422, and not over a
 * rate limit: the plan, an enterprise or the token's rights keep the setting
 * from the caller. Or its answer to an organization's Copilot setting is one
 * drifty cannot read. Asking again gets the same answer.
 */
public class ReadRefusedException extends GitHubApiException {

	private static final long serialVersionUID = 1L;

	public ReadRefusedException(String message) {
		super(message);
	}

}
