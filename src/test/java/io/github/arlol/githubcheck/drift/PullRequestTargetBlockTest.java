package io.github.arlol.githubcheck.drift;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.github.arlol.githubcheck.actual.ActualActionsPolicy;
import io.github.arlol.githubcheck.actual.RepositoryCondition;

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
		var left = new ArrayList<>(NAMED);
		left.add(OTHERS);

		left.removeAll(PullRequestTargetBlock.open(List.of(names, strict)));

		assertThat(left).containsExactlyInAnyOrderElementsOf(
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

		assertThat(PullRequestTargetBlock.open(List.of(wide, narrow))).contains(
				named.equals("x.yaml") || named.equals("*") ? OTHERS
						: FOLDER + named
		);
	}

	@Test
	void anExcludedPathIsLeftOpen() {
		var strict = policy(List.of(), List.of("**/a*.yaml"), PUSH);

		assertThat(PullRequestTargetBlock.open(List.of(strict)))
				.containsExactly(FOLDER + "a*.yaml");
	}

	/** Both match ab.yaml, and neither all that the other does. */
	@Test
	void anExcludedPathIsLeftOpenWhereItOverlapsWithAnother() {
		var strict = policy(List.of(), List.of(FOLDER + "a*"), PUSH);
		var named = policy(List.of(FOLDER + "*b.yaml"), List.of(), TARGET);

		assertThat(PullRequestTargetBlock.open(List.of(strict, named)))
				.containsExactly(
						FOLDER + "*b.yaml that also match " + FOLDER + "a*",
						FOLDER + "a*"
				);
	}

	/** As the schema asks for it, whatever else overlaps. */
	@Test
	void aPolicyOfItsOwnClosesAnExcludedPathThatOverlaps() {
		var strict = policy(List.of(), List.of(FOLDER + "a*"), PUSH);
		var own = policy(List.of(FOLDER + "a*"), List.of(), PUSH);
		var named = policy(List.of(FOLDER + "*b.yaml"), List.of(), TARGET);

		assertThat(PullRequestTargetBlock.open(List.of(strict, own, named)))
				.isEmpty();
	}

	@Test
	void everyWorkflowMayBeLeftOut() {
		assertThat(
				PullRequestTargetBlock
						.open(List.of(policy(List.of(), List.of("~ALL"), PUSH)))
		).containsExactly(OTHERS);
	}

	/** Nobody can look at each of 2 to the 12th sets. */
	@Test
	void pathsThatOverlapInTooManyWaysCountAsOpened() {
		var strict = policy(
				List.of(),
				IntStream.range(0, 12)
						.mapToObj(i -> FOLDER + "*" + (char) ('a' + i) + "*")
						.toList(),
				PUSH
		);

		assertThat(
				block(List.of(strict)).opens(List.of(strict), List.of(strict))
		).contains("overlap in too many ways");
	}

	@Test
	void whatWasOpenBeforeIsNotOpened() {
		var open = policy(NAMED, List.of(), TARGET);
		var block = block(List.of());

		assertThat(block.opens(List.of(open), List.of(open))).isEmpty();
		assertThat(block.opens(List.of(), List.of(open))).isEqualTo(
				String.join(", ", NAMED) + ", every other workflow in web"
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
				.isEqualTo(NAMED.getFirst() + ", every other workflow in web");
		assertThat(block(List.of(generous)).opens(List.of(), List.of(generous)))
				.isEqualTo("every other workflow in web");
	}

	/** The organization's policy names a path, and may not apply to web. */
	@Test
	void aPathIsNamedWhereOnlySomeRepositoriesHaveAnother() {
		var byProperty = new ActualActionsPolicy(
				2L,
				"by property",
				"evaluate",
				List.of(FOLDER + "x*"),
				List.of(),
				List.of(PUSH),
				false,
				null,
				List.of(),
				new RepositoryCondition(
						null,
						null,
						new RepositoryCondition.ByProperty(
								Set.of(
										new RepositoryCondition.Property(
												"tier",
												Set.of("one"),
												"custom"
										)
								),
								Set.of()
						)
				),
				Set.of()
		);
		var strict = policy(List.of(), List.of(FOLDER + "a*"), PUSH);

		assertThat(
				block(List.of(), List.of(byProperty)).opens(
						List.of(policy(List.of(), List.of(), PUSH)),
						List.of(strict)
				)
		).isEqualTo(FOLDER + "a* in web");
	}

	private static PullRequestTargetBlock block(
			List<ActualActionsPolicy> wanted
	) {
		return block(wanted, List.of());
	}

	private static PullRequestTargetBlock block(
			List<ActualActionsPolicy> wanted,
			List<ActualActionsPolicy> organization
	) {
		return new PullRequestTargetBlock(
				new PullRequestTargetBlock.Config(
						List.of(),
						Map.of("web", wanted),
						false,
						false,
						Set.of()
				),
				Map.of("web", organization),
				new PullRequestTargetBlock.Others() {

					@Override
					public List<ActualActionsPolicy> of(String repository) {
						throw new AssertionError(repository);
					}

					@Override
					public String remark(
							@Nullable String refusal,
							Map<String, PullRequestTargetBlock.Held> held
					) {
						return "";
					}

				}
		);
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
