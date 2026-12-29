package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import io.github.arlol.githubcheck.PklTypes;
import io.github.arlol.githubcheck.actual.ActualRuleset;
import io.github.arlol.githubcheck.actual.StatusCheck;
import io.github.arlol.githubcheck.client.Rule;
import io.github.arlol.githubcheck.client.RulesetRequest;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * The comparison and request building a repository ruleset and an organization
 * ruleset have in common — everything but the endpoint and the repository
 * conditions only an organization ruleset carries.
 * <p>
 * Paths are relative to the ruleset's name; the group that calls this prefixes
 * them. A rule that is absent on both sides is not compared, so a config that
 * does not mention a rule type says nothing about it.
 */
final class RulesetComparison {

	private static final String BYPASS_LIST_WITHHELD = "GitHub withholds the bypass list from a token that cannot edit the ruleset";

	private RulesetComparison() {
	}

	/**
	 * What to do about a ruleset both sides have.
	 *
	 * @param items   what the group's comparison found
	 * @param mistake what somebody has to correct in the config before anything
	 *                is written, or null
	 * @param update  the PUT, which replaces every rule. A ruleset holding a
	 *                rule drifty does not know therefore never gets one: its
	 *                items are reported with the rule that is in the way.
	 */
	static List<DriftFix> fixes(
			String rName,
			Drifty.Ruleset wanted,
			ActualRuleset got,
			List<DriftItem> items,
			@Nullable String mistake,
			DriftFix.FixAction update
	) {
		var fixes = new ArrayList<DriftFix>();
		if (!got.unknownRules().isEmpty()) {
			var all = new ArrayList<>(items);
			all.add(
					new DriftItem.SetDrift(
							key(rName, ".rules"),
							Set.of(),
							got.unknownRules()
					)
			);
			fixes.add(
					mistake != null ? DriftFix.failed(all, mistake)
							: DriftFix.reported(
									all,
									"an update replaces every rule, and drifty cannot send back "
											+ sorted(got.unknownRules())
											+ ", which it does not know; change this ruleset in its settings on GitHub"
							)
			);
		} else if (!items.isEmpty()) {
			if (mistake != null) {
				fixes.add(DriftFix.failed(items, mistake));
			} else if (got.unread() != null) {
				fixes.add(
						DriftFix.reported(
								items,
								"an update replaces every rule, and drifty may not know them all: "
										+ got.unread()
						)
				);
			} else {
				fixes.add(new DriftFix(items, update));
			}
		}
		unwritableBypassActors(rName, wanted, got).ifPresent(fixes::add);
		return fixes;
	}

	/**
	 * What a POST or PUT achieved, by GitHub's answer to it, which carries the
	 * whole ruleset: GitHub takes some fields with a 200 and drops them.
	 *
	 * @param got   the ruleset before the write, or null if it was created. A
	 *              bypass list the request left out is not compared.
	 * @param items what the write was to fix
	 * @param left  what the group's comparison finds in the answer
	 */
	static FixResult confirmed(
			String rName,
			@Nullable ActualRuleset got,
			List<DriftItem> items,
			List<DriftItem> left
	) {
		var unfixed = new LinkedHashMap<DriftItem, List<String>>();
		for (DriftItem it : left) {
			if (leavesOutBypassActors(got)
					&& it.path().equals(key(rName, ".bypass_actors"))) {
				continue;
			}
			for (DriftItem item : carriers(items, it.path())) {
				unfixed.computeIfAbsent(item, _ -> new ArrayList<>())
						.add(it.message());
			}
		}
		return new FixResult(
				unfixed.entrySet()
						.stream()
						.flatMap(
								e -> FixResult.failed(
										e.getKey(),
										"GitHub accepted the change but did not apply it: "
												+ String.join(
														", ",
														e.getValue()
												)
								).unfixedItems().stream()
						)
						.toList()
		);
	}

	/**
	 * The items whose line says that {@code path} was not applied: the one with
	 * the longest path it starts with, since a missing ruleset or rule was
	 * reported without its fields, and {@code update} without
	 * {@code update_allows_fetch_and_merge}. All of them if there is none, for
	 * then the write has changed what was in line before.
	 */
	private static List<DriftItem> carriers(
			List<DriftItem> items,
			String path
	) {
		return items.stream()
				.filter(item -> path.startsWith(item.path()))
				.max(Comparator.comparingInt(item -> item.path().length()))
				.map(List::of)
				.orElse(items);
	}

	/**
	 * What to do about a ruleset the config does not name: deleted, unless that
	 * would discard what no config can bring back.
	 *
	 * @param undeclarable what else no config can declare about it, or null
	 */
	static DriftFix extraFix(
			ActualRuleset extra,
			@Nullable String undeclarable,
			DriftFix.FixAction deletion
	) {
		String reason = notRecreatable(extra, undeclarable);
		if (reason == null) {
			return new DriftFix(
					new DriftItem.SectionExtra(extra.name()),
					deletion
			);
		}
		return DriftFix.reported(
				new DriftItem.SectionExtra(extra.name(), null, reason),
				reason
		);
	}

