package io.github.arlol.githubcheck.client;

import java.util.regex.Pattern;

/**
 * Tells a pattern from a branch name. A classic protection rule is keyed on
 * either, and REST addresses only the second.
 */
public final class BranchPattern {

	private BranchPattern() {
	}

	/**
	 * Git allows none of these in a branch name, so a rule containing one is
	 * for a pattern even while it matches nothing.
	 */
	public static boolean isPattern(String rule) {
		return rule.chars().anyMatch(c -> "*?[\\".indexOf(c) >= 0);
	}

	/**
	 * Whether a rule for {@code pattern} covers {@code branch}. GitHub matches
	 * with Ruby's {@code File.fnmatch} and {@code FNM_PATHNAME}: nothing but
	 * {@code **}{@code /} crosses a slash, and braces are ordinary characters.
	 * The workflow paths of an Actions policy work the same (tried on
	 * 2026-12-26).
	 */
	public static boolean matches(String pattern, String branch) {
		int[] p = pattern.codePoints().toArray();
		var regex = new StringBuilder();
		for (int i = 0; i < p.length; i++) {
			switch (p[i]) {
			case '*' -> {
				boolean directories = (i == 0 || p[i - 1] == '/')
						&& i + 2 < p.length && p[i + 1] == '*'
						&& p[i + 2] == '/';
				regex.append(directories ? "(?:[^/]+/)*" : "[^/]*");
				i += directories ? 2 : 0;
			}
			case '?' -> regex.append("[^/]");
			case '[' -> {
				i = appendSet(p, i + 1, regex);
				if (i == p.length) {
					return false;
				}
			}
			default -> {
				if (p[i] == '\\' && i + 1 < p.length) {
					i++;
				}
				appendLiteral(p[i], regex);
			}
			}
		}
		return Pattern.compile(regex.toString(), Pattern.DOTALL)
				.matcher(branch)
				.matches();
	}

	/**
	 * @return the index of the closing bracket, or the pattern's length when
	 *         there is none, which matches nothing
	 */
	private static int appendSet(int[] p, int start, StringBuilder regex) {
		int i = start;
		boolean negated = i < p.length && (p[i] == '!' || p[i] == '^');
		if (negated) {
			i++;
		}
		var members = new StringBuilder();
		while (i < p.length && p[i] != ']') {
			i = escaped(p, i);
			int from = p[i];
			int to = from;
			if (i + 2 < p.length && p[i + 1] == '-' && p[i + 2] != ']') {
				i = escaped(p, i + 2);
				to = p[i];
			}
			if (from <= to) {
				appendLiteral(from, members);
				members.append('-');
				appendLiteral(to, members);
			}
			i++;
		}
		if (members.isEmpty()) {
			regex.append(negated ? "[^/]" : "(?!)");
		} else {
			regex.append("(?!/)[")
					.append(negated ? "^" : "")
					.append(members)
					.append(']');
		}
		return i;
	}

	private static int escaped(int[] p, int i) {
		return p[i] == '\\' && i + 1 < p.length ? i + 1 : i;
	}

	private static void appendLiteral(int codePoint, StringBuilder regex) {
		regex.append("\\x{").append(Integer.toHexString(codePoint)).append('}');
	}

}
