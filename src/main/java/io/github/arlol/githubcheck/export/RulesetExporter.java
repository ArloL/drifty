package io.github.arlol.githubcheck.export;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

import io.github.arlol.githubcheck.actual.ActualRuleset;
import io.github.arlol.githubcheck.actual.RepositoryCondition;
import io.github.arlol.githubcheck.actual.StatusCheck;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * A ruleset — repository or organization — as the config lines that differ from
 * the schema's defaults.
 * <p>
 * A repository ruleset and an organization ruleset share every rule but the
 * repository-selection conditions, the way {@code RulesetComparison} serves
 * both drift groups; {@code orgScope} picks {@code defaults.orgRuleset()} over
 * {@code defaults.ruleset()} and switches on the extra fields.
 * <p>
 * Every rule is written whole, never as a note: {@code RulesetDriftGroup}
 * rebuilds a drifted ruleset with a full {@code PUT} from the config alone, so
 * a parameter the export only mentioned would be reset on GitHub by the first
 * {@code --fix}. A bypass list GitHub withheld, and a rule or bypass actor
 * drifty does not know, are what this has no value for; the reader records the
 * group as unread then, and {@link AccountExporter#addUnmanagedGroups} leaves
 * it unmanaged.
 */
public final class RulesetExporter {

	private RulesetExporter() {
	}

	public static PklNode.Member entry(
			ActualRuleset actual,
			SchemaDefaults defaults,
			boolean orgScope
	) {
		Drifty.Ruleset base = orgScope ? defaults.orgRuleset()
				: defaults.ruleset();

		List<PklNode.Member> members = new ArrayList<>(
				Fields.members(
						Fields.field(
								"target",
								actual.target(),
								base.target.toString()
						),
						Fields.field(
								"enforcement",
								actual.enforcement(),
								base.enforcement.toString()
						)
				)
		);
		// The schema refuses these on a push or repository ruleset, so the
		// guard is on target rather than on whether the sets happen to be
		// empty.
		if (hasRefConditions(actual.target())) {
			members.addAll(
					Fields.members(
							Fields.strings(
									"includePatterns",
									actual.includePatterns(),
									base.includePatterns
							),
							Fields.strings(
									"excludePatterns",
									actual.excludePatterns(),
									base.excludePatterns
							)
					)
			);
		}
		members.addAll(
				Fields.members(
						Fields.field(
								"creation",
								actual.creation(),
								base.creation
						),
						Fields.field(
								"deletion",
								actual.deletion(),
								base.deletion
						),
						Fields.field("update", actual.update(), base.update),
						Fields.field(
								"updateAllowsFetchAndMerge",
								actual.updateAllowsFetchAndMerge(),
								base.updateAllowsFetchAndMerge
						),
						Fields.field(
								"requiredSignatures",
								actual.requiredSignatures(),
								base.requiredSignatures
						),
						Fields.field(
								"requiredLinearHistory",
								actual.requiredLinearHistory(),
								base.requiredLinearHistory
						),
						Fields.field(
								"noForcePushes",
								actual.noForcePushes(),
								base.noForcePushes
						),
						Fields.field(
								"strictRequiredStatusChecks",
								actual.strictRequiredStatusChecks(),
								base.strictRequiredStatusChecks
						),
						Fields.field(
								"doNotEnforceStatusChecksOnCreate",
								actual.doNotEnforceStatusChecksOnCreate(),
								base.doNotEnforceStatusChecksOnCreate
						),
						Fields.strings(
								"requiredDeployments",
								actual.requiredDeployments(),
								base.requiredDeployments
						),
						Fields.strings(
								"filePathRestrictions",
								actual.filePathRestrictions(),
								base.filePathRestrictions
						),
						Fields.strings(
								"filePathRestrictionsIgnoredPaths",
								actual.filePathRestrictionsIgnoredPaths(),
								base.filePathRestrictionsIgnoredPaths
						),
						Fields.field(
								"maxFilePathLength",
								actual.maxFilePathLength(),
								toInteger(base.maxFilePathLength)
						),
						Fields.strings(
								"fileExtensionRestrictions",
								actual.fileExtensionRestrictions(),
								base.fileExtensionRestrictions
						),
						Fields.field(
								"maxFileSize",
								actual.maxFileSize(),
								toInteger(base.maxFileSize)
						),
						Fields.strings(
								"maxFileSizeIgnoredPaths",
								actual.maxFileSizeIgnoredPaths(),
								base.maxFileSizeIgnoredPaths
						),
						Fields.field(
								"codeQualitySeverity",
								actual.codeQualitySeverity(),
								base.codeQualitySeverity == null ? null
										: base.codeQualitySeverity.toString()
						),
						Fields.field(
								"licenseComplianceScanning",
								actual.licenseComplianceScanning(),
								base.licenseComplianceScanning
						),
						Fields.objects(
								"requiredStatusChecks",
								statusChecks(actual.requiredStatusChecks())
						),
						Fields.objects(
								"requiredCodeScanning",
								codeScanning(
										actual.requiredCodeScanningTools(),
										defaults.codeScanningTool()
								)
						),
						Fields.objects(
								"workflows",
								workflows(actual.workflows())
						),
						Fields.field(
								"doNotEnforceWorkflowsOnCreate",
								actual.doNotEnforceWorkflowsOnCreate(),
								base.doNotEnforceWorkflowsOnCreate
						),
						Fields.objects(
								"bypassActors",
								bypassActors(actual.bypassActors())
						)
				)
		);
		// Presence is the setting: an empty pullRequest still requires pull
		// requests before merging, so it is written even when nothing inside
		// it drifted, unlike Fields.nested's omit-when-empty.
		var pullRequestRule = actual.pullRequest();
		if (pullRequestRule != null) {
			members.add(
					pullRequest(pullRequestRule, defaults.pullRequestRule())
			);
		}
		var mergeQueueRule = actual.mergeQueue();
		if (mergeQueueRule != null) {
			members.add(mergeQueue(mergeQueueRule, defaults.mergeQueueRule()));
		}
		// Presence is the setting for these two as well.
		var coverage = actual.codeCoverage();
		if (coverage != null) {
			var coverageDefaults = defaults.codeCoverageRule();
			members.add(
					new PklNode.Field(
							"codeCoverage",
							new PklNode.Obj(
									Fields.members(
											Fields.field(
													"maxCoverageDrop",
													coverage.maxCoverageDrop(),
													coverageDefaults.maxCoverageDrop
											),
											Fields.field(
													"minimumCoverage",
													coverage.minimumCoverage(),
													coverageDefaults.minimumCoverage
											)
									)
							)
					)
			);
		}
		var copilot = actual.copilotCodeReview();
		if (copilot != null) {
			var copilotDefaults = defaults.copilotCodeReviewRule();
			members.add(
					new PklNode.Field(
							"copilotCodeReview",
							new PklNode.Obj(
									Fields.members(
											Fields.field(
													"reviewOnPush",
													copilot.reviewOnPush(),
													copilotDefaults.reviewOnPush
											),
											Fields.field(
													"reviewDraftPullRequests",
													copilot.reviewDraftPullRequests(),
													copilotDefaults.reviewDraftPullRequests
											)
									)
							)
					)
			);
		}
		if (orgScope) {
			// A second call rather than casting base: base is declared
			// Ruleset even when orgScope is true, since the base fields above
			// only need what Ruleset itself has.
			members.addAll(
					orgOnlyFields(
							defaults.orgRuleset(),
							actual.repositories(),
							defaults.propertyCondition()
					)
			);
		}
		members.addAll(patternRules(actual, defaults.rulePattern()));

		return new PklNode.Field(actual.name(), new PklNode.Obj(members));
	}

	private static boolean hasRefConditions(@Nullable String target) {
		return "branch".equals(target) || "tag".equals(target);
	}

	/** The schema leaves both fields unset by default, i.e. null. */
	private static @Nullable Integer toInteger(@Nullable Long value) {
		return value == null ? null : value.intValue();
	}

	/**
	 * Which repositories an organization's ruleset or Actions policy covers.
	 *
	 * @param base what the schema has for either
	 */
	static List<PklNode.Member> orgOnlyFields(
			Drifty.OrgRuleset base,
			RepositoryCondition actual,
			Drifty.PropertyCondition propertyConditionDefaults
	) {
		var selected = actual.selected();
		var byName = actual.byName();
		var byProperty = actual.byProperty();
		return Fields.members(
				Fields.strings(
						"repositories",
						selected == null ? Set.of() : selected.names(),
						base.repositories
				),
				Fields.strings(
						"repositoryNameInclude",
						byName == null ? Set.of() : byName.include(),
						base.repositoryNameInclude
				),
				Fields.strings(
						"repositoryNameExclude",
						byName == null ? Set.of() : byName.exclude(),
						base.repositoryNameExclude
				),
				Fields.field(
						"repositoryNameProtected",
						byName != null && byName.isProtected(),
						base.repositoryNameProtected
				),
				Fields.objects(
						"repositoryPropertyInclude",
						propertyConditions(
								byProperty == null ? Set.of()
										: byProperty.include(),
								propertyConditionDefaults
						)
				),
				Fields.objects(
						"repositoryPropertyExclude",
						propertyConditions(
								byProperty == null ? Set.of()
										: byProperty.exclude(),
								propertyConditionDefaults
						)
				)
		);
	}

	private static List<PklNode> statusChecks(Set<StatusCheck> checks) {
		return checks.stream()
				.sorted(Comparator.comparing(StatusCheck::context))
				.<PklNode>map(RulesetExporter::statusCheck)
				.toList();
	}

	/**
	 * {@code appId} keeps its schema default of null, so a check with none set
	 * omits the field rather than writing {@code appId = null}.
	 */
	private static PklNode.Obj statusCheck(StatusCheck check) {
		List<PklNode.Member> members = new ArrayList<>();
		members.add(required("context", check.context()));
		Integer appId = check.appId();
		if (appId != null) {
			members.add(required("appId", appId.longValue()));
		}
		return new PklNode.Obj(members);
	}

	private static List<PklNode> codeScanning(
			Set<ActualRuleset.CodeScanningTool> tools,
			Drifty.CodeScanningTool defaults
	) {
		return tools.stream()
				.sorted(
						Comparator.comparing(
								ActualRuleset.CodeScanningTool::toString
						)
				)
				.<PklNode>map(tool -> codeScanningTool(tool, defaults))
				.toList();
	}

	private static PklNode.Obj codeScanningTool(
			ActualRuleset.CodeScanningTool tool,
			Drifty.CodeScanningTool defaults
	) {
		List<PklNode.Member> members = new ArrayList<>();
		members.add(required("tool", tool.tool()));
		members.addAll(
				Fields.members(
						Fields.field(
								"alertsThreshold",
								tool.alertsThreshold(),
								defaults.alertsThreshold.toString()
						),
						Fields.field(
								"securityAlertsThreshold",
								tool.securityAlertsThreshold(),
								defaults.securityAlertsThreshold.toString()
						)
				)
		);
		return new PklNode.Obj(members);
	}

	private static PklNode.Member pullRequest(
			ActualRuleset.PullRequest actual,
			Drifty.PullRequestRule defaults
	) {
		List<PklNode.Member> members = new ArrayList<>(
				Fields.members(
						Fields.field(
								"requiredApprovingReviewCount",
								actual.requiredApprovingReviewCount(),
								defaults.requiredApprovingReviewCount
						),
						Fields.field(
								"dismissStaleReviewsOnPush",
								actual.dismissStaleReviewsOnPush(),
								defaults.dismissStaleReviewsOnPush
						),
						Fields.field(
								"requireCodeOwnerReview",
								actual.requireCodeOwnerReview(),
								defaults.requireCodeOwnerReview
						),
						Fields.field(
								"requireLastPushApproval",
								actual.requireLastPushApproval(),
								defaults.requireLastPushApproval
						),
						Fields.field(
								"requireExtraApprovalForUnattributedChanges",
								actual.requireExtraApprovalForUnattributedChanges(),
								defaults.requireExtraApprovalForUnattributedChanges
						),
						Fields.field(
								"requiredReviewThreadResolution",
								actual.requiredReviewThreadResolution(),
								defaults.requiredReviewThreadResolution
						),
						Fields.strings(
								"allowedMergeMethods",
								actual.allowedMergeMethods(),
								toStrings(defaults.allowedMergeMethods)
						),
						Fields.field(
								"restrictReviewDismissals",
								actual.restrictReviewDismissals(),
								defaults.restrictReviewDismissals
						),
						Fields.objects(
								"reviewDismissalActors",
								actual.reviewDismissalActors()
										.stream()
										.sorted(
												Comparator.comparing(
														ActualRuleset.DismissalActor::toString
												)
										)
										.<PklNode>map(
												a -> new PklNode.Obj(
														List.of(
																required(
																		"actorId",
																		a.actorId()
																),
																required(
																		"actorType",
																		a.actorType()
																)
														)
												)
										)
										.toList()
						),
						Fields.objects(
								"requiredReviewers",
								actual.requiredReviewers()
										.stream()
										.sorted(
												Comparator.comparing(
														ActualRuleset.RequiredReviewer::toString
												)
										)
										.<PklNode>map(
												RulesetExporter::requiredReviewer
										)
										.toList()
						)
				)
		);
		return new PklNode.Field("pullRequest", new PklNode.Obj(members));
	}

	private static PklNode.Member mergeQueue(
			ActualRuleset.MergeQueue actual,
			Drifty.MergeQueueRule defaults
	) {
		List<PklNode.Member> members = new ArrayList<>(
				Fields.members(
						Fields.field(
								"checkResponseTimeoutMinutes",
								actual.checkResponseTimeoutMinutes(),
								defaults.checkResponseTimeoutMinutes
						),
						Fields.field(
								"groupingStrategy",
								actual.groupingStrategy(),
								defaults.groupingStrategy.toString()
						),
						Fields.field(
								"maxEntriesToBuild",
								actual.maxEntriesToBuild(),
								defaults.maxEntriesToBuild
						),
						Fields.field(
								"maxEntriesToMerge",
								actual.maxEntriesToMerge(),
								defaults.maxEntriesToMerge
						),
						Fields.field(
								"mergeMethod",
								actual.mergeMethod(),
								defaults.mergeMethod.toString()
						),
						Fields.field(
								"minEntriesToMerge",
								actual.minEntriesToMerge(),
								defaults.minEntriesToMerge
						),
						Fields.field(
								"minEntriesToMergeWaitMinutes",
								actual.minEntriesToMergeWaitMinutes(),
								defaults.minEntriesToMergeWaitMinutes
						)
				)
		);
		return new PklNode.Field("mergeQueue", new PklNode.Obj(members));
	}

	private static List<String> toStrings(List<? extends Enum<?>> values) {
		return values.stream().map(Enum::toString).toList();
	}

	private static List<PklNode> workflows(
			Set<ActualRuleset.Workflow> workflows
	) {
		return workflows.stream()
				.sorted(Comparator.comparing(ActualRuleset.Workflow::toString))
				.<PklNode>map(RulesetExporter::workflow)
				.toList();
	}

	/**
	 * No schema default exists for a single workflow, so {@code ref} is written
	 * even when null. {@code sha} is not: hardly any workflow has one.
	 */
	private static PklNode.Obj workflow(ActualRuleset.Workflow workflow) {
		List<PklNode.Member> members = new ArrayList<>(
				List.of(
						required("path", workflow.path()),
						required("repositoryId", workflow.repositoryId()),
						required("ref", workflow.ref())
				)
		);
		if (workflow.sha() != null) {
			members.add(required("sha", workflow.sha()));
		}
		return new PklNode.Obj(members);
	}

	private static List<PklNode> bypassActors(
			@Nullable List<ActualRuleset.BypassActor> actors
	) {
		if (actors == null) {
			return List.of();
		}
		return actors.stream()
				.sorted(
						Comparator
								.comparing(ActualRuleset.BypassActor::toString)
				)
				.<PklNode>map(RulesetExporter::bypassActor)
				.toList();
	}

	/**
	 * {@code actorId} is null for an {@code OrganizationAdmin} or
	 * {@code DeployKey} bypass actor, so it is written as an explicit
	 * {@code null} via the nullable overload rather than the primitive one,
	 * which would NPE unboxing it.
	 */
	private static PklNode.Obj bypassActor(ActualRuleset.BypassActor actor) {
		return new PklNode.Obj(
				List.of(
						required("actorId", actor.actorId()),
						required("actorType", actor.actorType()),
						required("bypassMode", actor.bypassMode())
				)
		);
	}

	private static List<PklNode> propertyConditions(
			Set<RepositoryCondition.Property> conditions,
			Drifty.PropertyCondition defaults
	) {
		return conditions.stream()
				.sorted(
						Comparator.comparing(
								RepositoryCondition.Property::toString
						)
				)
				.<PklNode>map(c -> propertyCondition(c, defaults))
				.toList();
	}

	/**
	 * {@code name} and {@code propertyValues} have no schema default and are
	 * always written; {@code source} does (schema default {@code "custom"},
	 * which {@code ActualTypes} also normalizes a missing wire value to) and is
	 * diffed like any other defaulted field.
	 */
	private static PklNode.Obj propertyCondition(
			RepositoryCondition.Property condition,
			Drifty.PropertyCondition defaults
	) {
		List<PklNode.Member> members = new ArrayList<>();
		members.add(required("name", condition.name()));
		members.add(
				requiredStrings("propertyValues", condition.propertyValues())
		);
		members.addAll(
				Fields.members(
						Fields.field(
								"source",
								condition.source(),
								defaults.source
						)
				)
		);
		return new PklNode.Obj(members);
	}

	private static List<PklNode.Member> patternRules(
			ActualRuleset actual,
			Drifty.RulePattern defaults
	) {
		List<PklNode.Member> members = new ArrayList<>();
		addPatternRule(
				members,
				"commitMessagePattern",
				actual.commitMessagePattern(),
				defaults
		);
		addPatternRule(
				members,
				"commitAuthorEmailPattern",
				actual.commitAuthorEmailPattern(),
				defaults
		);
		addPatternRule(
				members,
				"committerEmailPattern",
				actual.committerEmailPattern(),
				defaults
		);
		addPatternRule(
				members,
				"branchNamePattern",
				actual.branchNamePattern(),
				defaults
		);
		addPatternRule(
				members,
				"tagNamePattern",
				actual.tagNamePattern(),
				defaults
		);
		return members;
	}

	/**
	 * {@code operator} and {@code pattern} have no schema default — a pattern
	 * rule GitHub reports always specifies both — so they are always written,
	 * the way {@link #bypassActor} always writes every field of a bypass actor.
	 * {@code negate} and {@code name} do have one ({@code
	 * false} and the implicit {@code null} of an unset nullable field) and are
	 * diffed like any other field, so a config that only sets a pattern with
	 * GitHub's own defaults for the rest renders as just that.
	 */
	private static void addPatternRule(
			List<PklNode.Member> members,
			String name,
			ActualRuleset.@Nullable RulePattern actual,
			Drifty.RulePattern defaults
	) {
		if (actual == null) {
			return;
		}
		List<PklNode.Member> fields = new ArrayList<>(
				Fields.members(
						Fields.field("name", actual.name(), defaults.name),
						Fields.field("negate", actual.negate(), defaults.negate)
				)
		);
		fields.add(required("operator", actual.operator()));
		fields.add(required("pattern", actual.pattern()));
		members.add(new PklNode.Field(name, new PklNode.Obj(fields)));
	}

	/**
	 * {@link Fields#required(String, String)} always returns a value; unwrapped
	 * here so the nested-object builders above read as plain field lists.
	 */
	private static PklNode.Member required(
			String name,
			@Nullable String value
	) {
		return Fields.required(name, value).orElseThrow();
	}

	/**
	 * {@code minimumApprovals} is the one field with a default, 0; the schema
	 * has no instance to read it from, since the other two are required.
	 */
	private static PklNode.Obj requiredReviewer(
			ActualRuleset.RequiredReviewer reviewer
	) {
		List<PklNode.Member> members = new ArrayList<>();
		members.add(required("teamId", reviewer.teamId()));
		members.add(requiredStrings("filePatterns", reviewer.filePatterns()));
		Fields.field("minimumApprovals", reviewer.minimumApprovals(), 0)
				.ifPresent(members::add);
		return new PklNode.Obj(members);
	}

	private static PklNode.Member required(String name, long value) {
		return Fields.required(name, value).orElseThrow();
	}

	private static PklNode.Member required(String name, @Nullable Long value) {
		return Fields.required(name, value).orElseThrow();
	}

	/**
	 * propertyValues has no schema default either, so — like name — it is
	 * written unconditionally, sorted for a reproducible file.
	 */
	private static PklNode.Member requiredStrings(
			String name,
			Set<String> values
	) {
		List<PklNode> elements = values.stream()
				.sorted()
				.<PklNode>map(PklNode.Scalar::of)
				.toList();
		return new PklNode.Field(name, new PklNode.Listing(elements, false));
	}

}