	private static @Nullable String notRecreatable(
			ActualRuleset extra,
			@Nullable String undeclarable
	) {
		var reasons = new ArrayList<String>();
		if (undeclarable != null) {
			reasons.add(undeclarable);
		}
		if (!extra.unknownRules().isEmpty()) {
			reasons.add(
					"drifty does not know its rule "
							+ sorted(extra.unknownRules())
			);
		}
		var actors = new HashSet<>(extra.unknownBypassActors());
		boolean unnamed = actors.remove(ActualRuleset.UNNAMED_ACTOR);
		if (!actors.isEmpty()) {
			reasons.add(
					"drifty cannot declare its bypass actor " + sorted(actors)
			);
		}
		if (!reasons.isEmpty()) {
			return "no config could recreate it: "
					+ String.join(", and ", reasons)
					+ "; delete it in its settings on GitHub";
		}
		if (extra.unread() != null) {
			return "drifty cannot tell whether a config could recreate it: "
					+ extra.unread();
		}
		if (extra.bypassActors() == null) {
			return "drifty cannot tell whether a config could recreate it: "
					+ BYPASS_LIST_WITHHELD
					+ "; use a token that can, or delete it in its settings on GitHub";
		}
		if (unnamed) {
			return "drifty cannot tell whether a config could recreate it: GitHub does not name an actor on its bypass list; remove that actor or delete the ruleset in its settings on GitHub";
		}
		return null;
	}

	private static String sorted(Set<String> names) {
		return String.join(", ", new TreeSet<>(names));
	}

	static List<DriftItem> compare(
			String rName,
			Drifty.Ruleset wanted,
			ActualRuleset got
	) {
		var items = new ArrayList<DriftItem>();

		DriftGroup.ocompare(key(rName, ".name"), rName.strip(), got.name())
				.ifPresent(items::add);
		DriftGroup
				.ocompare(
						key(rName, ".target"),
						wanted.target.toString(),
						got.target()
				)
				.ifPresent(items::add);
		DriftGroup
				.ocompare(
						key(rName, ".enforcement"),
						wanted.enforcement.toString(),
						got.enforcement()
				)
				.ifPresent(items::add);
		DriftGroup
				.ocompare(
						key(rName, ".include_patterns"),
						new HashSet<>(wanted.includePatterns),
						got.includePatterns()
				)
				.ifPresent(items::add);
		DriftGroup
				.ocompare(
						key(rName, ".exclude_patterns"),
						new HashSet<>(wanted.excludePatterns),
						got.excludePatterns()
				)
				.ifPresent(items::add);
		DriftGroup
				.ocompare(
						key(rName, ".required_linear_history"),
						wanted.requiredLinearHistory,
						got.requiredLinearHistory()
				)
				.ifPresent(items::add);
		DriftGroup
				.ocompare(
						key(rName, ".no_force_pushes"),
						wanted.noForcePushes,
						got.noForcePushes()
				)
				.ifPresent(items::add);

		compareStatusChecks(rName, wanted, got, items);
		comparePullRequest(rName, wanted, got, items);

		compareIfAnyPresent(
				key(rName, ".required_code_scanning"),
				wanted.requiredCodeScanning.stream()
						.map(
								t -> new ActualRuleset.CodeScanningTool(
										t.tool,
										t.alertsThreshold.toString(),
										t.securityAlertsThreshold.toString()
								)
						)
						.collect(Collectors.toSet()),
				got.requiredCodeScanningTools(),
				items
		);

		DriftGroup
				.ocompare(
						key(rName, ".creation"),
						wanted.creation,
						got.creation()
				)
				.ifPresent(items::add);
		DriftGroup
				.ocompare(
						key(rName, ".deletion"),
						wanted.deletion,
						got.deletion()
				)
				.ifPresent(items::add);
		DriftGroup
				.ocompare(
						key(rName, ".required_signatures"),
						wanted.requiredSignatures,
						got.requiredSignatures()
				)
				.ifPresent(items::add);
		DriftGroup.ocompare(key(rName, ".update"), wanted.update, got.update())
				.ifPresent(items::add);
		if (wanted.update && got.update()) {
			DriftGroup
					.ocompare(
							key(rName, ".update_allows_fetch_and_merge"),
							wanted.updateAllowsFetchAndMerge,
							got.updateAllowsFetchAndMerge()
					)
					.ifPresent(items::add);
		}

		comparePatternRules(rName, wanted, got, items);

		compareIfAnyPresent(
				key(rName, ".required_deployments"),
				new HashSet<>(wanted.requiredDeployments),
				got.requiredDeployments(),
				items
		);

		compareMergeQueue(rName, wanted, got, items);
		compareIfAnyPresent(
				key(rName, ".workflows"),
				wanted.workflows.stream()
						.map(w -> workflow(w, got))
						.map(Object::toString)
						.collect(Collectors.toSet()),
				got.workflows()
						.stream()
						.map(Object::toString)
						.collect(Collectors.toSet()),
				items
		);
		if (wanted.doNotEnforceWorkflowsOnCreate != null) {
			DriftGroup
					.ocompare(
							key(rName, ".workflows.do_not_enforce_on_create"),
							wanted.doNotEnforceWorkflowsOnCreate,
							Boolean.TRUE
									.equals(got.doNotEnforceWorkflowsOnCreate())
					)
					.ifPresent(items::add);
		}
		compareIfAnyPresent(
				key(rName, ".file_path_restrictions"),
				new HashSet<>(wanted.filePathRestrictions),
				got.filePathRestrictions(),
				items
		);
		compareIfAnyPresent(
				key(rName, ".file_path_restrictions.ignored_file_paths"),
				new HashSet<>(wanted.filePathRestrictionsIgnoredPaths),
				got.filePathRestrictionsIgnoredPaths(),
				items
		);
		compareIfAnyPresent(
				key(rName, ".file_extension_restrictions"),
				new HashSet<>(wanted.fileExtensionRestrictions),
				got.fileExtensionRestrictions(),
				items
		);
		compareOptionalInt(
				key(rName, ".max_file_path_length"),
				wanted.maxFilePathLength,
				got.maxFilePathLength(),
				items
		);
		compareOptionalInt(
				key(rName, ".max_file_size"),
				wanted.maxFileSize,
				got.maxFileSize(),
				items
		);
		compareIfAnyPresent(
				key(rName, ".max_file_size.ignored_file_paths"),
				new HashSet<>(wanted.maxFileSizeIgnoredPaths),
				got.maxFileSizeIgnoredPaths(),
				items
		);

		compareReviewRules(rName, wanted, got, items);
		compareBypassActors(rName, wanted, got, items);

		return items;
	}

