package io.github.arlol.githubcheck.client;

import org.jspecify.annotations.Nullable;

/**
 * GitHub answered a request with a success and drifty cannot make out what: no
 * JSON, a field missing or of another kind, a value it does not know. Not for
 * an answer that names an error of GitHub's, which is a refusal.
 */
public class UnreadableAnswerException extends GitHubApiException {

	private static final long serialVersionUID = 1L;

	public UnreadableAnswerException(@Nullable String message) {
		super(message);
	}

	public UnreadableAnswerException(
			@Nullable String message,
			Throwable cause
	) {
		super(message, cause);
	}

}
