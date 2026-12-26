package io.github.arlol.githubcheck.drift;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.github.arlol.githubcheck.actual.ActualActionsPolicy;

class PullRequestTargetBlockTest {

	private static final String FOLDER = ".github/workflows/";
	private static final String OTHERS = FOLDER + "<any other>";
	private static final List<String> NAMED = List
			.of(FOLDER + "a.yaml", FOLDER + "ab.yaml", FOLDER + "abc.yml");

	private static final String PUSH = "push";
	private static final String TARGET = "pull_request_target";

	/** What GitHub was seen to block by each path (2026-12-26). */
	@ParameterizedTest
	@CsvSource(
			delimiter = '|',
			value = { "*|", "**|", ".github/*|", ".github/**|", "a.yaml|",
					"**/*|a.yaml ab.yaml abc.yml <any other>",
					".github/**/*|a.yaml ab.yaml abc.yml <any other>",
					".github/workflows/*|a.yaml ab.yaml abc.yml <any other>",
					".github/workflows/**|a.yaml ab.yaml abc.yml <any other>",
					"**/a.yaml|a.yaml", ".github/workflows/a?.yaml|ab.yaml",
					".github/workflows/a*.yaml|a.yaml ab.yaml",
					".github/workflows/?.yaml|a.yaml",
					".github/workflows/[a]b.yaml|ab.yaml",
					".github/workflows/{a,ab}.yaml|",
					".github/workflows/A.yaml|" }
	)
	void aPathCoversWhatGitHubMatches(String path, String blocked) {
		var names = policy(NAMED, List.of(), TARGET);
		var strict = policy(List.of(path), List.of(), PUSH);
		var block = block(List.of(), names, strict);

		var open = block.open(List.of(names));
		open.removeAll(block.open(List.of(names, strict)));

		assertThat(open)
				.filteredOn(
						workflow -> NAMED.contains(workflow)
								|| workflow.equals(OTHERS)
				)
				.containsExactlyInAnyOrderElementsOf(
						blocked == null ? List.of()
								: List.of(blocked.split(" (?!other)"))
										.stream()
										.map(FOLDER::concat)
										.toList()
				);
	}

	/** Each leaves some workflow out that the other path matches. */
	@ParameterizedTest
	@CsvSource(
		{ "[!a]*, *b.yaml", "?, *", "*a*, [ab].yaml", "*o*, c*",
				"[!a]*, x.yaml" }
	)
	void whatMayMissAWorkflowIsNoBlock(String strict, String named) {
		var wide = policy(List.of(FOLDER + named), List.of(), TARGET);
		var narrow = policy(List.of(FOLDER + strict), List.of(), PUSH);

		assertThat(block(List.of(), wide, narrow).open(List.of(wide, narrow)))
				.contains(named.equals("x.yaml") ? OTHERS : FOLDER + named);
	}

	@Test
	void anExcludedPathIsLeftOpen() {
		var strict = policy(List.of(), List.of("**/a*.yaml"), PUSH);

		assertThat(block(List.of(), strict).open(List.of(strict)))
				.containsExactly(FOLDER + "a*.yaml");
	}

	@Test
	void whatWasOpenBeforeIsNotOpened() {
		var open = policy(NAMED, List.of(), TARGET);
		var block = block(List.of(), open);

		assertThat(block.opens(List.of(open), List.of(open))).isEmpty();
		assertThat(block.opens(List.of(), List.of(open)))
				.containsExactlyInAnyOrder(
						NAMED.get(0),
						NAMED.get(1),
						NAMED.get(2),
						OTHERS
				);
	}

	/** GitHub starts a workflow only if every policy for it allows that. */
	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	void anEventIsWantedOnlyWhereEveryPolicyAllowsIt(boolean strictFirst) {
		var strict = policy(List.of(), List.of(), PUSH);
		var generous = policy(NAMED.subList(0, 1), List.of(), TARGET);
		var block = block(
				strictFirst ? List.of(strict, generous)
						: List.of(generous, strict)
		);

		assertThat(block.opens(List.of(), List.of(generous)))
				.containsExactlyInAnyOrder(NAMED.getFirst(), OTHERS);
		assertThat(block(List.of(generous)).opens(List.of(), List.of(generous)))
				.containsExactly(OTHERS);
	}

	private static PullRequestTargetBlock block(
			List<ActualActionsPolicy> wanted,
			ActualActionsPolicy... actual
	) {
		return new PullRequestTargetBlock(wanted, List.of(actual), true);
	}

	private static ActualActionsPolicy policy(
			List<String> include,
			List<String> exclude,
			String event
	) {
		return new ActualActionsPolicy(
				1L,
				"policy",
				"active",
				include,
				exclude,
				List.of(event),
				false,
				List.of()
		);
	}

}
