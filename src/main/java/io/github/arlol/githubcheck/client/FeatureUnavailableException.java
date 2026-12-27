package io.github.arlol.githubcheck.client;

import org.jspecify.annotations.Nullable;

/**
 * GitHub refused a read because the entity cannot have the feature — not
 * because the token may not see it. The message is GitHub's own, which says
 * what is missing.
 * <p>
 * A subtype rather than a status code check at the caller because a 403 is
 * both: {@code GET .../code-scanning/default-setup} answers 403 to a token
 * without the scope and to a private repository on a plan without code
 * scanning, and only the second says nothing about the config.
 */
public class FeatureUnavailableException extends GitHubApiException {

	private static final long serialVersionUID = 1L;

	public FeatureUnavailableException(String message) {
		super(message);
	}

	/**
	 * Whether GitHub refused a request because the account's plan does not
	 * include it. The status is a scope's 403 or an invalid value's 422, so
	 * only the text tells. All three wordings were seen on 2026-12-26, for
	 * protections and rulesets, for Pages and for an environment's wait timer.
	 */
	public static boolean namesThePlan(@Nullable String message) {
		return message != null && (message.contains("Upgrade to GitHub")
				|| message.contains("plan does not support")
				|| message.contains("billing plan supports"));
	}

	/**
	 * Whether GitHub refused a change because the organization enforces the
	 * setting. Seen on 2026-12-26 for the commit sign-off, and for secret
	 * scanning and its push protection under an enforced code security
	 * configuration.
	 */
	public static boolean namesTheOrganization(@Nullable String message) {
		return message != null && (message.contains(
				"is enforced by the organization"
		) || message.contains("enforced security configuration prevented"));
	}

}