	private static void compareStatusChecks(
			String rName,
			Drifty.Ruleset wanted,
			ActualRuleset got,
			List<DriftItem> items
	) {
		Set<StatusCheck> wantChecks = desiredStatusChecks(wanted);
		if (wantChecks.isEmpty() && got.requiredStatusChecks().isEmpty()) {
			return;
		}
		DriftGroup
				.ocompare(
						key(rName, ".required_status_checks"),
						wantChecks,
						got.requiredStatusChecks()
				)
				.ifPresent(items::add);
		DriftGroup
				.ocompare(
						key(rName, ".required_status_checks.strict"),
						wanted.strictRequiredStatusChecks,
						got.strictRequiredStatusChecks()
				)
				.ifPresent(items::add);
		DriftGroup.ocompare(
				key(rName, ".required_status_checks.do_not_enforce_on_create"),
				wanted.doNotEnforceStatusChecksOnCreate,
				got.doNotEnforceStatusChecksOnCreate()
		).ifPresent(items::add);
	}

	/**
	 * The rule's presence is compared first: a config that sets no
	 * {@code pullRequest} wants direct pushes allowed, so a rule GitHub has is
	 * extra, and one the config has that GitHub lacks is missing. Only when
	 * both sides have the rule are its parameters compared.
	 */
	private static void comparePullRequest(
			String rName,
			Drifty.Ruleset wanted,
			ActualRuleset got,
			List<DriftItem> items
	) {
		String prefix = key(rName, ".pull_request");
		var want = wanted.pullRequest;
		var have = got.pullRequest();
		if (want == null && have == null) {
			return;
		}
		if (want == null) {
			items.add(new DriftItem.SectionExtra(prefix));
			return;
		}
		if (have == null) {
			items.add(new DriftItem.SectionMissing(prefix));
			return;
		}
		DriftGroup
				.ocompare(
						prefix + ".required_approving_review_count",
						(int) want.requiredApprovingReviewCount,
						have.requiredApprovingReviewCount()
				)
				.ifPresent(items::add);
		DriftGroup
				.ocompare(
						prefix + ".dismiss_stale_reviews_on_push",
						want.dismissStaleReviewsOnPush,
						have.dismissStaleReviewsOnPush()
				)
				.ifPresent(items::add);
		DriftGroup
				.ocompare(
						prefix + ".require_code_owner_review",
						want.requireCodeOwnerReview,
						have.requireCodeOwnerReview()
				)
				.ifPresent(items::add);
		DriftGroup
				.ocompare(
						prefix + ".require_last_push_approval",
						want.requireLastPushApproval,
						have.requireLastPushApproval()
				)
				.ifPresent(items::add);
		DriftGroup.ocompare(
				prefix + ".require_extra_approval_for_unattributed_changes",
				want.requireExtraApprovalForUnattributedChanges,
				have.requireExtraApprovalForUnattributedChanges()
		).ifPresent(items::add);
		DriftGroup
				.ocompare(
						prefix + ".required_review_thread_resolution",
						want.requiredReviewThreadResolution,
						have.requiredReviewThreadResolution()
				)
				.ifPresent(items::add);
		DriftGroup
				.ocompare(
						prefix + ".allowed_merge_methods",
						new HashSet<>(mergeMethods(want.allowedMergeMethods)),
						have.allowedMergeMethods().isEmpty()
								? new HashSet<>(mergeMethods(List.of()))
								: have.allowedMergeMethods()
				)
				.ifPresent(items::add);
		DriftGroup
				.ocompare(
						prefix + ".dismissal_restriction.enabled",
						want.restrictReviewDismissals,
						have.restrictReviewDismissals()
				)
				.ifPresent(items::add);
		compareIfAnyPresent(
				prefix + ".dismissal_restriction.allowed_actors",
				want.reviewDismissalActors.stream()
						.map(RulesetComparison::dismissalActor)
						.collect(Collectors.toSet()),
				have.reviewDismissalActors(),
				items
		);
		compareIfAnyPresent(
				prefix + ".required_reviewers",
				want.requiredReviewers.stream()
						.map(RulesetComparison::requiredReviewer)
						.collect(Collectors.toSet()),
				have.requiredReviewers(),
				items
		);
	}

