package io.github.arlol.githubcheck;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.ReadRefusedException;
import io.github.arlol.githubcheck.client.UnreadableAnswerException;

/**
 * What a checker does when one group's read fails.
 * <p>
 * {@link #checking} is for a check or fix run. It rethrows, so a 403 on a group
 * every check compares ends the entry with an ERROR. An answer drifty cannot
 * read costs its group alone: the failure is recorded, and the checker must
 * neither compare nor write the group. A refused read costs its group alone too
 * where the config had to declare it to be read: see {@link #readDeclared}.
 * {@link #STRICT} rethrows both.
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

		static List<Failure> sorted(List<Failure> failures) {
			// The copy is taken under a synchronized list's own lock.
			return List.copyOf(failures)
					.stream()
					.sorted(
							Comparator.comparing(Failure::group)
									.thenComparing(Failure::reason)
					)
					.toList();
		}

	}

	<T extends @Nullable Object> T read(
			Enum<?> group,
			Supplier<T> read,
			T fallback
	);

	/**
	 * The read of a group that is compared only when declared. If GitHub
	 * refuses it, that is an answer too: a check records it under
	 * {@link #refused} and goes on. Everybody else gets what {@link #read}
	 * does.
	 */
	default <T extends @Nullable Object> T readDeclared(
			Enum<?> group,
			Supplier<T> read,
			T fallback
	) {
		return read(group, read, fallback);
	}

	/**
	 * Likewise for a part of a group, whose refusal only a check gets as a
	 * value. For everybody else it stays a failure of the group.
	 */
	default <T> Reading<T> reading(Supplier<T> read) {
		return Reading.of(read.get());
	}

	/**
	 * GitHub's reasons for refusing what {@link #readDeclared} asked, by the
	 * group's name. Nothing may be compared or written there, nor taken for
	 * absent by another group.
	 */
	default Map<String, String> refused() {
		return Map.of();
	}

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

	/** The reasons of the {@link #failures}, by the group's name. */
	default Map<String, String> byGroup() {
		return failures().stream()
				.collect(
						Collectors.groupingBy(
								Failure::group,
								Collectors.mapping(
										failure -> String
												.valueOf(failure.reason()),
										Collectors.joining("; ")
								)
						)
				);
	}

	FetchFailures STRICT = new Strict();

	static FetchFailures checking() {
		return new Checking();
	}

	static FetchFailures collecting() {
		return new Collecting();
	}

	sealed class Strict implements FetchFailures {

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
	 * As {@link Strict}, but for an answer drifty cannot read and a refusal of
	 * what had to be declared.
	 */
	final class Checking extends Strict {

		private final List<Failure> failures = Collections
				.synchronizedList(new ArrayList<>());
		private final Map<String, String> refused = new ConcurrentHashMap<>();

		@Override
		public <T extends @Nullable Object> T readDeclared(
				Enum<?> group,
				Supplier<T> read,
				T fallback
		) {
			try {
				return read(group, read, fallback);
			} catch (ReadRefusedException e) {
				refused.put(group.toString(), String.valueOf(e.getMessage()));
				return fallback;
			}
		}

		@Override
		public <T> Reading<T> reading(Supplier<T> read) {
			try {
				return Reading.of(read.get());
			} catch (ReadRefusedException e) {
				return Reading.refused(String.valueOf(e.getMessage()));
			}
		}

		@Override
		public Map<String, String> refused() {
			return Map.copyOf(refused);
		}

		@Override
		public <T extends @Nullable Object> T read(
				Enum<?> group,
				Supplier<T> read,
				T fallback
		) {
			try {
				return read.get();
			} catch (UnreadableAnswerException e) {
				failures.add(new Failure(group.toString(), e.getMessage()));
				return fallback;
			}
		}

		@Override
		public List<Failure> failures() {
			return Failure.sorted(failures);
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
			return Failure.sorted(failures);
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
