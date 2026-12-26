package io.github.arlol.githubcheck;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.function.Supplier;

import io.github.arlol.githubcheck.client.GitHubApiException;

/**
 * What a checker does when one group's read fails.
 * <p>
 * {@link #STRICT} rethrows, which is how a check or fix run behaves and has
 * always behaved: a 403 on any group ends the entry with an ERROR, because a
 * comparison against half the state would report drift that is not there.
 * <p>
 * An export wants the opposite. A token without {@code admin:org} should still
 * produce a file, with a comment where the unreadable group would have been —
 * so {@link #collecting} records the failure, hands back the empty value, and
 * the exporter turns each record into a note.
 */
public sealed interface FetchFailures {

	/**
	 * @param group  the drift group whose read failed, as the config names it
	 * @param reason the failure's first line. {@code GitHubApiException}
	 *               carries the whole response body, and a JSON blob does not
	 *               belong in a config file.
	 * @param partly whether the rest of the group was read, and a check of an
	 *               export that holds only the rest would find drift
	 * @param optIn  whether all that is missing is compared only when declared,
	 *               in a group that compares other things always
	 */
	record Failure(
			String group,
			@Nullable String reason,
			boolean partly,
			boolean optIn
	) {

		public Failure(String group, @Nullable String reason) {
			this(group, reason, false);
		}

		public Failure(String group, @Nullable String reason, boolean partly) {
			this(group, reason, partly, false);
		}

	}

	<T extends @Nullable Object> T read(
			Enum<?> group,
			Supplier<T> read,
			T fallback
	);

	/**
	 * The part of a group's read that is compared only when declared. An export
	 * gets {@code null} for one that failed, leaves it out and keeps the rest.
	 *
	 * @param what the field of the config
	 */
	<T> @Nullable T readOptIn(Enum<?> group, String what, Supplier<T> read);

	/**
	 * A read that succeeded and still left part of the group unread. An export
	 * leaves the group unmanaged, as for one that threw; a check carries on,
	 * since the drift group reports the gap itself.
	 */
	void incomplete(Enum<?> group, String reason);

	/**
	 * A value of a setting compared only when declared, which the config may
	 * have no spelling for. An export gets {@code null} for such a value and
	 * leaves it out; a check gets it as it is, an ordinary difference.
	 */
	@Nullable
	String declarable(
			Enum<?> group,
			String what,
			List<?> known,
			@Nullable String value
	);

	/**
	 * Likewise for a setting that is declared whole.
	 *
	 * @param reason why the config cannot declare it, or null where it can
	 */
	<T> @Nullable T declarable(Enum<?> group, T value, @Nullable String reason);

	List<Failure> failures();

	FetchFailures STRICT = new Strict();

	static FetchFailures collecting() {
		return new Collecting();
	}

	final class Strict implements FetchFailures {

		@Override
		public <T extends @Nullable Object> T read(
				Enum<?> group,
				Supplier<T> read,
				T fallback
		) {
			return read.get();
		}

		@Override
		public <T> @Nullable T readOptIn(
				Enum<?> group,
				String what,
				Supplier<T> read
		) {
			return read.get();
		}

		@Override
		public void incomplete(Enum<?> group, String reason) {
			// The drift group reports it.
		}

		@Override
		public @Nullable String declarable(
				Enum<?> group,
				String what,
				List<?> known,
				@Nullable String value
		) {
			return value;
		}

		@Override
		public <T> @Nullable T declarable(
				Enum<?> group,
				T value,
				@Nullable String reason
		) {
			return value;
		}

		@Override
		public List<Failure> failures() {
			return List.of();
		}

	}

	/**
	 * Collects rather than rethrows — and does so from several threads at once,
	 * because {@code RepositoryChecker.fetchState} issues one repository's
	 * group reads in parallel. Two things follow from that, and both are
	 * load-bearing: the list is synchronized, and {@link #failures()} orders
	 * what it hands back instead of returning arrival order. An export of an
	 * unchanged account has to produce the identical file twice running, and
	 * arrival order is whichever 403 came back first.
	 */
	final class Collecting implements FetchFailures {

		private final List<Failure> failures = Collections
				.synchronizedList(new ArrayList<>());

		@Override
		public <T extends @Nullable Object> T read(
				Enum<?> group,
				Supplier<T> read,
				T fallback
		) {
			try {
				return read.get();
			} catch (GitHubApiException e) {
				failures.add(
						new Failure(group.toString(), firstLine(e.getMessage()))
				);
				return fallback;
			}
		}

		@Override
		public <T> @Nullable T readOptIn(
				Enum<?> group,
				String what,
				Supplier<T> read
		) {
			try {
				return read.get();
			} catch (GitHubApiException e) {
				failures.add(
						new Failure(
								group.toString(),
								"left out " + what + ": "
										+ firstLine(e.getMessage()),
								false,
								true
						)
				);
				return null;
			}
		}

		@Override
		public void incomplete(Enum<?> group, String reason) {
			failures.add(new Failure(group.toString(), reason, true));
		}

		@Override
		public @Nullable String declarable(
				Enum<?> group,
				String what,
				List<?> known,
				@Nullable String value
		) {
			if (value == null || known.stream()
					.map(Object::toString)
					.anyMatch(value::equals)) {
				return value;
			}
			return declarable(
					group,
					value,
					"drifty does not know the " + what + " " + value
			);
		}

		@Override
		public <T> @Nullable T declarable(
				Enum<?> group,
				T value,
				@Nullable String reason
		) {
			if (reason == null) {
				return value;
			}
			failures.add(new Failure(group.toString(), reason));
			return null;
		}

		@Override
		public List<Failure> failures() {
			synchronized (failures) {
				return failures.stream()
						.sorted(
								Comparator.comparing(Failure::group)
										.thenComparing(Failure::reason)
						)
						.toList();
			}
		}

		/**
		 * Package-visible so {@code ExportRunner} shares this rather than
		 * repeating it for the one failure this class does not wrap: a
		 * repository's own details request, which {@code fetchState} never
		 * routes through {@link #read}.
		 */
		static @Nullable String firstLine(@Nullable String message) {
			if (message == null) {
				return "read failed";
			}
			String line = message.lines().findFirst().orElse(message);
			int body = line.indexOf(": {");
			return body < 0 ? line : line.substring(0, body);
		}

	}

}