	/**
	 * The methods spelled out: an empty list means every one of them, in the
	 * config and in an answer that leaves the parameter out.
	 */
	private static List<String> mergeMethods(
			List<Drifty.MergeMethod> configured
	) {
		return (configured.isEmpty() ? List.of(Drifty.MergeMethod.values())
				: configured).stream().map(Object::toString).toList();
	}

	private static ActualRuleset.DismissalActor dismissalActor(
			Drifty.DismissalActor actor
	) {
		return new ActualRuleset.DismissalActor(
				actor.actorType.toString(),
				actor.actorId
		);
	}

	private static ActualRuleset.RequiredReviewer requiredReviewer(
			Drifty.RequiredReviewer reviewer
	) {
		return new ActualRuleset.RequiredReviewer(
				reviewer.teamId,
				new HashSet<>(reviewer.filePatterns),
				(int) reviewer.minimumApprovals
		);
	}

	/**
	 * code_quality, code_coverage, copilot_code_review and
	 * license_compliance_scanning. The two with an object are compared like
	 * {@code pullRequest}: presence first, then the fields.
	 */
	private static void compareReviewRules(
			String rName,
			Drifty.Ruleset wanted,
			ActualRuleset got,
			List<DriftItem> items
	) {
		DriftGroup
				.ocompare(
						key(rName, ".code_quality.severity"),
						wanted.codeQualitySeverity == null ? null
								: wanted.codeQualitySeverity.toString(),
						got.codeQualitySeverity()
				)
				.ifPresent(items::add);
		DriftGroup
				.ocompare(
						key(rName, ".license_compliance_scanning"),
						wanted.licenseComplianceScanning,
						got.licenseComplianceScanning()
				)
				.ifPresent(items::add);

		String coverage = key(rName, ".code_coverage");
		var wantCoverage = wanted.codeCoverage;
		var haveCoverage = got.codeCoverage();
		if (wantCoverage == null && haveCoverage != null) {
			items.add(new DriftItem.SectionExtra(coverage));
		} else if (wantCoverage != null && haveCoverage == null) {
			items.add(new DriftItem.SectionMissing(coverage));
		} else if (wantCoverage != null && haveCoverage != null) {
			DriftGroup
					.ocompare(
							coverage + ".max_coverage_drop",
							wantCoverage.maxCoverageDrop,
							haveCoverage.maxCoverageDrop()
					)
					.ifPresent(items::add);
			DriftGroup
					.ocompare(
							coverage + ".minimum_coverage",
							wantCoverage.minimumCoverage,
							haveCoverage.minimumCoverage()
					)
					.ifPresent(items::add);
		}

		String copilot = key(rName, ".copilot_code_review");
		var wantCopilot = wanted.copilotCodeReview;
		var haveCopilot = got.copilotCodeReview();
		if (wantCopilot == null && haveCopilot != null) {
			items.add(new DriftItem.SectionExtra(copilot));
		} else if (wantCopilot != null && haveCopilot == null) {
			items.add(new DriftItem.SectionMissing(copilot));
		} else if (wantCopilot != null && haveCopilot != null) {
			DriftGroup
					.ocompare(
							copilot + ".review_on_push",
							wantCopilot.reviewOnPush,
							haveCopilot.reviewOnPush()
					)
					.ifPresent(items::add);
			DriftGroup
					.ocompare(
							copilot + ".review_draft_pull_requests",
							wantCopilot.reviewDraftPullRequests,
							haveCopilot.reviewDraftPullRequests()
					)
					.ifPresent(items::add);
		}
	}

