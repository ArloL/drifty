package io.github.arlol.githubcheck.actual;

import java.util.Locale;

/**
 * A label on GitHub. Its name is its identity, whatever its case.
 *
 * @param color       as {@link #color} writes it
 * @param description empty when there is none
 */
public record ActualLabel(
		String name,
		String color,
		String description,
		boolean archived
) {

	/** One spelling per colour: lower case, without {@code #}. */
	public static String color(String hex) {
		return (hex.startsWith("#") ? hex.substring(1) : hex)
				.toLowerCase(Locale.ROOT);
	}

}
