package io.github.arlol.githubcheck;

import java.util.List;

public final class Report {

	private Report() {
	}

	/**
	 * Prints the organizations section only when there are organizations to
	 * print: a run over personal accounts alone should look exactly as it did
	 * before organizations were checked at all, headings included.
	 */
	public static void print(CheckResult result) {
		if (!result.orgs().isEmpty()) {
			System.out.println("=== Organizations ===");
			printEntries(
					result.orgs(),
					"not in desired config",
					"in config but not found on GitHub"
			);
			System.out.println();
			System.out.println("=== Repositories ===");
		}
		printEntries(
				result.repos(),
				"not in desired config",
				"in config but not found in org"
		);
		printSummary(result);
	}

	private static void printEntries(
			List<CheckResult.Entry> entries,
			String unknownSuffix,
			String missingSuffix
	) {
		List<CheckResult.Entry> sorted = entries.stream()
				.sorted((a, b) -> a.name().compareToIgnoreCase(b.name()))
				.toList();

		for (CheckResult.Entry r : sorted) {
			switch (r.status()) {
			case OK -> {
				System.out.printf("[OK]      %s%n", r.name());
				printUnmanaged(r);
				printFixReports(r);
				printUnknownSecrets(r);
			}
			case DRIFT -> {
				System.out.printf("[DRIFT]   %s:%n", r.name());
				printDrift(r);
			}
			case ERROR -> {
				if (r.groupErrors().isEmpty()) {
					System.out
							.printf("[ERROR]   %s: %s%n", r.name(), r.error());
				} else {
					System.out.printf("[ERROR]   %s:%n", r.name());
					printLines(r.groupErrors());
					printDrift(r);
				}
			}
			case UNKNOWN -> System.out
					.printf("[UNKNOWN] %s: %s%n", r.name(), unknownSuffix);
			case MISSING -> System.out
					.printf("[MISSING] %s: %s%n", r.name(), missingSuffix);
			}
		}
	}

	private static void printDrift(CheckResult.Entry r) {
		if (r.fixReports().isEmpty()) {
			printLines(r.diffs());
		} else {
			printFixReports(r);
		}
		if (!r.fixPreview().isEmpty()) {
			System.out.printf(
					"  Would fix: %s%n",
					String.join(", ", r.fixPreview())
			);
		}
		printUnmanaged(r);
		printUnknownSecrets(r);
	}

	private static void printUnknownSecrets(CheckResult.Entry r) {
		if (!r.unknownSecrets().isEmpty()) {
			System.out.printf(
					"  Unknown secret values: %s%n",
					String.join(", ", r.unknownSecrets())
			);
		}
	}

	private static void printLines(List<String> lines) {
		lines.forEach(line -> System.out.printf("            %s%n", line));
	}

	private static void printSummary(CheckResult result) {
		System.out.println();
		System.out.println("=== Summary ===");
		// One counter per status an organization can end a run with; unknown
		// is not one of them, since an org entry exists because the config
		// declared it. With only "checked" and "drifted", an organization
		// GitHub does not have summarised as "Orgs checked: 1 / Orgs drifted:
		// 0" while the detail section above it said [MISSING] and the run
		// exited 1.
		if (!result.orgs().isEmpty()) {
			System.out.printf("Orgs checked:   %d%n", result.orgs().size());
			System.out.printf("Orgs OK:        %d%n", result.orgOkCount());
			System.out.printf("Orgs drifted:   %d%n", result.orgDriftCount());
			System.out.printf("Orgs errored:   %d%n", result.orgErrorCount());
			System.out.printf("Orgs missing:   %d%n", result.orgMissingCount());
		}
		System.out.printf("Repos checked:  %d%n", result.repos().size());
		System.out.printf("OK:             %d%n", result.okCount());
		System.out.printf("Drifted:        %d%n", result.driftCount());
		System.out.printf("Errored:        %d%n", result.errorCount());
		System.out.printf("Unknown:        %d%n", result.unknownCount());
		System.out.printf("Missing:        %d%n", result.missingCount());
		if (result.unknownSecretCount() > 0) {
			System.out.printf(
					"Unknown secret values: %d%n",
					result.unknownSecretCount()
			);
		}

		List<String> failures = result.fixFailures();
		if (!failures.isEmpty()) {
			System.out.println();
			System.out.printf("=== Failed fixes (%d) ===%n", failures.size());
			failures.forEach(f -> System.out.printf("  %s%n", f));
		}
	}

	/**
	 * Names the groups, not their values: an unmanaged group's actual values
	 * were never fetched, and fetching them to print would undo the point of
	 * declaring it unmanaged.
	 */
	private static void printUnmanaged(CheckResult.Entry r) {
		if (!r.unmanaged().isEmpty()) {
			System.out.printf(
					"  Unmanaged: %s%n",
					String.join(", ", r.unmanaged())
			);
		}
	}

	private static void printFixReports(CheckResult.Entry r) {
		r.fixReports()
				.forEach(
						report -> System.out
								.printf("            %s%n", report.message())
				);
	}

}