	private static void compareMergeQueue(
			String rName,
			Drifty.Ruleset wanted,
			ActualRuleset got,
			List<DriftItem> items
	) {
		String prefix = key(rName, ".merge_queue");
		var want = wanted.mergeQueue;
		var have = got.mergeQueue();
		if (want == null && have == null) {
			return;
		}
		if (want == null) {
			items.add(new DriftItem.SectionExtra(prefix));
			return;
		}
		if (have == null) {
			items.add(new DriftItem.SectionMissing(prefix));
			return;
		}
		DriftGroup
				.ocompare(
						prefix + ".check_response_timeout_minutes",
						(int) want.checkResponseTimeoutMinutes,
						have.checkResponseTimeoutMinutes()
				)
				.ifPresent(items::add);
		DriftGroup
				.ocompare(
						prefix + ".grouping_strategy",
						want.groupingStrategy.toString(),
						have.groupingStrategy()
				)
				.ifPresent(items::add);
		DriftGroup
				.ocompare(
						prefix + ".max_entries_to_build",
						(int) want.maxEntriesToBuild,
						have.maxEntriesToBuild()
				)
				.ifPresent(items::add);
		DriftGroup
				.ocompare(
						prefix + ".max_entries_to_merge",
						(int) want.maxEntriesToMerge,
						have.maxEntriesToMerge()
				)
				.ifPresent(items::add);
		DriftGroup
				.ocompare(
						prefix + ".merge_method",
						want.mergeMethod.toString(),
						have.mergeMethod()
				)
				.ifPresent(items::add);
		DriftGroup
				.ocompare(
						prefix + ".min_entries_to_merge",
						(int) want.minEntriesToMerge,
						have.minEntriesToMerge()
				)
				.ifPresent(items::add);
		DriftGroup
				.ocompare(
						prefix + ".min_entries_to_merge_wait_minutes",
						(int) want.minEntriesToMergeWaitMinutes,
						have.minEntriesToMergeWaitMinutes()
				)
				.ifPresent(items::add);
	}

	private static void comparePatternRules(
			String rName,
			Drifty.Ruleset wanted,
			ActualRuleset got,
			List<DriftItem> items
	) {
		checkPatternRule(
				items,
				rName + ".commit_message_pattern",
				wanted.commitMessagePattern,
				got.commitMessagePattern()
		);
		checkPatternRule(
				items,
				rName + ".commit_author_email_pattern",
				wanted.commitAuthorEmailPattern,
				got.commitAuthorEmailPattern()
		);
		checkPatternRule(
				items,
				rName + ".committer_email_pattern",
				wanted.committerEmailPattern,
				got.committerEmailPattern()
		);
		checkPatternRule(
				items,
				rName + ".branch_name_pattern",
				wanted.branchNamePattern,
				got.branchNamePattern()
		);
		checkPatternRule(
				items,
				rName + ".tag_name_pattern",
				wanted.tagNamePattern,
				got.tagNamePattern()
		);
	}

	private static void compareBypassActors(
			String rName,
			Drifty.Ruleset wanted,
			ActualRuleset got,
			List<DriftItem> items
	) {
		var actors = got.bypassActors();
		if (actors == null || !got.unknownBypassActors().isEmpty()) {
			// unwritableBypassActors reports it.
			return;
		}
		compareIfAnyPresent(
				key(rName, ".bypass_actors"),
				new HashSet<>(bypassActors(wanted)),
				rendered(actors),
				items
		);
	}

	private static Set<String> rendered(
			List<ActualRuleset.BypassActor> actors
	) {
		return actors.stream()
				.map(ActualRuleset.BypassActor::toString)
				.collect(Collectors.toSet());
	}

	private static List<String> bypassActors(Drifty.Ruleset wanted) {
		return wanted.bypassActors.stream()
				.map(
						a -> new ActualRuleset.BypassActor(
								a.actorType.toString(),
								a.actorId,
								a.bypassMode.toString()
						).toString()
				)
				.sorted()
				.toList();
	}

	/**
	 * A bypass list drifty never writes, reported whatever the config wants.
	 * Its own entry because fixing the other fields does not resolve it.
	 * <p>
	 * Either GitHub withheld the list, so that neither a match nor a difference
	 * would be true and only a token that may edit the ruleset helps. Or it
	 * holds an actor of a kind no request can name, whom writing would remove.
	 */
	private static Optional<DriftFix> unwritableBypassActors(
			String rName,
			Drifty.Ruleset wanted,
			ActualRuleset got
	) {
		String path = key(rName, ".bypass_actors");
		var actors = got.bypassActors();
		if (actors == null) {
			return Optional.of(
					DriftFix.reported(
							new DriftItem.Unavailable(
									path,
									bypassActors(wanted),
									BYPASS_LIST_WITHHELD
							),
							BYPASS_LIST_WITHHELD
					)
			);
		}
		if (got.unknownBypassActors().isEmpty()) {
			return Optional.empty();
		}
		var missing = new HashSet<>(bypassActors(wanted));
		missing.removeAll(rendered(actors));
		var extra = new HashSet<>(rendered(actors));
		extra.removeAll(bypassActors(wanted));
		extra.addAll(got.unknownBypassActors());
		return Optional.of(
				DriftFix.reported(
						new DriftItem.SetDrift(path, missing, extra),
						"writing the bypass list would remove " + sorted(
								got.unknownBypassActors()
						) + ", which drifty cannot declare; change the list in the ruleset's settings on GitHub"
				)
		);
	}

