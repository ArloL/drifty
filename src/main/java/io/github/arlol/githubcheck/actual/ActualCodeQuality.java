package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

/**
 * GitHub Code Quality on a repository. Each text is in the config's spelling,
 * or GitHub's own where the config has none; an export has null for those.
 *
 * @param state       {@link #ON}, {@link #OFF}, or one drifty does not know
 * @param unavailable why the repository cannot have it, or null
 */
public record ActualCodeQuality(
		String state,
		@Nullable String runnerType,
		@Nullable String runnerLabel,
		@Nullable String aiFindings,
		@Nullable String unavailable
) {

	public static final String ON = "configured";
	public static final String OFF = "not-configured";

	public static ActualCodeQuality unavailable(String reason) {
		return new ActualCodeQuality(OFF, null, null, null, reason);
	}

	public boolean on() {
		return ON.equals(state);
	}

	public boolean knownState() {
		return ON.equals(state) || OFF.equals(state);
	}

}
