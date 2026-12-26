package io.github.arlol.githubcheck.drift;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import io.github.arlol.githubcheck.CheckResult;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * GitHub's refusal over the plan names the request, not the setting. One
 * setting in the request is the refused one, of several any may be.
 */
class DriftFixerTest {

	private static final String UPGRADE = "HTTP 403: Upgrade to GitHub Pro";

	private static final class Group extends DriftGroup<Drifty.GroupName> {

		private final List<DriftFix> fixes;

		private Group(List<DriftFix> fixes) {
			this.fixes = fixes;
		}

		@Override
		public Drifty.GroupName name() {
			return Drifty.GroupName.RULESETS;
		}

		@Override
		protected List<DriftFix> detectDrift() {
			return fixes;
		}

	}

	private static List<String> reports(List<DriftFix> fixes) {
		var group = new Group(fixes);
		return DriftFixer
				.fixReports(
						DriftFixer.applyFixes(Map.of(group, group.detect()))
				)
				.stream()
				.map(CheckResult.FixReport::message)
				.toList();
	}

	private static List<DriftItem> items(String... paths) {
		return Stream.of(paths)
				.<DriftItem>map(DriftItem.SectionMissing::new)
				.toList();
	}

	private static DriftFix refused(String... paths) {
		return new DriftFix(items(paths), () -> {
			throw new GitHubApiException(UPGRADE);
		});
	}

	private static SettingTable<StringBuilder, String> table(
			String refusedField,
			String... paths
	) {
		return new SettingTable<>(StringBuilder::new, body -> {
			if (body.indexOf(refusedField) >= 0) {
				throw new GitHubApiException(UPGRADE);
			}
			return "on";
		},
				"off",
				Stream.of(paths)
						.map(
								path -> SettingTable.Setting
										.<StringBuilder, String>of(
												path,
												"on",
												got -> got,
												body -> body.append(path)
										)
						)
						.toList()
		);
	}

	@Test
	void aRefusedFixIsUnavailableOnlyIfItHasOneItem() {
		assertThat(reports(List.of(refused("a"))))
				.containsExactly("rulesets.a: UNAVAILABLE (" + UPGRADE + ")");
		assertThat(reports(List.of(refused("a", "b")))).containsExactly(
				"rulesets.a: FAILED (" + UPGRADE + ")",
				"rulesets.b: FAILED (" + UPGRADE + ")"
		);
	}

	@Test
	void aTableKnowsWhichRowWasRefused() {
		assertThat(reports(table("b", "a", "b").detect())).containsExactly(
				"rulesets.a: FIXED",
				"rulesets.b: UNAVAILABLE (" + UPGRADE + ")"
		);
	}

	@Test
	void rowsThatOnlyGoTogetherDoNot() {
		assertThat(reports(table("b", "a", "b").detectAllOrNothing()))
				.containsExactly(
						"rulesets.a: FAILED (" + UPGRADE + ")",
						"rulesets.b: FAILED (" + UPGRADE + ")"
				);
		assertThat(reports(table("a", "a").detectAllOrNothing()))
				.containsExactly("rulesets.a: UNAVAILABLE (" + UPGRADE + ")");
		assertThat(
				reports(
						table("b", "a", "b")
								.detectAllOrOnly(row -> row.path().equals("b"))
				)
		).containsExactlyInAnyOrder(
				"rulesets.a: FAILED (" + UPGRADE + ")",
				"rulesets.b: UNAVAILABLE (" + UPGRADE + ")"
		);
	}

	/** What a fix rebuilt, from a newer answer say, matches no item. */
	@Test
	void anUnfixedItemNobodyDetectedLeavesNothingFixed() {
		var fix = new DriftFix(
				items("a", "b", "c"),
				() -> new FixResult(
						List.of(
								new FixResult.Unfixed(
										new DriftItem.SectionMissing("a"),
										"refused"
								),
								new FixResult.Unfixed(
										new DriftItem.SectionExtra("b"),
										UPGRADE
								)
						)
				)
		);

		assertThat(reports(List.of(fix))).containsExactly(
				"rulesets.a: FAILED (refused)",
				"rulesets.b: FAILED (may not be fixed, since the fix failed for rulesets.b: "
						+ UPGRADE + ")",
				"rulesets.c: FAILED (may not be fixed, since the fix failed for rulesets.b: "
						+ UPGRADE + ")"
		);
	}

}