	static <T> void compareIfAnyPresent(
			String path,
			Set<T> wanted,
			Set<T> got,
			List<DriftItem> items
	) {
		if (!wanted.isEmpty() || !got.isEmpty()) {
			DriftGroup.ocompare(path, wanted, got).ifPresent(items::add);
		}
	}

	private static void compareOptionalInt(
			String path,
			@Nullable Long wanted,
			@Nullable Integer got,
			List<DriftItem> items
	) {
		Integer want = wanted == null ? null : wanted.intValue();
		if ((want != null || got != null) && !Objects.equals(want, got)) {
			items.add(new DriftItem.FieldMismatch(path, want, got));
		}
	}

	private static String key(String rName, String suffix) {
		return rName + suffix;
	}

	/**
	 * A ruleset names no app where any may report the check. A classic
	 * protection says -1, which a check both of them share may carry.
	 */
	private static @Nullable Integer appId(Drifty.StatusCheck check) {
		return check.appId == null || check.appId < 0 ? null
				: check.appId.intValue();
	}

	private static Set<StatusCheck> desiredStatusChecks(Drifty.Ruleset r) {
		Set<StatusCheck> checks = new HashSet<>();
		for (var sc : r.requiredStatusChecks) {
			checks.add(new StatusCheck(sc.context, appId(sc)));
		}
		return checks;
	}

	/**
	 * The workflow as declared, with GitHub's SHA where the config names none:
	 * a pin is not removed by leaving it out. It belongs to the ref it came
	 * with, so a workflow declared with another ref does not get it.
	 */
	private static ActualRuleset.Workflow workflow(
			Drifty.WorkflowRule w,
			@Nullable ActualRuleset got
	) {
		String sha = w.sha;
		if (sha == null && got != null) {
			sha = got.workflows()
					.stream()
					.filter(
							have -> have.path().equals(w.path)
									&& have.repositoryId() == w.repositoryId
									&& Objects.equals(have.ref(), w.ref)
					)
					.map(ActualRuleset.Workflow::sha)
					.filter(Objects::nonNull)
					.min(Comparator.naturalOrder())
					.orElse(null);
		}
		return new ActualRuleset.Workflow(w.path, w.repositoryId, w.ref, sha);
	}

	/**
	 * The text stands for the rule, so a rule only one side has is reported
	 * under the rule's own path; the other three are compared when both have
	 * it.
	 */
	private static void checkPatternRule(
			List<DriftItem> items,
			String path,
			Drifty.@Nullable RulePattern wanted,
			ActualRuleset.@Nullable RulePattern got
	) {
		String want = wanted != null ? wanted.pattern : null;
		String have = got != null ? got.pattern() : null;
		if (want != null || have != null) {
			DriftGroup.ocompare(path, want, have).ifPresent(items::add);
		}
		if (wanted == null || got == null) {
			return;
		}
		DriftGroup
				.ocompare(
						path + ".operator",
						wanted.operator.toString(),
						got.operator()
				)
				.ifPresent(items::add);
		DriftGroup.ocompare(path + ".negate", wanted.negate, got.negate())
				.ifPresent(items::add);
		DriftGroup
				.ocompare(
						path + ".name",
						"".equals(wanted.name) ? null : wanted.name,
						got.name()
				)
				.ifPresent(items::add);
	}

	// ─── Request
	// ──────────────────────────────────────────────────────────

	/**
	 * The request that writes {@code args} under {@code name}, with the
	 * conditions the caller built — ref names alone for a repository ruleset
	 * (none at all for a push one), repository conditions too for an
	 * organization one. The rules are whatever the config set; which of them a
	 * target accepts is GitHub's to decide, and a rejected one comes back as a
	 * failed fix.
	 *
	 * @param got the ruleset this replaces, or null when creating one. A bypass
	 *            list GitHub withheld, or with an actor of an unknown kind, is
	 *            left out of the body, so that fixing another field does not
	 *            write over actors drifty cannot name.
	 */
	static RulesetRequest request(
			String name,
			Drifty.Ruleset args,
			RulesetRequest.@Nullable Conditions conditions,
			@Nullable ActualRuleset got
	) {
		List<Rule> rules = new ArrayList<>();
		addBooleanRules(args, rules);
		addParameterizedRules(args, got, rules);
		addPatternRules(args, rules);
		addFileRules(args, rules);
		addReviewRules(args, rules);

		List<RulesetRequest.BypassActorRequest> bypassActors = args.bypassActors
				.stream()
				.map(
						a -> new RulesetRequest.BypassActorRequest(
								a.actorId,
								PklTypes.actorType(a.actorType),
								PklTypes.bypassMode(a.bypassMode)
						)
				)
				.toList();
		return new RulesetRequest(
				name,
				PklTypes.rulesetTarget(args.target),
				PklTypes.rulesetEnforcement(args.enforcement),
				leavesOutBypassActors(got) ? null : bypassActors,
				conditions,
				rules
		);
	}

