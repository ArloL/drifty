package io.github.arlol.githubcheck.drift;

import java.util.List;

import org.jspecify.annotations.Nullable;

/**
 * A secret GitHub has and nobody has the value of, as {@code unknownSecrets} of
 * the config says. drifty sends nothing that could replace or remove it.
 *
 * @param key       its key in {@code DRIFTY_GITHUB_SECRETS}
 * @param updatedAt when it last changed, a hint at who set it. For a webhook
 *                  that may have been another field
 */
record UnknownSecret(
		String key,
		@Nullable String updatedAt
) {

	private static final int DATE = "2024-01-02".length();

	String message() {
		return updatedAt == null || updatedAt.length() < DATE ? key
				: key + " (last changed " + updatedAt.substring(0, DATE) + ")";
	}

	/** For a listed secret GitHub does not have. */
	static DriftFix missing(String path, String key) {
		return DriftFix.failed(
				new DriftItem.UnknownSecretMissing(path),
				"cannot create it, its value is unknown: " + onceKnown(key)
		);
	}

	/** For a listed webhook whose secret is gone after a write. */
	static String lost(String key) {
		return "the webhook's secret is lost: GitHub shows none after this change. Make a new one, give it to the receiver and "
				+ setAndUnlist(key);
	}

	/** For what GitHub or drifty only writes along with the value. */
	static DriftFix leftAlone(List<DriftItem> items, String key) {
		return DriftFix.reported(items, needsValue(key));
	}

	static String needsValue(String key) {
		return "needs the secret's value, which is unknown: " + onceKnown(key);
	}

	/**
	 * In this order: without the line, a value another config has under the key
	 * would be pushed.
	 */
	private static String onceKnown(String key) {
		return "once you have it, " + setAndUnlist(key);
	}

	private static String setAndUnlist(String key) {
		return "set it as \"" + key
				+ "\" in DRIFTY_GITHUB_SECRETS, then delete \"" + key
				+ "\" from unknownSecrets";
	}

}
