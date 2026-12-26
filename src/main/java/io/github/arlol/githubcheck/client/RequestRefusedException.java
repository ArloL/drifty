package io.github.arlol.githubcheck.client;

/**
 * GitHub understood a write and refused it for the state the repository or
 * organization is in (409 or 422), as opposed to a token without the right or a
 * failure of its own.
 */
public class RequestRefusedException extends GitHubApiException {

	private static final long serialVersionUID = 1L;

	public RequestRefusedException(String message) {
		super(message);
	}

}