	private static boolean leavesOutBypassActors(@Nullable ActualRuleset got) {
		return got != null && (got.bypassActors() == null
				|| !got.unknownBypassActors().isEmpty());
	}

	/**
	 * The ref-name condition, or null for a push or repository target: neither
	 * has refs to condition on, and GitHub rejects the condition there. The
	 * schema keeps the pattern listings empty for those targets.
	 */
	static RulesetRequest.Conditions.@Nullable RefName refName(
			Drifty.Ruleset args
	) {
		if (!hasRefConditions(args)) {
			return null;
		}
		return new RulesetRequest.Conditions.RefName(
				args.includePatterns,
				args.excludePatterns
		);
	}

	static boolean hasRefConditions(Drifty.Ruleset args) {
		return args.target == Drifty.RulesetTarget.BRANCH
				|| args.target == Drifty.RulesetTarget.TAG;
	}

	private static void addBooleanRules(Drifty.Ruleset args, List<Rule> rules) {
		if (args.creation) {
			rules.add(new Rule.Creation());
		}
		if (args.deletion) {
			rules.add(new Rule.Deletion());
		}
		if (args.requiredSignatures) {
			rules.add(new Rule.RequiredSignatures());
		}
		if (args.requiredLinearHistory) {
			rules.add(new Rule.RequiredLinearHistory());
		}
		if (args.noForcePushes) {
			rules.add(new Rule.NonFastForward());
		}
		if (args.update) {
			rules.add(
					new Rule.Update(
							new Rule.Update.Parameters(
									args.updateAllowsFetchAndMerge
							)
					)
			);
		}
	}

	/**
	 * GitHub's own value where the config says nothing: the PUT replaces the
	 * rule, and what leaving the flag out does is not documented.
	 */
	private static @Nullable Boolean workflowsSkippedOnCreate(
			Drifty.Ruleset args,
			@Nullable ActualRuleset got
	) {
		if (args.doNotEnforceWorkflowsOnCreate != null) {
			return args.doNotEnforceWorkflowsOnCreate;
		}
		return got == null ? null : got.doNotEnforceWorkflowsOnCreate();
	}

	private static void addParameterizedRules(
			Drifty.Ruleset args,
			@Nullable ActualRuleset got,
			List<Rule> rules
	) {
		if (!args.requiredStatusChecks.isEmpty()) {
			List<Rule.StatusCheck> checks = args.requiredStatusChecks.stream()
					.map(sc -> new Rule.StatusCheck(sc.context, appId(sc)))
					.toList();
			rules.add(
					new Rule.RequiredStatusChecks(
							new Rule.RequiredStatusChecks.Parameters(
									checks,
									args.strictRequiredStatusChecks,
									args.doNotEnforceStatusChecksOnCreate
							)
					)
			);
		}
		if (args.pullRequest != null) {
			var pr = args.pullRequest;
			rules.add(
					new Rule.PullRequest(
							new Rule.PullRequest.Parameters(
									(int) pr.requiredApprovingReviewCount,
									pr.dismissStaleReviewsOnPush,
									pr.requireCodeOwnerReview,
									pr.requireLastPushApproval,
									pr.requireExtraApprovalForUnattributedChanges,
									pr.requiredReviewThreadResolution,
									mergeMethods(pr.allowedMergeMethods),
									dismissalRestriction(pr),
									requiredReviewers(pr)
							)
					)
			);
		}
		if (!args.requiredCodeScanning.isEmpty()) {
			List<Rule.CodeScanningTool> tools = args.requiredCodeScanning
					.stream()
					.map(
							cst -> new Rule.CodeScanningTool(
									cst.tool,
									PklTypes.alertsThreshold(
											cst.alertsThreshold
									),
									PklTypes.securityAlertsThreshold(
											cst.securityAlertsThreshold
									)
							)
					)
					.toList();
			rules.add(
					new Rule.CodeScanning(
							new Rule.CodeScanning.Parameters(tools)
					)
			);
		}
		if (!args.requiredDeployments.isEmpty()) {
			rules.add(
					new Rule.RequiredDeployments(
							new Rule.RequiredDeployments.Parameters(
									new ArrayList<>(args.requiredDeployments)
							)
					)
			);
		}
		if (args.mergeQueue != null) {
			var mq = args.mergeQueue;
			rules.add(
					new Rule.MergeQueue(
							new Rule.MergeQueue.Parameters(
									(int) mq.checkResponseTimeoutMinutes,
									mq.groupingStrategy.toString(),
									(int) mq.maxEntriesToBuild,
									(int) mq.maxEntriesToMerge,
									mq.mergeMethod.toString(),
									(int) mq.minEntriesToMerge,
									(int) mq.minEntriesToMergeWaitMinutes
							)
					)
			);
		}
		if (!args.workflows.isEmpty()) {
			rules.add(
					new Rule.Workflows(
							new Rule.Workflows.Parameters(
									workflowsSkippedOnCreate(args, got),
									args.workflows.stream()
											.map(
													w -> new Rule.Workflows.Workflow(
															w.path,
															w.repositoryId,
															w.ref,
															workflow(w, got)
																	.sha()
													)
											)
											.toList()
							)
					)
			);
		}
	}

