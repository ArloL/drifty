package io.github.arlol.githubcheck;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.stream.Stream;

public record CheckResult(
		List<Entry> orgs,
		List<Entry> repos
) {

	public CheckResult {
		orgs = List.copyOf(orgs);
		repos = List.copyOf(repos);
	}

	public static CheckResult ofRepos(List<Entry> repos) {
		return new CheckResult(List.of(), repos);
	}

	/** What became of one setting in a {@code --fix} run. */
	public enum Outcome {

		FIXED,
		/** Refused, without effect, or held back by something that was. */
		FAILED,
		/**
		 * GitHub does not offer the setting here or does not show it to the
		 * token, which only another config, plan or token can change.
		 */
		UNAVAILABLE,
		/** drifty decided to send nothing, and nothing went wrong. */
		LEFT_ALONE;

		private String label() {
			return name().replace('_', ' ');
		}

	}

	/**
	 * The outcome of one fix, as SPEC.md's per-setting output.
	 *
	 * @param path   the drift path the fix covered
	 * @param reason why it is not fixed; when it is, what it took away or a
	 *               value was before, or {@code null}
	 */
	public record FixReport(
			String path,
			Outcome outcome,
			@Nullable String reason
	) {

		public FixReport(String path, boolean fixed, @Nullable String reason) {
			this(path, fixed ? Outcome.FIXED : Outcome.FAILED, reason);
		}

		public boolean fixed() {
			return outcome == Outcome.FIXED;
		}

		public boolean unavailable() {
			return outcome == Outcome.UNAVAILABLE;
		}

		public String message() {
			return path + ": " + outcome.label()
					+ (fixed() && reason == null ? "" : " (" + reason + ")");
		}

	}

	/**
	 * @param unmanaged      the drift groups this entry leaves alone, named but
	 *                       not valued: their actual values were never fetched,
	 *                       so there is nothing to print for them
	 * @param error          why nothing was compared, or null
	 * @param groupErrors    why single groups were not, while the others were
	 * @param unknownSecrets the keys of the secrets nobody has the value of
	 */
	public record Entry(
			String name,
			Status status,
			List<String> diffs,
			List<String> fixPreview,
			List<FixReport> fixReports,
			@Nullable String error,
			List<String> unmanaged,
			List<String> groupErrors,
			List<String> unknownSecrets
	) {

		public Entry {
			unknownSecrets = List.copyOf(unknownSecrets);
			diffs = List.copyOf(diffs);
			fixPreview = List.copyOf(fixPreview);
			fixReports = List.copyOf(fixReports);
			unmanaged = List.copyOf(unmanaged);
			groupErrors = List.copyOf(groupErrors);
		}

		/** This entry as an error, if there are any, with all it has. */
		public Entry withGroupErrors(List<String> errors) {
			return errors.isEmpty() ? this
					: new Entry(
							name,
							Status.ERROR,
							diffs,
							fixPreview,
							fixReports,
							null,
							unmanaged,
							errors,
							unknownSecrets
					);
		}

		public Entry withUnknownSecrets(List<String> keys) {
			return new Entry(
					name,
					status,
					diffs,
					fixPreview,
					fixReports,
					error,
					unmanaged,
					groupErrors,
					keys
			);
		}

		public Entry withName(String other) {
			return new Entry(
					other,
					status,
					diffs,
					fixPreview,
					fixReports,
					error,
					unmanaged,
					groupErrors,
					unknownSecrets
			);
		}

		public static Entry ok(String name) {
			return ok(name, List.of());
		}

		public static Entry ok(String name, List<String> unmanaged) {
			return new Entry(
					name,
					Status.OK,
					List.of(),
					List.of(),
					List.of(),
					null,
					unmanaged,
					List.of(),
					List.of()
			);
		}

		public static Entry drift(String name, List<String> diffs) {
			return drift(name, diffs, List.of());
		}

		public static Entry drift(
				String name,
				List<String> diffs,
				List<String> fixPreview
		) {
			return drift(name, diffs, fixPreview, List.of());
		}

		public static Entry drift(
				String name,
				List<String> diffs,
				List<String> fixPreview,
				List<String> unmanaged
		) {
			return new Entry(
					name,
					Status.DRIFT,
					diffs,
					fixPreview,
					List.of(),
					null,
					unmanaged,
					List.of(),
					List.of()
			);
		}

		/**
		 * The result of a {@code --fix} run: OK when nothing was left unfixed,
		 * DRIFT otherwise, carrying a line per setting either way.
		 * <p>
		 * No unmanaged list: a fix run prints what it applied, and naming the
		 * groups it never touched says nothing about that.
		 */
		public static Entry fixed(
				String name,
				List<String> remainingDiffs,
				List<FixReport> fixReports
		) {
			return new Entry(
					name,
					remainingDiffs.isEmpty() ? Status.OK : Status.DRIFT,
					remainingDiffs,
					List.of(),
					fixReports,
					null,
					List.of(),
					List.of(),
					List.of()
			);
		}

		public static Entry error(String name, @Nullable String error) {
			return new Entry(
					name,
					Status.ERROR,
					List.of(),
					List.of(),
					List.of(),
					error,
					List.of(),
					List.of(),
					List.of()
			);
		}

		public static Entry unknown(String name) {
			return new Entry(
					name,
					Status.UNKNOWN,
					List.of(),
					List.of(),
					List.of(),
					null,
					List.of(),
					List.of(),
					List.of()
			);
		}

		public static Entry missing(String name) {
			return new Entry(
					name,
					Status.MISSING,
					List.of(),
					List.of(),
					List.of(),
					null,
					List.of(),
					List.of(),
					List.of()
			);
		}

	}

	public enum Status {
		OK, DRIFT, ERROR, UNKNOWN, MISSING
	}

	private Stream<Entry> all() {
		return Stream.concat(orgs.stream(), repos.stream());
	}

	public long okCount() {
		return repos.stream().filter(r -> r.status() == Status.OK).count();
	}

	public long orgOkCount() {
		return orgs.stream().filter(r -> r.status() == Status.OK).count();
	}

	public long driftCount() {
		return repos.stream().filter(r -> r.status() == Status.DRIFT).count();
	}

	public long orgDriftCount() {
		return orgs.stream().filter(r -> r.status() == Status.DRIFT).count();
	}

	public long errorCount() {
		return repos.stream().filter(r -> r.status() == Status.ERROR).count();
	}

	public long orgErrorCount() {
		return orgs.stream().filter(r -> r.status() == Status.ERROR).count();
	}

	public long unknownCount() {
		return repos.stream().filter(r -> r.status() == Status.UNKNOWN).count();
	}

	public long missingCount() {
		return repos.stream().filter(r -> r.status() == Status.MISSING).count();
	}

	public long orgMissingCount() {
		return orgs.stream().filter(r -> r.status() == Status.MISSING).count();
	}

	public long unknownSecretCount() {
		return all().mapToLong(entry -> entry.unknownSecrets().size()).sum();
	}

	public boolean hasDrift() {
		return all().anyMatch(
				entry -> entry.status() == Status.DRIFT
						|| entry.status() == Status.ERROR
						|| entry.status() == Status.MISSING
		);
	}

	/**
	 * Every failed fix across all organizations and repositories, for the
	 * end-of-run summary SPEC.md requires. What is unavailable or left alone is
	 * not one: another run with the same config, plan and token gets no
	 * further.
	 */
	public List<String> fixFailures() {
		return all()
				.flatMap(
						entry -> entry.fixReports()
								.stream()
								.filter(
										report -> report
												.outcome() == Outcome.FAILED
								)
								.map(
										report -> entry.name() + ": "
												+ report.message()
								)
				)
				.toList();
	}

}
