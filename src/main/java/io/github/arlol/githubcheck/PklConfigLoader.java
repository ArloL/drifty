package io.github.arlol.githubcheck;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.pkl.config.java.Config;
import org.pkl.config.java.ConfigEvaluator;
import org.pkl.core.Composite;
import org.pkl.core.ModuleSource;
import org.pkl.core.PklException;

import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Reads a config file into {@link DriftyConfig}.
 * <p>
 * Both account mappings are walked key by key instead of being mapped in one
 * {@code as(Map...)} call, because neither map type Pkl's mapper would use
 * works here. Asked for a {@code Map}, it instantiates a {@code HashMap}, which
 * loses the order the config declares accounts in — the order the progress
 * lines and the missing-secrets list are printed in. Asked for a
 * {@code LinkedHashMap}, it fails outright in the native image:
 * {@code PMapToMap} instantiates the raw target class reflectively, and
 * {@code LinkedHashMap} is not one of the collection types the
 * pkl-config-java-native metadata registers, so the lookup comes back empty and
 * the mapper reports "no conversion was found" instead of loading the config.
 * Building the map here needs no metadata beyond the record types themselves,
 * and keeps the declaration order Pkl evaluated the mapping in.
 */
public final class PklConfigLoader {

	private static final String NOT_SHOWN = "(not shown)";

	/**
	 * A character of a key. Windows turns a slash of an import into a
	 * backslash, and Pkl's bug report has the error encoded for a URL too.
	 */
	private static final String BASE64 = "(?:[A-Za-z0-9+/\\\\]|%2[BF])";

	/**
	 * A folder or file name: a single case, or words with a capital each, with
	 * a number or an acronym before them, or after. A run of 40 random
	 * characters is made of these once in 45,000 times, a key's line of 64 once
	 * in 60 million. A hash longer than Git's may be a key.
	 */
	private static final String PATH_SEGMENT = "(?:(?:[a-z0-9]{1,40}+"
			+ "|[A-Z0-9]{1,40}+|[0-9]*+[A-Z]*+(?:[A-Z]?[a-z]++)++[A-Z0-9]*+)"
			+ "(?![A-Za-z0-9+]|%2B))";

	/**
	 * What an error may show although it has a long run of Base64 characters:
	 * the place of the error, a path, a pinned action, and the name of a
	 * setting. A path counts only as a whole run, since a key may be glued to
	 * one. Pkl has read the file it names as a place, so that is no key. The
	 * bracket behind it tells it from a name with a line break in it. Schemes
	 * have a maximum length, or a long run without a colon would be read again
	 * from each of its characters.
	 */
	private static final String HARMLESS = "\\((?<=^at [^\\r\\n]{1,150}\\()"
			+ "[a-z][a-z0-9+.-]{0,30}:/[^\\s\"]*+(?<=\\))$" + "|(?:"
			+ PATH_SEGMENT + "?(?:[/\\\\]|%2F))++" + PATH_SEGMENT + "?+(?!"
			+ BASE64 + "|=|%3D)" + "|@[0-9a-f]{40}\\b"
			+ "|\\b[A-Za-z][a-z]+(?:[A-Z][a-z]+)++\\b(?!" + BASE64 + "|=|%3D)";

	/**
	 * An error quotes the line of the config it is about, and that may have a
	 * private key pasted by mistake. It is known by its shape, because the
	 * mistake may be in the name of the property too: a header, or 40 Base64
	 * characters in a row, which is fewer than the shortest key has. The rest
	 * of the line goes with it, and so do the lines below that are nothing but
	 * Base64, since the last one of a key can be short, and Java puts a colon
	 * after a path. A quoted line that is nothing else is taken for that last
	 * one.
	 */
	private static final Pattern PASTED_KEY = Pattern.compile(
			"(?<harmless>" + HARMLESS + ")"
					+ "|(?<before>\\bkey[ \\t]*=[ \\t]*)\\S[^\\r\\n]*"
					+ "|-----BEGIN[^|]*?-----END[^\\r\\n\"]*"
					+ "|(?:-----BEGIN|PuTTY-User-Key-File|" + BASE64
					+ "{40}+)[^\\r\\n]*(?:\\R(?!\\w+Exception:)" + BASE64
					+ "++={0,2}+(?=[\"\\r\\n:]|\\z))*+"
					+ "|(?<line>^\\d+ \\| *)" + BASE64
					+ "++={0,2}+(?=[\\s\";}]*$)",
			Pattern.MULTILINE
	);

	/**
	 * What Pkl could not make sense of, where that is no word. A key without
	 * quotes is read as code, and the error names a part of it.
	 */
	private static final Pattern NAMED_PART = Pattern.compile(
			"(?<=`)(?![A-Za-z]?[a-z]*(?:[A-Z][a-z]+)*+[0-9]*`)"
					+ "([A-Za-z0-9+/]+={0,2})(?=`)"
	);

