package io.github.arlol.githubcheck;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The address of a private registry, which may have a login in it:
 * {@code https://bot:password@npm.example.com}. The schema's
 * {@code addressesFit} has the same rule.
 */
public final class RegistryAddress {

	private static final String SCHEME = "(?:[A-Za-z][A-Za-z0-9+.-]*:)?//";
	private static final String IPV6 = "\\[[^\\]/?#@]*\\]";

	/**
	 * A login may hold a slash or a hash, and then nothing says for certain
	 * where it ends. So an {@code @} is taken for its end, except behind a host
	 * and a port that is a number: at the start of a part of the path, as in
	 * {@code https://host/@scope}, and anywhere if the host has a dot, as in
	 * Azure's {@code https://pkgs.dev.azure.com/org/_packaging/feed@Local}.
	 */
	private static final Pattern WITHOUT_LOGIN = Pattern.compile(
			"(?s)[^@]*|(?:" + SCHEME + ")?(?:(?:" + IPV6
					+ "|[^/?#@:\\[\\]]+)(?::[0-9]+)?(?:/@?[^/?#@]*)*+(?:[?#][^@]*)?|(?:"
					+ IPV6
					+ "|[^/?#@:\\[\\].]*\\.[^/?#@:\\[\\]]*)(?::[0-9]+)?(?:[/?#].*)?)"
	);

	private static final Pattern USUAL_LOGIN = Pattern
			.compile("^(" + SCHEME + ")?[^/?#]*@");
	private static final Pattern ANY_LOGIN = Pattern
			.compile("(?s)^(" + SCHEME + ")?.*@");

	private static final Pattern FULL = Pattern
			.compile("[A-Za-z][A-Za-z0-9+.-]*://(?![/?#])[!-z~]+");

	private RegistryAddress() {
	}

	/** Also of one {@link #withoutLogin} has been through. */
	public static boolean hasLogin(String url) {
		return !WITHOUT_LOGIN.matcher(url).matches();
	}

	/**
	 * Whether it has a scheme and none of the characters GitHub is known to
	 * refuse. The schema has the same rule.
	 */
	public static boolean isFull(String url) {
		return FULL.matcher(url).matches();
	}

	/** With {@code ***} in place of the login, if there is one. */
	public static String withoutLogin(String url) {
		if (!hasLogin(url)) {
			return url;
		}
		Matcher usual = USUAL_LOGIN.matcher(url);
		return usual.lookingAt() && !hasLogin(url.substring(usual.end()))
				? usual.replaceFirst("$1***@")
				: ANY_LOGIN.matcher(url).replaceFirst("$1***@");
	}

}