	/**
	 * Omitted unless the config restricts dismissals, like the reviewers below:
	 * the PUT replaces the rule, so leaving it out is what turns it off, and an
	 * account without the feature is never sent it.
	 */
	private static Rule.PullRequest.@Nullable DismissalRestriction dismissalRestriction(
			Drifty.PullRequestRule pr
	) {
		if (!pr.restrictReviewDismissals) {
			return null;
		}
		return new Rule.PullRequest.DismissalRestriction(
				true,
				pr.reviewDismissalActors.stream()
						.map(
								a -> new Rule.PullRequest.DismissalRestriction.Actor(
										a.actorId,
										PklTypes.dismissalActorType(a.actorType)
								)
						)
						.toList()
		);
	}

	private static @Nullable List<Rule.PullRequest.RequiredReviewer> requiredReviewers(
			Drifty.PullRequestRule pr
	) {
		if (pr.requiredReviewers.isEmpty()) {
			return null;
		}
		return pr.requiredReviewers.stream()
				.map(
						r -> new Rule.PullRequest.RequiredReviewer(
								r.filePatterns,
								(int) r.minimumApprovals,
								new Rule.PullRequest.RequiredReviewer.Reviewer(
										r.teamId,
										Rule.PullRequest.RequiredReviewer.Reviewer.ReviewerType.TEAM
								)
						)
				)
				.toList();
	}

	private static void addReviewRules(Drifty.Ruleset args, List<Rule> rules) {
		if (args.codeQualitySeverity != null) {
			rules.add(
					new Rule.CodeQuality(
							new Rule.CodeQuality.Parameters(
									PklTypes.codeQualitySeverity(
											args.codeQualitySeverity
									)
							)
					)
			);
		}
		if (args.codeCoverage != null) {
			rules.add(
					new Rule.CodeCoverage(
							new Rule.CodeCoverage.Parameters(
									args.codeCoverage.maxCoverageDrop,
									args.codeCoverage.minimumCoverage
							)
					)
			);
		}
		if (args.copilotCodeReview != null) {
			rules.add(
					new Rule.CopilotCodeReview(
							new Rule.CopilotCodeReview.Parameters(
									args.copilotCodeReview.reviewOnPush,
									args.copilotCodeReview.reviewDraftPullRequests
							)
					)
			);
		}
		if (args.licenseComplianceScanning) {
			rules.add(new Rule.LicenseComplianceScanning());
		}
	}

	private static void addFileRules(Drifty.Ruleset args, List<Rule> rules) {
		if (!args.filePathRestrictions.isEmpty()) {
			rules.add(
					new Rule.FilePathRestriction(
							new Rule.FilePathRestriction.Parameters(
									args.filePathRestrictions,
									args.filePathRestrictionsIgnoredPaths
							)
					)
			);
		}
		if (args.maxFilePathLength != null) {
			rules.add(
					new Rule.MaxFilePathLength(
							new Rule.MaxFilePathLength.Parameters(
									args.maxFilePathLength.intValue()
							)
					)
			);
		}
		if (!args.fileExtensionRestrictions.isEmpty()) {
			rules.add(
					new Rule.FileExtensionRestriction(
							new Rule.FileExtensionRestriction.Parameters(
									args.fileExtensionRestrictions
							)
					)
			);
		}
		if (args.maxFileSize != null) {
			rules.add(
					new Rule.MaxFileSize(
							new Rule.MaxFileSize.Parameters(
									args.maxFileSize.intValue(),
									args.maxFileSizeIgnoredPaths
							)
					)
			);
		}
	}

	private static void addPatternRules(Drifty.Ruleset args, List<Rule> rules) {
		if (args.commitMessagePattern != null) {
			rules.add(
					new Rule.CommitMessagePattern(
							toPatternParameters(args.commitMessagePattern)
					)
			);
		}
		if (args.commitAuthorEmailPattern != null) {
			rules.add(
					new Rule.CommitAuthorEmailPattern(
							toPatternParameters(args.commitAuthorEmailPattern)
					)
			);
		}
		if (args.committerEmailPattern != null) {
			rules.add(
					new Rule.CommitterEmailPattern(
							toPatternParameters(args.committerEmailPattern)
					)
			);
		}
		if (args.branchNamePattern != null) {
			rules.add(
					new Rule.BranchNamePattern(
							toPatternParameters(args.branchNamePattern)
					)
			);
		}
		if (args.tagNamePattern != null) {
			rules.add(
					new Rule.TagNamePattern(
							toPatternParameters(args.tagNamePattern)
					)
			);
		}
	}

	private static Rule.PatternParameters toPatternParameters(
			Drifty.RulePattern args
	) {
		return new Rule.PatternParameters(
				args.name,
				args.negate,
				PklTypes.patternOperator(args.operator),
				args.pattern
		);
	}

}
