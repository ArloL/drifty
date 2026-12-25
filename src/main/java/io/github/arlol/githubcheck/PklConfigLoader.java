package io.github.arlol.githubcheck;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

import org.pkl.config.java.Config;
import org.pkl.config.java.ConfigEvaluator;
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

	/**
	 * An error quotes the line of the config it is about, and a deploy key
	 * declared on one line may be a private key pasted by mistake.
	 */
	private static final Pattern QUOTED_KEY = Pattern
			.compile("(\\bkey\\s*=\\s*)\\S[^\\r\\n]*|-----BEGIN[^\\r\\n]*");

	private PklConfigLoader() {
	}

	public static DriftyConfig load(Path pklFile) throws IOException {
		try (var evaluator = BundledSchema.evaluatorBuilder().build()) {
			return load(pklFile, evaluator);
		}
	}

	static DriftyConfig load(Path pklFile, ConfigEvaluator evaluator) {
		try {
			var root = evaluator.evaluate(ModuleSource.path(pklFile));
			return new DriftyConfig(
					byLogin(
							root.get("organizations"),
							Drifty.Organization.class
					),
					byLogin(root.get("users"), Drifty.User.class)
			);
		} catch (PklException e) {
			throw withoutKeys(e);
		}
	}

	private static PklException withoutKeys(PklException e) {
		String message = Objects.requireNonNullElse(e.getMessage(), "");
		String clean = QUOTED_KEY.matcher(message).replaceAll("$1(not shown)");
		// Without a cause, which would print the message as it was.
		return clean.equals(message) ? e : new PklException(clean);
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
