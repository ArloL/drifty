package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.function.Function;

/**
 * What GitHub answered when asked for one setting: its value, or why it does
 * not say. For a setting whose refusal must not end the entity's whole check.
 *
 * @param refusal GitHub's reason, and then there is no {@code value}
 */
public record Reading<T>(
		@Nullable T value,
		@Nullable String refusal
) {

	public static <T> Reading<T> of(T value) {
		return new Reading<>(value, null);
	}

	public static <T> Reading<T> refused(String reason) {
		return new Reading<>(null, reason);
	}

	/** One of the two, whichever GitHub's answer calls for. */
	public <R> R fold(Function<T, R> answered, Function<String, R> refused) {
		return refusal != null ? refused.apply(refusal)
				: answered.apply(
						Objects.requireNonNull(value, "no value, no refusal")
				);
	}

}
