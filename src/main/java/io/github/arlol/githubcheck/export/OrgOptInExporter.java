package io.github.arlol.githubcheck.export;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.TreeMap;

import io.github.arlol.githubcheck.ConfigSpelling;
import io.github.arlol.githubcheck.FetchFailures;
import io.github.arlol.githubcheck.actual.ActualActionsPolicy;
import io.github.arlol.githubcheck.actual.ActualAiScan;
import io.github.arlol.githubcheck.actual.ActualIssueField;
import io.github.arlol.githubcheck.actual.ActualIssueType;
import io.github.arlol.githubcheck.actual.ActualCopilotCodeReview;
import io.github.arlol.githubcheck.actual.ActualOrgCopilotReviewEffort;
import io.github.arlol.githubcheck.actual.ActualOrgCopilotReviewPolicy;
import io.github.arlol.githubcheck.actual.ActualOrgActionsPolicies;
import io.github.arlol.githubcheck.actual.ActualOrgImmutableReleases;
import io.github.arlol.githubcheck.actual.ActualOrgOidcSubjectClaim;
import io.github.arlol.githubcheck.actual.ActualOrgOptIns;
import io.github.arlol.githubcheck.actual.ActualOrganizationRole;
import io.github.arlol.githubcheck.actual.ActualRepositorySelection;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * An organization's {@link ActualOrgOptIns}, each against what the schema
 * declares or, where that leaves it unset, {@link UntouchedActionsPolicy}. One
 * that GitHub refused becomes a note.
 */
final class OrgOptInExporter {

	private static final String UNGUARDED_NOTE = "with these policies GitHub lets pull_request_target start workflows in public repositories, with their secrets and for a pull request from anybody; an active policy with allowedEvents for the same repositories and every workflow ends that";

	private OrgOptInExporter() {
	}