	/** A line that has the address of a registry, in an error about another. */
	private static final Pattern LOGIN_IN_URL = Pattern.compile(
			"((?<=//)|(?<=\")(?=[^/?#\\s\"]*:))[^/?#\\s\"]+(?=@)"
					+ "|(?<=//)[^/?#\\s\":]*:(?![0-9]*[/?#])[^\\s\"]*(?=@)"
	);

	/**
	 * The schema refuses the address of a registry that has a login in it or is
	 * none. The line of the config that Pkl quotes may spell it in any way,
	 * such as with an escape.
	 */
	private static final Pattern REFUSED_ADDRESS = Pattern
			.compile("The url of private registry \".*\" (?:has a|is no) ");
	private static final Pattern QUOTED_LINE = Pattern
			.compile("(?m)(?<=^\\d{1,9} \\| ).*$");

	private PklConfigLoader() {
	}

	public static DriftyConfig load(Path pklFile) throws IOException {
		try (var evaluator = BundledSchema.evaluatorBuilder().build()) {
			return load(pklFile, evaluator);
		}
	}

	/** For a config that is no file yet. */
	static DriftyConfig loadText(String text) {
		try (var evaluator = BundledSchema.evaluatorBuilder().build()) {
			return load(ModuleSource.text(text), evaluator);
		}
	}

	static DriftyConfig load(Path pklFile, ConfigEvaluator evaluator) {
		return load(ModuleSource.path(pklFile), evaluator);
	}

	private static DriftyConfig load(
			ModuleSource source,
			ConfigEvaluator evaluator
	) {
		try {
			var root = evaluator.evaluate(source);
			return new DriftyConfig(
					byLogin(
							root.get("organizations"),
							Drifty.Organization.class
					),
					byLogin(root.get("users"), Drifty.User.class),
					unknownSecrets(root)
			);
		} catch (RuntimeException e) {
			throw withoutKeys(e);
		}
	}

	/** Empty for a config pinned to a schema from before the list. */
	private static Set<String> unknownSecrets(Config root) {
		var unknown = new LinkedHashSet<String>();
		if (root.getRawValue() instanceof Composite module
				&& module.hasProperty("unknownSecrets")
				&& module.getProperty(
						"unknownSecrets"
				) instanceof Collection<?> keys) {
			keys.forEach(key -> unknown.add(String.valueOf(key)));
		}
		return unknown;
	}

	static PklException withoutKeys(RuntimeException e) {
		for (Throwable t = e; t != null; t = t.getCause()) {
			String message = Objects.requireNonNullElse(t.getMessage(), "");
			if (!withoutKeys(message).equals(message)) {
				// Without a cause, which would print the message as it was.
				return new PklException(
						withoutKeys(
								Objects.requireNonNullElse(e.getMessage(), "")
						)
				);
			}
		}
		return e instanceof PklException shown ? shown : new PklException(e);
	}

	private static String withoutKeys(String message) {
		var taken = new StringBuilder();
		String clean = PASTED_KEY.matcher(message).replaceAll(match -> {
			String kept = match.group("harmless");
			if (kept == null) {
				taken.append(match.group()).append('\n');
				kept = Objects.requireNonNullElse(match.group("before"), "")
						+ Objects.requireNonNullElse(match.group("line"), "")
						+ NOT_SHOWN;
			}
			return Matcher.quoteReplacement(kept);
		});
		if (REFUSED_ADDRESS.matcher(clean).find()) {
			clean = QUOTED_LINE.matcher(clean).replaceAll(NOT_SHOWN);
		}
		clean = LOGIN_IN_URL.matcher(clean).replaceAll(NOT_SHOWN);
		return NAMED_PART.matcher(clean)
				.replaceAll(
						match -> taken.indexOf(match.group()) < 0
								? Matcher.quoteReplacement(match.group())
								: NOT_SHOWN
				);
	}

	/**
	 * The accounts of one block, keyed by login.
	 * <p>
	 * The key is read back out and handed to {@link Config#get}, and the
	 * {@code requireNonNull} is what says it cannot be null: the schema types
	 * both blocks {@code Mapping<String, …>}, so a key that reached here null
	 * would be a Pkl mapping with a null key, which the language has no way to
	 * write. NullAway cannot see that — the raw value arrives as
	 * {@code Map<?, ?>}, whose key type it reads as {@code @Nullable Object}
	 * under JSpecify's rules for an unbounded wildcard, and the cast carries
	 * that through.
	 */
	private static <T> Map<String, T> byLogin(Config accounts, Class<T> type) {
		var byLogin = new LinkedHashMap<String, T>();
		for (Object login : ((Map<?, ?>) accounts.getRawValue()).keySet()) {
			String key = Objects.requireNonNull(
					(String) login,
					"a Pkl mapping has no null keys, and the schema types both"
							+ " account blocks Mapping<String, …>"
			);
			byLogin.put(key, accounts.get(key).as(type));
		}
		return byLogin;
	}

}