	static List<PklNode.Member> members(
			ActualOrgOptIns actual,
			SchemaDefaults defaults,
			List<FetchFailures.Failure> failures
	) {
		Drifty.Organization base = defaults.organization();
		var members = new ArrayList<PklNode.Member>();
		var approval = value(actual.forkPullRequestApproval());
		if (approval != null) {
			Fields.field(
					"forkPullRequestApproval",
					ConfigSpelling.of(approval),
					Objects.requireNonNullElse(
							base.forkPullRequestApproval,
							UntouchedActionsPolicy.FORK_PULL_REQUEST_APPROVAL
					).toString()
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_FORK_PULL_REQUEST_APPROVAL
		);
		var policies = value(actual.actionsPolicies());
		if (policies != null) {
			members.addAll(actionsPoliciesMembers(policies, defaults));
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_ACTIONS_POLICIES
		);
		var retention = value(actual.artifactAndLogRetention());
		if (retention != null) {
			Long days = base.artifactAndLogRetentionDays;
			Fields.field(
					"artifactAndLogRetentionDays",
					retention.days(),
					days == null
							? UntouchedActionsPolicy.ARTIFACT_AND_LOG_RETENTION_DAYS
							: days.longValue()
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_ARTIFACT_AND_LOG_RETENTION
		);
		var forks = value(actual.privateForkPullRequestWorkflows());
		if (forks != null) {
			Fields.nested(
					"privateForkPullRequestWorkflows",
					RepositoryExporter.privateForkMembers(
							forks,
							base.privateForkPullRequestWorkflows
					)
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_PRIVATE_FORK_PULL_REQUEST_WORKFLOWS
		);
		var runners = value(actual.selfHostedRunners());
		if (runners != null) {
			Fields.nested(
					"selfHostedRunners",
					selectionMembers(
							runners,
							Objects.requireNonNullElse(
									base.selfHostedRunners.enabledRepositories,
									UntouchedActionsPolicy.SELF_HOSTED_RUNNERS
							)
					)
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_SELF_HOSTED_RUNNERS
		);
		var scan = value(actual.aiScan());
		if (scan != null) {
			Fields.nested("aiScan", aiScanMembers(scan, base.aiScan))
					.ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_AI_SCAN
		);
		var releases = value(actual.immutableReleases());
		if (releases != null) {
			Fields.nested(
					"immutableReleases",
					immutableReleasesMembers(releases, base.immutableReleases)
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_IMMUTABLE_RELEASES
		);
		var oidc = value(actual.oidcSubjectClaim());
		if (oidc != null) {
			Fields.nested(
					"oidcSubjectClaim",
					oidcSubjectClaimMembers(oidc, base.oidcSubjectClaim)
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_OIDC_SUBJECT_CLAIM
		);
		var properties = value(actual.oidcCustomProperties());
		if (properties != null) {
			Fields.strings(
					"oidcCustomProperties",
					properties.own(),
					Objects.requireNonNullElse(
							base.oidcCustomProperties,
							List.of()
					)
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_OIDC_CUSTOM_PROPERTIES
		);
		Fields.nested(
				"actionsCacheLimits",
				Fields.members(
						RepositoryExporter.cacheField(
								"maxRetentionDays",
								value(actual.actionsCacheRetentionDays()),
								base.actionsCacheLimits.maxRetentionDays,
								UntouchedActionsPolicy.CACHE_RETENTION_DAYS
						),
						RepositoryExporter.cacheField(
								"maxSizeGb",
								value(actual.actionsCacheSizeGb()),
								base.actionsCacheLimits.maxSizeGb,
								UntouchedActionsPolicy.CACHE_MAX_SIZE_GB
						)
				)
		).ifPresent(members::add);
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_ACTIONS_CACHE_LIMITS
		);
		var dependabotSecrets = value(actual.dependabotSecrets());
		if (dependabotSecrets != null) {
			AccountExporter.addSecrets(
					members,
					"dependabotSecrets",
					dependabotSecrets,
					defaults.orgSecret()
			);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_DEPENDABOT_SECRETS
		);
		var codespacesSecrets = value(actual.codespacesSecrets());
		if (codespacesSecrets != null) {
			AccountExporter.addSecrets(
					members,
					"codespacesSecrets",
					codespacesSecrets,
					defaults.orgSecret()
			);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_CODESPACES_SECRETS
		);
		var agentsSecrets = value(actual.agentsSecrets());
		if (agentsSecrets != null) {
			AccountExporter.addSecrets(
					members,
					"agentsSecrets",
					agentsSecrets,
					defaults.orgSecret()
			);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_AGENTS_SECRETS
		);
		var agentsVariables = value(actual.agentsVariables());
		if (agentsVariables != null) {
			AccountExporter.addVariables(
					members,
					"agentsVariables",
					agentsVariables,
					defaults.orgVariable()
			);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_AGENTS_VARIABLES
		);
		var access = value(actual.dependabotRepositoryAccess());
		if (access != null) {
			Fields.strings(
					"dependabotRepositoryAccess",
					access.names(),
					List.of()
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_DEPENDABOT_REPOSITORY_ACCESS
		);
		var roles = value(actual.organizationRoles());
		if (roles != null) {
			members.addAll(organizationRoles(roles));
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_ROLES
		);
		var limit = value(actual.pullRequestLimit());
		if (limit != null) {
			Fields.nested(
					"pullRequestLimit",
					RepositoryExporter
							.pullRequestCap(limit, base.pullRequestLimit, false)
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_PULL_REQUEST_LIMIT
		);
		var types = value(actual.issueTypes());
		if (types != null && !UntouchedIssueTypes.are(types)) {
			Fields.mapping(
					"issueTypes",
					types.stream()
							.sorted(Comparator.comparing(ActualIssueType::name))
							.map(OrgOptInExporter::issueType)
							.toList()
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_ISSUE_TYPES
		);
		var fields = value(actual.issueFields());
		if (fields != null && !UntouchedIssueFields.are(fields)) {
			Fields.mapping(
					"issueFields",
					fields.stream()
							.sorted(
									Comparator.comparing(ActualIssueField::name)
							)
							.map(OrgOptInExporter::issueField)
							.toList()
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_ISSUE_FIELDS
		);
		Fields.nested(
				"copilotCodeReview",
				copilotReviewMembers(
						value(actual.copilotReviewPolicy()),
						value(actual.copilotReviewEffort()),
						base.copilotCodeReview
				)
		).ifPresent(members::add);
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_COPILOT_CODE_REVIEW
		);
		var agent = value(actual.copilotCloudAgent());
		if (agent != null) {
			Fields.nested(
					"copilotCloudAgent",
					// Nobody knows GitHub's default, and an "all" in the file
					// would have a later --fix open every repository again.
					selectionMembers(
							agent,
							Objects.requireNonNullElse(
									base.copilotCloudAgent.enabledRepositories,
									Drifty.ActionsEnabledRepositories.ALL
							)
					)
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_COPILOT_CLOUD_AGENT
		);
		var exclusion = value(actual.copilotContentExclusion());
		if (exclusion != null) {
			Fields.nested(
					"copilotContentExclusion",
					exclusionMembers(
							exclusion.rules(),
							base.copilotContentExclusion
					)
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_COPILOT_CONTENT_EXCLUSION
		);
		var registries = value(actual.privateRegistries());
		if (registries != null) {
			PrivateRegistryExporter
					.mapping(registries, defaults.privateRegistry())
					.ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_PRIVATE_REGISTRIES
		);
		var budgets = value(actual.budgets());
		if (budgets != null) {
			BudgetExporter.listing(budgets).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_BUDGETS
		);
		var larger = value(actual.largerRunners());
		if (larger != null) {
			LargerRunnerExporter.mapping(larger).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_LARGER_RUNNERS
		);
		return members;
	}

	/** Whole, but for an empty description. */
	private static PklNode.Member issueType(ActualIssueType type) {
		String description = type.description().isEmpty() ? null
				: type.description();
		return new PklNode.Field(
				type.name(),
				new PklNode.Obj(
						Fields.members(
								Fields.field(
										"color",
										ConfigSpelling.of(type.color()),
										(String) null
								),
								Fields.field(
										"description",
										description,
										(String) null
								),
								Fields.required("enabled", type.enabled())
						)
				)
		);
	}

	/** Whole, but for an empty description; the options in GitHub's order. */
	private static PklNode.Member issueField(ActualIssueField field) {
		return new PklNode.Field(
				field.name(),
				new PklNode.Obj(
						Fields.members(
								Fields.required(
										"dataType",
										ConfigSpelling.of(field.dataType())
								),
								description(field.description()),
								Fields.field(
										"visibility",
										ConfigSpelling.of(field.visibility()),
										(String) null
								),
								Fields.objects(
										"options",
										field.options()
												.stream()
												.map(
														OrgOptInExporter::issueFieldOption
												)
												.toList()
								)
						)
				)
		);
	}

	private static PklNode issueFieldOption(ActualIssueField.Option option) {
		return new PklNode.Obj(
				Fields.members(
						Fields.required("name", option.name()),
						Fields.field(
								"color",
								ConfigSpelling.of(option.color()),
								(String) null
						),
						description(option.description())
				)
		);
	}

	private static Optional<PklNode.Member> description(String text) {
		return Fields.field(
				"description",
				text.isEmpty() ? null : text,
				(String) null
		);
	}

	/**
	 * Two roles of one name would be one key twice, which Pkl does not load, so
	 * a note takes the place of both.
	 */
	private static List<PklNode.Member> organizationRoles(
			List<ActualOrganizationRole> roles
	) {
		var byName = roles.stream()
				.sorted(Comparator.comparingLong(ActualOrganizationRole::id))
				.collect(
						Collectors.groupingBy(
								ActualOrganizationRole::name,
								TreeMap::new,
								Collectors.toList()
						)
				);
		var entries = new ArrayList<PklNode.Member>();
		var notes = new ArrayList<PklNode.Member>();
		byName.forEach((name, named) -> {
			var held = named.stream()
					.map(OrgOptInExporter::organizationRole)
					.flatMap(Optional::stream)
					.toList();
			if (named.size() == 1) {
				entries.addAll(held);
			} else if (!held.isEmpty()) {
				notes.add(
						Fields.note(
								"organizationRoles: several organization roles are named \""
										+ name + "\" (ids "
										+ named.stream()
												.map(
														role -> String.valueOf(
																role.id()
														)
												)
												.collect(
														Collectors.joining(", ")
												)
										+ "), so who has them is left out"
						)
				);
			}
		});
		return Fields.concat(
				Fields.members(Fields.mapping("organizationRoles", entries)),
				notes
		);
	}

	/** A role nobody has is left out. */
	private static Optional<PklNode.Member> organizationRole(
			ActualOrganizationRole role
	) {
		return Fields.nested(
				role.name(),
				Fields.members(
						Fields.strings("teams", role.teams(), List.of()),
						Fields.strings("users", role.users(), List.of())
				)
		);
	}

	private static List<PklNode.Member> actionsPoliciesMembers(
			ActualOrgActionsPolicies actual,
			SchemaDefaults defaults
	) {
		var members = new ArrayList<PklNode.Member>();
		List<ActualActionsPolicy> policies = actual.policies()
				.stream()
				.filter(policy -> policy.undeclarable() == null)
				.sorted(Comparator.comparing(ActualActionsPolicy::name))
				.toList();
		Fields.mapping(
				"actionsPolicies",
				policies.stream().<PklNode
						.Member>map(
								policy -> new PklNode.Field(
										policy.name(),
										new PklNode.Obj(
												actionsPolicyMembers(
														policy,
														defaults
												)
										)
								)
						).toList()
		).ifPresent(members::add);
		if (!OrgPullRequestTargetCover.covers(policies)) {
			members.add(Fields.note(UNGUARDED_NOTE));
			Fields.field(
					"allowUnguardedPullRequestTarget",
					true,
					defaults.organization().allowUnguardedPullRequestTarget
			).ifPresent(members::add);
		}
		return members;
	}

	private static List<PklNode.Member> actionsPolicyMembers(
			ActualActionsPolicy policy,
			SchemaDefaults defaults
	) {
		Drifty.OrgActionsPolicy base = defaults.orgActionsPolicy();
		var members = new ArrayList<>(
				RepositoryExporter.policyMembers(policy, base)
		);
		var repositories = policy.repositories();
		if (repositories != null) {
			members.addAll(
					RulesetExporter.orgOnlyFields(
							defaults.orgRuleset(),
							repositories,
							defaults.propertyCondition()
					)
			);
		}
		var actors = policy.allowedActors();
		if (actors != null) {
			Fields.objects(
					"allowedActors",
					actors.stream()
							.<PklNode>map(
									actor -> new PklNode.Obj(
											List.of(
													new PklNode.Field(
															"actorId",
															PklNode.Scalar.of(
																	actor.id()
															)
													),
													Fields.entry(
															"actorType",
															actor.type()
													)
											)
									)
							)
							.toList()
			).ifPresent(members::add);
		}
		return members;
	}

	/** The list whole, as {@link AccountExporter} writes the Actions one. */
	private static List<PklNode.Member> selectionMembers(
			ActualRepositorySelection actual,
			Drifty.ActionsEnabledRepositories base
	) {
		var list = actual.selectedRepositories();
		return Fields.members(
				Fields.field(
						"enabledRepositories",
						ConfigSpelling.of(actual.enabledRepositories()),
						base.toString()
				),
				list == null ? Optional.empty()
						: Fields.required("selectedRepositories", list)
		);
	}

	private static List<PklNode.Member> immutableReleasesMembers(
			ActualOrgImmutableReleases actual,
			Drifty.OrgImmutableReleases base
	) {
		var list = actual.selectedRepositories();
		return Fields.members(
				Fields.field(
						"enforcedRepositories",
						ConfigSpelling.of(actual.enforcedRepositories()),
						Objects.requireNonNullElse(
								base.enforcedRepositories,
								UntouchedActionsPolicy.IMMUTABLE_RELEASES
						).toString()
				),
				list == null ? Optional.empty()
						: Fields.required("selectedRepositories", list)
		);
	}

	/** Only what somebody has set; the schema refuses empty keys. */
	private static List<PklNode.Member> oidcSubjectClaimMembers(
			ActualOrgOidcSubjectClaim actual,
			Drifty.OrgOidcSubjectClaim base
	) {
		var members = new ArrayList<PklNode.Member>();
		var keys = actual.includeClaimKeys();
		if (keys == null || keys.isEmpty()) {
			if (base.includeClaimKeys != null) {
				members.add(Fields.entry("includeClaimKeys", null));
			}
		} else if (!keys.equals(base.includeClaimKeys)) {
			members.add(RepositoryExporter.claimKeys(keys));
		}
		Fields.whenOn(
				"useImmutableSubject",
				actual.useImmutableSubject(),
				base.useImmutableSubject
		).ifPresent(members::add);
		return members;
	}

	private static List<PklNode.Member> aiScanMembers(
			ActualAiScan actual,
			Drifty.AiScan base
	) {
		return Fields.members(
				Fields.whenOn(
						"pullRequests",
						actual.pullRequests(),
						base.pullRequests
				),
				Fields.whenOn(
						"repositories",
						actual.repositories(),
						base.repositories
				)
		);
	}

	private static List<PklNode.Member> exclusionMembers(
			Map<String, List<String>> rules,
			Drifty.CopilotContentExclusion base
	) {
		if (rules.equals(Objects.requireNonNullElse(base.rules, Map.of()))) {
			return List.of();
		}
		return Fields.members(
				Fields.mapping(
						"rules",
						new TreeMap<>(rules).entrySet()
								.stream()
								.flatMap(
										rule -> Fields
												.required(
														rule.getKey(),
														rule.getValue()
												)
												.stream()
								)
								.toList()
				)
		);
	}

	/** What the organization itself has set, where that is its to set. */
	private static List<PklNode.Member> copilotReviewMembers(
			@Nullable ActualOrgCopilotReviewPolicy policy,
			@Nullable ActualOrgCopilotReviewEffort effort,
			Drifty.OrgCopilotCodeReview base
	) {
		return Fields.members(
				policy == null || !policy.editable()
						|| policy.configured() == null
								? Optional.empty()
								: Fields.field(
										"enabled",
										policy.configured(),
										base.enabled
								),
				effort == null || !effort.editable() ? Optional.empty()
						: Fields.field(
								"defaultReviewEffort",
								effort.configured(),
								Objects.requireNonNullElse(
										base.defaultReviewEffort,
										ActualCopilotCodeReview.INHERIT
								)
						)
		);
	}

	private static <T> @Nullable T value(@Nullable Reading<T> reading) {
		return reading == null ? null : reading.value();
	}

}
